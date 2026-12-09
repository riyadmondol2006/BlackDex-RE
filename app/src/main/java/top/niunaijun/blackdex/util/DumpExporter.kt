package top.niunaijun.blackdex.util

import android.net.Uri
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.niunaijun.blackdex.R
import top.niunaijun.blackdex.app.App
import java.io.File

/**
 * Zip-and-share / zip-and-save flow shared by the main screen and the Dumps screen. Owned by a
 * ViewModel (pass its viewModelScope), so a share being prepared survives rotation; the Activity
 * renders the one-shot [events] with [observeExportEvents].
 */
class DumpExporter(private val scope: CoroutineScope) {

    sealed class Event {
        object Preparing : Event()
        class Ready(val zip: File) : Event()
        object Saved : Event()
        object Failed : Event()
    }

    private val _events = MutableLiveData<Event?>()
    val events: LiveData<Event?> get() = _events

    private var busy = false

    /** Zips [dir] for sharing. Returns false if an export is already being prepared. */
    fun share(dir: File): Boolean {
        if (busy) return false
        busy = true
        _events.value = Event.Preparing
        scope.launch {
            val zip = withContext(Dispatchers.IO) {
                runCatching { ExportUtil.zipDump(App.getContext(), dir, dir.name) }.getOrNull()
            }
            busy = false
            _events.value = if (zip != null) Event.Ready(zip) else Event.Failed
        }
        return true
    }

    /** Writes the zip of [dir] to a user-picked document [target]. */
    fun saveTo(dir: File, target: Uri): Boolean {
        if (busy) return false
        busy = true
        _events.value = Event.Preparing
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    App.getContext().contentResolver.openOutputStream(target, "w")?.use { out ->
                        ExportUtil.writeDumpZip(dir, out)
                    } ?: false
                }.getOrDefault(false)
            }
            busy = false
            _events.value = if (ok) Event.Saved else Event.Failed
        }
        return true
    }

    fun consume() {
        _events.value = null
    }
}

/** Renders [exporter] events: snackbar while preparing, then the share sheet or an error. */
fun androidx.appcompat.app.AppCompatActivity.observeExportEvents(
    owner: LifecycleOwner,
    exporter: DumpExporter,
    showMessage: (String) -> Unit,
) {
    exporter.events.observe(owner) { event ->
        when (event) {
            null -> Unit
            DumpExporter.Event.Preparing -> showMessage(getString(R.string.preparing_share))
            is DumpExporter.Event.Ready -> {
                exporter.consume()
                runCatching { ExportUtil.shareZip(this, event.zip) }
                    .onFailure { showMessage(getString(R.string.share_failed)) }
            }
            DumpExporter.Event.Saved -> {
                exporter.consume()
                showMessage(getString(R.string.dump_saved))
            }
            DumpExporter.Event.Failed -> {
                exporter.consume()
                showMessage(getString(R.string.share_failed))
            }
        }
    }
}
