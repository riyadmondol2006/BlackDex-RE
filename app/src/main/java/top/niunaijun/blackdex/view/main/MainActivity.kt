package top.niunaijun.blackdex.view.main

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import top.niunaijun.blackbox.BlackDexCore
import top.niunaijun.blackdex.R
import top.niunaijun.blackdex.app.AppManager
import top.niunaijun.blackdex.data.DumpStore
import top.niunaijun.blackdex.data.entity.AppInfo
import top.niunaijun.blackdex.data.entity.DumpUiState
import top.niunaijun.blackdex.data.entity.DumpUiState.Error
import top.niunaijun.blackdex.data.entity.DumpUiState.Phase
import top.niunaijun.blackdex.databinding.ActivityMainBinding
import top.niunaijun.blackdex.util.DexInspector
import top.niunaijun.blackdex.util.InjectionUtil
import top.niunaijun.blackdex.util.inflate
import top.niunaijun.blackdex.util.observeExportEvents
import top.niunaijun.blackdex.view.base.PermissionActivity
import top.niunaijun.blackdex.view.base.WelcomeActivity
import top.niunaijun.blackdex.view.dumps.DumpsActivity
import top.niunaijun.blackdex.view.setting.SettingActivity
import top.niunaijun.blackdex.view.widget.ProgressDialog
import java.io.File
import java.text.DateFormat
import java.util.Date

class MainActivity : PermissionActivity(), DumpDialogHost {

    private val viewBinding: ActivityMainBinding by inflate()

    private lateinit var viewModel: MainViewModel

    private lateinit var mAdapter: MainAdapter

    private var appList: List<AppInfo> = ArrayList()

    /** Dynamic-color setting this activity was themed with; recreate if it changes. */
    private var createdWithDynamicColor = true

    private val openApkLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri?.let {
                if (!viewModel.importAndDump(it)) showSnackbar(getString(R.string.dump_busy))
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createdWithDynamicColor = AppManager.mBlackBoxLoader.isDynamicColor()
        setContentView(viewBinding.root)
        setSupportActionBar(viewBinding.toolbar)
        viewBinding.toolbar.subtitle =
            getString(R.string.main_subtitle, BlackDexCore.get().hostAbi)
        applyWindowInsets()
        initView()
        initViewModel()
        initSearch()
        initFilterChips()
        // An APK handed to us via "Open with" / Share. Only on a fresh start: after rotation the
        // intent has already been consumed (and the restored intent is the consumed one).
        if (savedInstanceState == null) handleIncomingApk(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingApk(intent)
    }

    /** Starts dumping an APK forwarded by [WelcomeActivity]; consumes the intent either way. */
    private fun handleIncomingApk(intent: Intent?) {
        val uri = WelcomeActivity.incomingApkUri(intent) ?: return
        setIntent(Intent())
        if (!viewModel.importAndDump(uri)) showSnackbar(getString(R.string.dump_busy))
    }

    override fun onResume() {
        super.onResume()
        // Settings may have changed while we were in the background.
        if (AppManager.mBlackBoxLoader.isDynamicColor() != createdWithDynamicColor) {
            recreate()
            return
        }
        if (viewModel.reloadIfFilterChanged()) {
            viewBinding.swipeRefresh.isRefreshing = true
        }
        // Dumps may have been deleted on the Dumps screen.
        viewModel.refreshDumpedPackages()
    }

    /**
     * Edge-to-edge insets. The AppBarLayout (fitsSystemWindows) owns the top inset; here we only
     * handle sides and bottom: list padding clears the FAB + navigation bar, FAB margins clear the
     * navigation bar. The keyboard and nav bar overlap, so the larger of the two is used.
     */
    private fun applyWindowInsets() {
        val fabMargin = resources.getDimensionPixelSize(R.dimen.fab_margin)
        val fabHeight = resources.getDimensionPixelSize(R.dimen.fab_height)
        val endSpacing = resources.getDimensionPixelSize(R.dimen.list_end_spacing)
        val listTop = viewBinding.recyclerView.paddingTop
        val insetTypes =
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()

        ViewCompat.setOnApplyWindowInsetsListener(viewBinding.root) { _, insets ->
            val bars = insets.getInsets(insetTypes)
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottom = maxOf(bars.bottom, ime.bottom)

            viewBinding.appBar.updatePadding(left = bars.left, right = bars.right)
            viewBinding.recyclerView.updatePadding(
                left = bars.left,
                right = bars.right,
                top = listTop,
                bottom = bottom + fabHeight + fabMargin + endSpacing,
            )
            viewBinding.emptyView.updatePadding(left = bars.left, right = bars.right, bottom = bottom)
            viewBinding.fab.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = fabMargin + bottom
                leftMargin = fabMargin + bars.left
                rightMargin = fabMargin + bars.right
            }
            insets
        }
    }

