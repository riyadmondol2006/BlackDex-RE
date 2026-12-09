package top.niunaijun.blackdex.data

import android.content.Context
import android.content.pm.PackageManager
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackdex.app.App
import top.niunaijun.blackdex.app.AppManager
import top.niunaijun.blackdex.app.BlackDexLoader
import top.niunaijun.blackdex.data.entity.DumpEntry
import top.niunaijun.blackdex.util.DexInspector
import top.niunaijun.blackdex.util.ExportUtil
import java.io.File

/**
 * Finds and manages dump output on disk. A dump is any sub-directory of a dump root holding at
 * least one `.dex`; roots are the default dump dir, the effective engine dir and the custom save
 * path (de-duplicated by canonical path). Everything here does file IO — call it off the main
 * thread, except the cheap single-directory [latest] lookup.
 *
 * Only entry directories found under a root are ever deleted; the sandbox's own `files/virtual`
 * tree is never touched.
 */
object DumpStore {

    private const val IMPORT_PREFIX = "import_"
    /** Names the native dumper writes, plus DexUtils/AtomicFile sidecars. */
    private val DUMP_FILE = Regex("^(cookie|hook)_\\d+\\.dex(\\.bak|\\.new)?$")
    private const val IMPORT_SUFFIX = ".apk"
    private const val STALE_IMPORT_MS = 24 * 60 * 60 * 1000L

    /** Path of the imported APK an in-flight dump is using; [clearCache] leaves it alone. */
    @Volatile
    var activeImportPath: String? = null

    private val context: Context get() = App.getContext()

    fun roots(): List<File> {
        val candidates = listOfNotNull(
            runCatching { BlackDexLoader.getDexDumpDir(context) }.getOrNull(),
            runCatching { BlackBoxCore.get().dexDumpDir }.getOrNull(),
            runCatching { AppManager.mBlackBoxLoader.getSavePath() }.getOrNull()?.takeIf { it.isNotBlank() },
        )
        val seen = HashSet<String>()
        val roots = ArrayList<File>()
        for (path in candidates) {
            val dir = canonical(File(path)) ?: continue
            if (!dir.isDirectory || isProtected(dir)) continue
            if (seen.add(dir.path)) roots.add(dir)
        }
        return roots
    }

    /** All dumps, newest first, with app label/icon resolved through the PackageManager. */
    fun list(): List<DumpEntry> =
        roots().flatMap { root -> scanRoot(root, withAppInfo = true) }
            .sortedByDescending { it.lastModified }

    /** Package names that have at least one dump. */
    fun dumpedPackages(): Set<String> =
        roots().flatMap { root -> scanRoot(root, withAppInfo = false) }.mapTo(HashSet()) { it.packageName }

    /** Newest dump of [packageName] (label not resolved), or null. */
    fun latest(packageName: String): DumpEntry? =
        roots().mapNotNull { entryFor(File(it, packageName), withAppInfo = false) }
            .maxByOrNull { it.lastModified }

    /** The entry for a dump directory, or null if it isn't a dump (anymore). */
    fun entryFor(dir: File, withAppInfo: Boolean = true): DumpEntry? {
        val d = canonical(dir) ?: return null
        if (!d.isDirectory || isProtected(d)) return null
        // Only files the dumper itself writes make a folder a dump. A custom save path can be a
        // shared folder (e.g. Download), so never treat arbitrary .dex-containing folders as ours.
        val dexes = DexInspector.dexFiles(d).filter { isDumpFile(it) }
        if (dexes.isEmpty()) return null
        val packageName = d.name
        var label = packageName
        var icon: android.graphics.drawable.Drawable? = null
        if (withAppInfo) {
            runCatching {
                val pm = context.packageManager
                val ai = pm.getApplicationInfo(packageName, 0)
                label = ai.loadLabel(pm).toString()
                icon = ai.loadIcon(pm)
            }
        }
        return DumpEntry(
            packageName = packageName,
            dir = d,
            dexCount = dexes.size,
            sizeBytes = dumpFiles(d).sumOf { it.length() },
            lastModified = dexes.maxOf { it.lastModified() },
            label = label,
            icon = icon,
        )
    }

    fun usageBytes(): Long = roots().flatMap { scanRoot(it, withAppInfo = false) }.sumOf { it.sizeBytes }

    /** Deletes every dump of [packageName]. Returns the bytes freed. */
    fun delete(packageName: String): Long =
        roots().sumOf { root -> deleteDir(File(root, packageName)) }

    /** Deletes one dump directory (must be a dump entry under a root). Returns the bytes freed. */
    fun deleteDir(dir: File): Long {
        val entry = entryFor(dir, withAppInfo = false) ?: return 0L
        val parent = entry.dir.parentFile ?: return 0L
        if (roots().none { it.path == parent.path }) return 0L
        // Delete only dumper-written files, then the folder if (and only if) nothing else is in it.
        // Never deleteRecursively: a custom output root may hold the user's own files.
        var freed = 0L
        for (f in dumpFiles(entry.dir)) {
            val size = f.length()
            if (f.delete()) freed += size
        }
        entry.dir.delete()
        return freed
    }

    private fun dumpFiles(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && isDumpFile(f) }?.toList().orEmpty()

    private fun isDumpFile(f: File): Boolean = DUMP_FILE.matches(f.name)

    /** Deletes every dump. Returns the bytes freed. */
    fun clearAll(): Long =
        roots().flatMap { scanRoot(it, withAppInfo = false) }.sumOf { deleteDir(it.dir) }

    /** Deletes share zips and imported APK copies not in use. Returns the bytes freed. */
    fun clearCache(): Long {
        var freed = 0L
        File(context.cacheDir, ExportUtil.EXPORT_DIR).listFiles()?.forEach { f ->
            val size = f.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
            if (f.deleteRecursively()) freed += size
        }
        importFiles().forEach { f ->
            if (f.absolutePath == activeImportPath) return@forEach
            val size = f.length()
            if (f.delete()) freed += size
        }
        return freed
    }

    /** Bytes [clearCache] would free (approximately). */
    fun cacheBytes(): Long {
        val export = File(context.cacheDir, ExportUtil.EXPORT_DIR).walkBottomUp()
            .filter { it.isFile }.sumOf { it.length() }
        return export + importFiles().filter { it.absolutePath != activeImportPath }.sumOf { it.length() }
    }

    /** Removes imported APK copies older than a day (left behind by a killed process). */
    fun cleanStaleImports() {
        val cutoff = System.currentTimeMillis() - STALE_IMPORT_MS
        importFiles().forEach { f ->
            if (f.absolutePath != activeImportPath && f.lastModified() < cutoff) f.delete()
        }
    }

    fun newImportFile(): File =
        File(context.cacheDir, "$IMPORT_PREFIX${System.currentTimeMillis()}$IMPORT_SUFFIX")

    private fun importFiles(): List<File> =
        context.cacheDir.listFiles { f ->
            f.isFile && f.name.startsWith(IMPORT_PREFIX) && f.name.endsWith(IMPORT_SUFFIX)
        }?.toList().orEmpty()

    private fun scanRoot(root: File, withAppInfo: Boolean): List<DumpEntry> =
        root.listFiles { f -> f.isDirectory }?.mapNotNull { entryFor(it, withAppInfo) }.orEmpty()

    private fun canonical(file: File): File? = runCatching { file.canonicalFile }.getOrNull()

    /** The sandbox's virtual filesystem (installed guest apps, data) is off limits. */
    private fun isProtected(dir: File): Boolean {
        val path = dir.path
        return path.split('/').contains("virtual")
    }
}
