package top.niunaijun.blackdex.view.dumps

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.niunaijun.blackdex.data.DumpStore
import top.niunaijun.blackdex.data.entity.DumpEntry
import top.niunaijun.blackdex.util.DumpExporter
import top.niunaijun.blackdex.view.base.BaseViewModel
import java.io.File

/** State of the Dumps screen: the dump list, total usage and one-shot notices. */
class DumpsViewModel : BaseViewModel() {

    sealed class Notice {
        class Deleted(val label: String) : Notice()
        class ClearedAll(val bytes: Long) : Notice()
        class CacheCleared(val bytes: Long) : Notice()
    }

    private val _entries = MutableLiveData<List<DumpEntry>>()
    val entries: LiveData<List<DumpEntry>> get() = _entries

    private val _usage = MutableLiveData(0L)
    val usage: LiveData<Long> get() = _usage

    private val _notice = MutableLiveData<Notice?>()
    val notice: LiveData<Notice?> get() = _notice

    /** Zip/share/save flow (same helper the main screen uses). */
    val exporter = DumpExporter(viewModelScope)

    /** Dump dir waiting for the "Save as…" document picker to return. */
    var pendingSaveDir: String? = null

    val isLoaded: Boolean get() = _entries.value != null

    fun load() {
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) {
                runCatching { DumpStore.list() }.getOrDefault(emptyList())
            }
            _entries.value = list
            _usage.value = list.sumOf { it.sizeBytes }
        }
    }

    fun delete(dir: File) {
        viewModelScope.launch {
            val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.path)
            val label = _entries.value?.firstOrNull { it.dir.path == canonical }?.label ?: dir.name
            val freed = withContext(Dispatchers.IO) { runCatching { DumpStore.deleteDir(dir) }.getOrDefault(0L) }
            if (freed > 0) _notice.value = Notice.Deleted(label)
            load()
        }
    }

    fun clearAll() {
        viewModelScope.launch {
            val freed = withContext(Dispatchers.IO) { runCatching { DumpStore.clearAll() }.getOrDefault(0L) }
            _notice.value = Notice.ClearedAll(freed)
            load()
        }
    }

    fun clearCache() {
        viewModelScope.launch {
            val freed = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = DumpStore.clearCache()
                    DumpStore.cleanStaleImports()
                    bytes
                }.getOrDefault(0L)
            }
            _notice.value = Notice.CacheCleared(freed)
        }
    }

    fun consumeNotice() {
        _notice.value = null
    }
}