    private fun initView() {
        mAdapter = MainAdapter()
        viewBinding.recyclerView.adapter = mAdapter
        viewBinding.recyclerView.layoutManager = LinearLayoutManager(this)

        mAdapter.setOnItemClick { _, _, data ->
            hideKeyboard()
            confirmDump(data)
        }
        mAdapter.setOnItemLongClick { _, _, data -> copyPackageName(data) }
        mAdapter.onCopyPackageName = { copyPackageName(it) }

        viewBinding.swipeRefresh.setOnRefreshListener {
            viewModel.getAppList()
        }

        viewBinding.fab.setOnClickListener {
            if (viewModel.isDumping) {
                showSnackbar(getString(R.string.dump_busy))
                return@setOnClickListener
            }
            openApkLauncher.launch(
                arrayOf(
                    "application/vnd.android.package-archive",
                    "application/octet-stream",
                    "application/zip",
                    "*/*"
                )
            )
        }
        initFabScrollBehavior()
    }

    /** Shrinks the extended FAB when scrolling down past a threshold, extends it on the way up. */
    private fun initFabScrollBehavior() {
        val threshold = resources.getDimensionPixelSize(R.dimen.fab_scroll_threshold)
        viewBinding.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            private var accumulated = 0

            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy == 0) return
                // Restart accumulation whenever the direction flips.
                if ((dy > 0) != (accumulated > 0)) accumulated = 0
                accumulated += dy
                val fab = viewBinding.fab
                if (!recyclerView.canScrollVertically(-1)) {
                    if (!fab.isExtended) fab.extend()
                    accumulated = 0
                } else if (accumulated > threshold && fab.isExtended) {
                    fab.shrink()
                    accumulated = 0
                } else if (accumulated < -threshold && !fab.isExtended) {
                    fab.extend()
                    accumulated = 0
                }
            }
        })
    }

    private fun confirmDump(data: AppInfo) {
        if (viewModel.isDumping) {
            showSnackbar(getString(R.string.dump_busy))
            return
        }
        ConfirmDumpDialog.show(supportFragmentManager, data.packageName, data.name, buildConfirmMessage(data))
    }

    /** Package, a compact facts block, packer status and (if any) the overwrite warning. */
    private fun buildConfirmMessage(data: AppInfo): String {
        val sb = StringBuilder(data.packageName).append("\n")
        if (!data.versionName.isNullOrEmpty()) {
            sb.append("\n").append(getString(R.string.fact_version, data.versionName, data.versionCode))
        }
        if (data.targetSdk > 0) {
            sb.append("\n").append(
                if (data.minSdk > 0) getString(R.string.fact_sdk, data.targetSdk, data.minSdk)
                else getString(R.string.fact_target_sdk, data.targetSdk)
            )
        }
        val abis = if (data.abis.isEmpty()) getString(R.string.fact_abis_none)
        else data.abis.joinToString(", ")
        sb.append("\n").append(getString(R.string.fact_abis, abis))
        if (data.is32BitOnly) sb.append(" · ").append(getString(R.string.fact_32bit_helper))
        if (data.apkSize > 0) {
            sb.append("\n").append(getString(R.string.fact_size, DexInspector.formatSize(data.apkSize)))
            if (data.splitCount > 0) {
                sb.append(" · ").append(
                    resources.getQuantityString(R.plurals.fact_splits, data.splitCount, data.splitCount)
                )
            }
        }
        sb.append("\n").append(
            getString(
                R.string.protection_label,
                if (data.packer.isProtected) data.packer.name else getString(R.string.protection_none)
            )
        )
        if (data.packer.vmpLikely) {
            sb.append("\n\n").append(getString(R.string.vmp_warning))
        }
        // Computed at click time: a dump may have been made/deleted since the list loaded.
        runCatching { DumpStore.latest(data.packageName) }.getOrNull()?.let { existing ->
            val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(Date(existing.lastModified))
            sb.append("\n\n").append(
                resources.getQuantityString(
                    R.plurals.existing_dump_warning, existing.dexCount, existing.dexCount, date
                )
            )
        }
        return sb.toString()
    }

    private fun copyPackageName(data: AppInfo) {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        runCatching {
            clipboard.setPrimaryClip(ClipData.newPlainText(data.packageName, data.packageName))
        }.onFailure { return }
        // Android 13+ shows its own clipboard confirmation; avoid a duplicate message there.
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            showSnackbar(getString(R.string.package_name_copied, data.packageName))
        }
    }

    private fun initViewModel() {
        viewModel =
            ViewModelProvider(this, InjectionUtil.getMainFactory())[MainViewModel::class.java]
        if (viewModel.loadAppListIfNeeded()) {
            showListLoading(true)
        }

        viewModel.mAppListLiveData.observe(this) {
            it?.let {
                this.appList = it
                viewBinding.swipeRefresh.isRefreshing = false
                showListLoading(false)
                filterApp(currentQuery())
            }
        }

        viewModel.dumpState.observe(this) { renderDumpState(it) }

        viewModel.dumpedPackages.observe(this) {
            if (viewModel.filterDumped) filterApp(currentQuery())
        }

        observeExportEvents(this, viewModel.exporter) { showSnackbar(it) }
    }

    private fun renderDumpState(state: DumpUiState?) {
        val fm = supportFragmentManager
        if (state == null) {
            ProgressDialog.dismiss(fm)
            return
        }
        if (state.isActive) {
            ProgressDialog.show(fm)
            return
        }
        ProgressDialog.dismiss(fm)
        if (state.resultDelivered) return

        val success = state.phase == Phase.SUCCESS
        val title: String
        val message: String
        var offerReport = false
        when {
            success -> {
                title = getString(R.string.unpack_success)
                message = buildSuccessMessage(state)
            }
            state.error == Error.ABI_MISMATCH -> {
                title = getString(R.string.abi_mismatch_title)
                message = getString(R.string.abi_mismatch_msg, BlackDexCore.get().hostAbi)
            }
            state.error == Error.IMPORT -> {
                title = getString(R.string.unpack_fail)
                message = getString(R.string.import_failed)
            }
            state.error == Error.ENGINE && !state.errorMessage.isNullOrBlank() -> {
                title = getString(R.string.unpack_fail)
                message = getString(R.string.error_msg, state.errorMessage)
                offerReport = true
            }
            else -> {
                title = getString(R.string.unpack_fail)
                message = getString(R.string.jump_issue)
                offerReport = true
            }
        }
        val dir = if (success) state.outputDir else null
        if (DumpResultDialog.show(fm, title, message, dir, offerReport)) {
            viewModel.markResultDelivered(state.operationId)
        }
    }

    private fun buildSuccessMessage(state: DumpUiState): String {
        val sb = StringBuilder()
        state.summary?.takeIf { it.dexes.isNotEmpty() }?.let { summary ->
            sb.append(DexInspector.formatSummary(this, summary))
            if (summary.shellOnly) sb.append("\n\n").append(getString(R.string.shell_only_warning))
            sb.append("\n\n")
        }
        sb.append(getString(R.string.dex_save, state.outputDir.orEmpty()))
        return sb.toString()
    }

    private fun initFilterChips() {
        viewBinding.chipProtected.isChecked = viewModel.filterProtected
        viewBinding.chipDumped.isChecked = viewModel.filterDumped
        viewBinding.chipProtected.setOnCheckedChangeListener { _, checked ->
            viewModel.filterProtected = checked
            filterApp(currentQuery())
        }
        viewBinding.chipDumped.setOnCheckedChangeListener { _, checked ->
            viewModel.filterDumped = checked
            if (checked) viewModel.refreshDumpedPackages()
            filterApp(currentQuery())
        }
    }

    private fun currentQuery() = viewBinding.searchEdit.text?.toString() ?: ""

    private fun initSearch() {
        viewBinding.searchEdit.doAfterTextChanged { text ->
            filterApp(text?.toString() ?: "")
        }
        viewBinding.searchEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                true
            } else {
                false
            }
        }
    }

    private fun filterApp(newText: String) {
        val query = newText.trim()
        val protectedOnly = viewModel.filterProtected
        val dumpedOnly = viewModel.filterDumped
        val dumped = viewModel.dumpedPackages.value.orEmpty()
        val newList = appList.filter {
            (query.isEmpty() || it.name.contains(query, true) || it.packageName.contains(query, true)) &&
                (!protectedOnly || it.packer.isProtected) &&
                (!dumpedOnly || it.packageName in dumped)
        }
        mAdapter.replaceData(newList)
        viewBinding.emptyText.text = emptyText(query, protectedOnly, dumpedOnly)
        viewBinding.emptyView.isVisible = newList.isEmpty() && !viewBinding.listLoading.isVisible
        // A short (non-scrollable) result list can't trigger the scroll listener; re-extend here.
        viewBinding.recyclerView.post {
            if (!viewBinding.recyclerView.canScrollVertically(-1) && !viewBinding.fab.isExtended) {
                viewBinding.fab.extend()
            }
        }
    }

    /** Empty-list message that names the active search and filters. */
    private fun emptyText(query: String, protectedOnly: Boolean, dumpedOnly: Boolean): String {
        if (query.isEmpty() && !protectedOnly && !dumpedOnly) return getString(R.string.empty_apps)
        val active = buildList {
            if (protectedOnly) add(getString(R.string.filter_protected))
            if (dumpedOnly) add(getString(R.string.filter_dumped))
            if (query.isNotEmpty()) add(getString(R.string.filter_query, query))
        }
        return getString(R.string.empty_filtered, active.joinToString(" · "))
    }

    private fun showListLoading(loading: Boolean) {
        viewBinding.listLoading.isVisible = loading
        if (loading) viewBinding.emptyView.isVisible = false
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        window.peekDecorView()?.run { imm.hideSoftInputFromWindow(windowToken, 0) }
        viewBinding.searchEdit.clearFocus()
    }

    private fun showSnackbar(message: String, actionRes: Int = 0, action: (() -> Unit)? = null) {
        Snackbar.make(viewBinding.root, message, Snackbar.LENGTH_SHORT).apply {
            anchorView = viewBinding.fab
            if (actionRes != 0 && action != null) {
                duration = Snackbar.LENGTH_LONG
                setAction(actionRes) { action() }
            }
        }.show()
    }

    // ---- DumpDialogHost -------------------------------------------------------------------

    override fun onConfirmDump(packageName: String) {
        if (!viewModel.startDexDump(packageName)) {
            showSnackbar(getString(R.string.dump_busy))
        }
    }

    override fun onShareDump(dir: String) {
        viewModel.exporter.share(File(dir))
    }

    override fun onViewDump(dir: String) {
        startActivity(DumpsActivity.intent(this, dir))
    }

    override fun onReportIssue() {
        openUrl(ISSUES_URL)
    }

    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.main_git -> openUrl(REPO_URL)
            R.id.main_setting -> startActivity(Intent(this, SettingActivity::class.java))
            R.id.main_dumps -> startActivity(DumpsActivity.intent(this, null))
        }
        return super.onOptionsItemSelected(item)
    }

    companion object {
        private const val REPO_URL = "https://github.com/riyadmondol2006/BlackDex-RE"
        private const val ISSUES_URL = "https://github.com/riyadmondol2006/BlackDex-RE/issues"
    }
}
