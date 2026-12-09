package top.niunaijun.blackdex.view.dumps

import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import top.niunaijun.blackdex.R
import top.niunaijun.blackdex.data.entity.DumpEntry
import top.niunaijun.blackdex.databinding.ItemDumpBinding
import top.niunaijun.blackdex.util.DexInspector
import top.niunaijun.blackdex.util.newBindingViewHolder
import top.niunaijun.blackdex.view.base.BaseAdapter
import java.text.DateFormat
import java.util.Date

/** Rows of the Dumps screen. Tap opens the detail sheet. */
class DumpsAdapter : BaseAdapter<ItemDumpBinding, DumpEntry>() {

    private val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)

    override fun getViewBinding(parent: ViewGroup): ItemDumpBinding {
        return newBindingViewHolder(parent, false)
    }

    override fun initView(binding: ItemDumpBinding, position: Int, data: DumpEntry) {
        val context = binding.root.context
        if (data.icon != null) {
            binding.icon.setImageDrawable(data.icon)
        } else {
            binding.icon.setImageResource(android.R.drawable.sym_def_app_icon)
        }
        binding.name.text = data.label
        binding.packageName.text = data.packageName
        binding.meta.text = listOf(
            context.resources.getQuantityString(R.plurals.dex_count, data.dexCount, data.dexCount),
            DexInspector.formatSize(data.sizeBytes),
            dateFormat.format(Date(data.lastModified)),
        ).joinToString(" · ")

        ViewCompat.replaceAccessibilityAction(
            binding.root,
            AccessibilityActionCompat.ACTION_CLICK,
            context.getString(R.string.view_details),
            null
        )
    }
}
