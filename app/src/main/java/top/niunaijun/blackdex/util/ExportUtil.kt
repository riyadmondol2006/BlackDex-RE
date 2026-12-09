package top.niunaijun.blackdex.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import top.niunaijun.blackdex.R
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Packages a dump directory of `.dex` files into a single jadx-friendly zip and shares it, so the
 * user can get the output off the app's private storage. Inside the zip the dex files are renamed
 * classes.dex / classes2.dex / … (largest first), the layout tools like jadx expect.
 */
object ExportUtil {

    /** Cache sub-directory the share zips are written to (see res/xml/file_paths.xml). */
    const val EXPORT_DIR = "export"

    private fun authority(context: Context) = "${context.packageName}.fileprovider"

    /**
     * The dex files to export, largest first, with duplicates removed: the same dex is often
     * dumped twice (`hook_*` and `cookie_*`), recognisable by an identical header signature.
     */
    fun exportableDex(dumpDir: File): List<File> {
        val files = DexInspector.dexFiles(dumpDir)
            .sortedWith(compareByDescending<File> { it.length() }.thenBy { it.name })
        val seen = HashSet<String>()
        return files.filter { file ->
            val sig = DexInspector.inspect(file).signatureHex
            sig == null || seen.add(sig)
        }
    }

    /** Writes the dump as a zip to [out]. Returns false if there is nothing to export. */
    fun writeDumpZip(dumpDir: File, out: OutputStream): Boolean {
        val dexFiles = exportableDex(dumpDir)
        if (dexFiles.isEmpty()) return false
        ZipOutputStream(out.buffered()).use { zos ->
            dexFiles.forEachIndexed { index, dex ->
                val entryName = if (index == 0) "classes.dex" else "classes${index + 1}.dex"
                zos.putNextEntry(ZipEntry(entryName))
                dex.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        return true
    }

    fun zipDump(context: Context, dumpDir: File, packageName: String): File? {
        val outDir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
        val zipFile = File(outDir, "${packageName}_dex.zip")
        val ok = runCatching { writeDumpZip(dumpDir, zipFile.outputStream()) }.getOrDefault(false)
        if (!ok) {
            zipFile.delete()
            return null
        }
        return zipFile
    }

    fun shareZip(context: Context, zipFile: File) {
        val uri: Uri = FileProvider.getUriForFile(context, authority(context), zipFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(
            Intent.createChooser(intent, context.getString(R.string.share_chooser_title))
        )
    }
}
