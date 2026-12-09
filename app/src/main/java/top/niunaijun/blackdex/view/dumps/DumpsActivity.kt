package top.niunaijun.blackdex.view.dumps

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.snackbar.Snackbar
import top.niunaijun.blackdex.R
import top.niunaijun.blackdex.databinding.ActivityDumpsBinding
import top.niunaijun.blackdex.util.DexInspector
import top.niunaijun.blackdex.util.inflate
import top.niunaijun.blackdex.util.observeExportEvents
import top.niunaijun.blackdex.view.base.BaseActivity
import java.io.File

/**
 * Lists every dump on disk (default dir + custom save path) with per-dump details, export and
 * delete. Reloads in [onResume] so it reflects dumps made or removed elsewhere.
 */
class DumpsActivity : BaseActivity(), DumpSheetHost {

    private val viewBinding: ActivityDumpsBinding by inflate()

    private val viewModel: DumpsViewModel by viewModels()

    private lateinit var adapter: DumpsAdapter

    private val saveLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            val dir = viewModel.pendingSaveDir
            viewModel.pendingSaveDir = null
            if (uri != null && dir != null) viewModel.exporter.saveTo(File(dir), uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(viewBinding.root)
        setSupportActionBar(viewBinding.toolbar)
        viewBinding.toolbar.setNavigationOnClickListener { finish() }
        savedInstanceState?.getString(STATE_PENDING_SAVE)?.let { viewModel.pendingSaveDir = it }

        applyWindowInsets()

        adapter = DumpsAdapter()
        viewBinding.recyclerView.adapter = adapter
        viewBinding.recyclerView.layoutManager = LinearLayoutManager(this)
        adapter.setOnItemClick { _, _, entry ->
            DumpDetailSheet.show(supportFragmentManager, entry.dir.absolutePath)
        }
        adapter.setOnItemLongClick { _, _, _ -> }

        viewModel.entries.observe(this) { list ->
            viewBinding.loading.isVisible = false
            adapter.replaceData(list)
            viewBinding.emptyView.isVisible = list.isEmpty()
            invalidateOptionsMenu()
        }
        viewModel.usage.observe(this) { bytes ->
            viewBinding.toolbar.subtitle = getString(R.string.dumps_usage, DexInspector.formatSize(bytes))
        }
        viewModel.notice.observe(this) { notice ->
            notice ?: return@observe
            viewModel.consumeNotice()
            showSnackbar(
                when (notice) {
                    is DumpsViewModel.Notice.Deleted -> getString(R.string.dump_deleted, notice.label)
                    is DumpsViewModel.Notice.ClearedAll ->
                        getString(R.string.dumps_cleared, DexInspector.formatSize(notice.bytes))
                    is DumpsViewModel.Notice.CacheCleared ->
                        getString(R.string.cache_cleared, DexInspector.formatSize(notice.bytes))
                }
            )
        }
        observeExportEvents(this, viewModel.exporter) { showSnackbar(it) }

        supportFragmentManager.setFragmentResultListener(REQUEST_DELETE, this) { _, result ->
            result.getString(ConfirmActionDialog.RESULT_PAYLOAD)?.let { dir ->
                DumpDetailSheet.dismiss(supportFragmentManager)
                viewModel.delete(File(dir))
            }
        }
        supportFragmentManager.setFragmentResultListener(REQUEST_CLEAR_ALL, this) { _, _ ->
            DumpDetailSheet.dismiss(supportFragmentManager)
            viewModel.clearAll()
        }

        if (!viewModel.isLoaded) viewBinding.loading.isVisible = true

        // Opened from a dump result's "View dump": show that dump's sheet once.
        if (savedInstanceState == null) {
            intent.getStringExtra(EXTRA_DIR)?.let { DumpDetailSheet.show(supportFragmentManager, it) }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        viewModel.pendingSaveDir?.let { outState.putString(STATE_PENDING_SAVE, it) }
    }

    /** Same pattern as SettingActivity: the AppBarLayout owns the top inset. */
    private fun applyWindowInsets() {
        val listTop = viewBinding.recyclerView.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(viewBinding.root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            viewBinding.appBar.updatePadding(left = bars.left, right = bars.right)
            viewBinding.recyclerView.updatePadding(
                left = bars.left, right = bars.right, top = listTop, bottom = bars.bottom
            )
            viewBinding.emptyView.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
            insets
        }
    }

    private fun showSnackbar(message: String) {
        Snackbar.make(viewBinding.root, message, Snackbar.LENGTH_SHORT).show()
    }

    // ---- DumpSheetHost --------------------------------------------------------------------

    override fun onShareDump(dir: String) {
        viewModel.exporter.share(File(dir))
    }

    override fun onSaveDump(dir: String) {
        viewModel.pendingSaveDir = dir
        runCatching { saveLauncher.launch("${File(dir).name}_dex.zip") }
            .onFailure {
                viewModel.pendingSaveDir = null
                showSnackbar(getString(R.string.share_failed))
            }
    }

    override fun onDeleteDump(dir: String, label: String) {
        val canonical = runCatching { File(dir).canonicalPath }.getOrDefault(dir)
        val size = viewModel.entries.value?.firstOrNull { it.dir.path == canonical }?.sizeBytes
        ConfirmActionDialog.show(
            supportFragmentManager,
            REQUEST_DELETE,
            getString(R.string.delete_dump_title),
            getString(R.string.delete_dump_msg, label, DexInspector.formatSize(size ?: 0L)),
            getString(R.string.delete),
            dir,
        )
    }

    // ---- menu -----------------------------------------------------------------------------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_dumps, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.dumps_clear_all)?.isEnabled = !viewModel.entries.value.isNullOrEmpty()
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.dumps_clear_all -> {
                val count = viewModel.entries.value?.size ?: 0
                if (count == 0) return true
                ConfirmActionDialog.show(
                    supportFragmentManager,
                    REQUEST_CLEAR_ALL,
                    getString(R.string.clear_all_dumps),
                    resources.getQuantityString(
                        R.plurals.clear_all_dumps_msg, count, count,
                        DexInspector.formatSize(viewModel.usage.value ?: 0L)
                    ),
                    getString(R.string.delete),
                )
                return true
            }
            R.id.dumps_clear_cache -> {
                viewModel.clearCache()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    companion object {
        private const val EXTRA_DIR = "dir"
        private const val STATE_PENDING_SAVE = "pending_save_dir"
        private const val REQUEST_DELETE = "confirm_delete_dump"
        private const val REQUEST_CLEAR_ALL = "confirm_clear_all"

        /** [dir] (optional) is a dump whose detail sheet opens right away. */
        fun intent(context: Context, dir: String?): Intent =
            Intent(context, DumpsActivity::class.java).apply { dir?.let { putExtra(EXTRA_DIR, it) } }
    }
}
