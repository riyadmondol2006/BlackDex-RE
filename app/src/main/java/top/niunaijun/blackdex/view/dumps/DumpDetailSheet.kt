package top.niunaijun.blackdex.view.dumps

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.niunaijun.blackdex.R
import top.niunaijun.blackdex.data.DumpStore
import top.niunaijun.blackdex.databinding.ItemDexStatBinding
import top.niunaijun.blackdex.databinding.SheetDumpDetailBinding
import top.niunaijun.blackdex.util.DexInspector
import java.io.File

/** Actions the detail sheet delegates to its host activity. */
interface DumpSheetHost {
    fun onShareDump(dir: String)
    fun onSaveDump(dir: String)
    fun onDeleteDump(dir: String, label: String)
}

/**
 * Details of one dump: per-dex header stats and the export/delete actions. Its only argument is
 * the dump directory, so it restores itself after rotation by re-reading the (cheap) headers.
 */
class DumpDetailSheet : BottomSheetDialogFragment() {

    private var binding: SheetDumpDetailBinding? = null

    private val dir: File get() = File(requireArguments().getString(ARG_DIR).orEmpty())

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val b = SheetDumpDetailBinding.inflate(inflater, container, false)
        binding = b
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val b = binding ?: return
        val path = dir.absolutePath
        b.name.text = dir.name
        b.packageName.text = dir.name
        b.path.text = displayPath(path)
        b.summary.setText(R.string.loading)

        b.actionShare.setOnClickListener { (activity as? DumpSheetHost)?.onShareDump(path) }
        b.actionSave.setOnClickListener { (activity as? DumpSheetHost)?.onSaveDump(path) }
        b.actionCopyPath.setOnClickListener {
            copy(getString(R.string.copy_path), displayPath(path), getString(R.string.path_copied))
        }
        b.actionCopyAdb.setOnClickListener {
            copy(getString(R.string.copy_adb_pull), adbPullCommand(path), getString(R.string.adb_command_copied))
        }
        b.actionDelete.setOnClickListener {
            (activity as? DumpSheetHost)?.onDeleteDump(path, b.name.text.toString())
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    DumpStore.entryFor(dir)?.let { it to DexInspector.summarize(it.dir) }
                }.getOrNull()
            }
            val bb = binding ?: return@launch
            if (loaded == null) {
                // Deleted meanwhile (or never was a dump).
                dismissAllowingStateLoss()
                return@launch
            }
            val (entry, summary) = loaded
            entry.icon?.let { bb.icon.setImageDrawable(it) }
                ?: bb.icon.setImageResource(android.R.drawable.sym_def_app_icon)
            bb.name.text = entry.label
            bb.packageName.text = entry.packageName
            bb.summary.text = DexInspector.formatSummary(requireContext(), summary)
            val warnings = buildList {
                if (summary.shellOnly) add(getString(R.string.shell_only_warning))
                if (summary.duplicates > 0) {
                    add(resources.getQuantityString(R.plurals.duplicates_skipped, summary.duplicates, summary.duplicates))
                }
            }
            bb.warning.isVisible = warnings.isNotEmpty()
            bb.warning.text = warnings.joinToString("\n")
            bb.dexList.removeAllViews()
            for (stat in summary.dexes) {
                val row = ItemDexStatBinding.inflate(layoutInflater, bb.dexList, true)
                row.fileName.text = stat.file.name
                row.stats.text = DexInspector.formatDex(requireContext(), stat)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            skipCollapsed = true
            state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    private fun copy(label: String, text: String, confirmation: String) {
        val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        runCatching { clipboard.setPrimaryClip(ClipData.newPlainText(label, text)) }.onFailure { return }
        // Android 13+ shows its own clipboard confirmation.
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            Toast.makeText(requireContext(), confirmation, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val TAG = "dump_detail"
        private const val ARG_DIR = "dir"

        private const val EMULATED_PREFIX = "/storage/emulated/0/"

        /** `/storage/emulated/0/…` → `/sdcard/…` (what users and adb know). */
        fun displayPath(path: String): String =
            if (path.startsWith(EMULATED_PREFIX)) "/sdcard/" + path.removePrefix(EMULATED_PREFIX) else path

        fun adbPullCommand(path: String): String = "adb pull \"${displayPath(path)}\""

        fun show(fm: FragmentManager, dir: String) {
            if (fm.isStateSaved) return
            (fm.findFragmentByTag(TAG) as? DumpDetailSheet)?.dismissAllowingStateLoss()
            DumpDetailSheet().apply { arguments = bundleOf(ARG_DIR to dir) }.show(fm, TAG)
        }

        fun dismiss(fm: FragmentManager) {
            (fm.findFragmentByTag(TAG) as? DumpDetailSheet)?.dismissAllowingStateLoss()
        }
    }
}
