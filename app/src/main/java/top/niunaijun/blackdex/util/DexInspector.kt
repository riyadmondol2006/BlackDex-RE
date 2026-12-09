package top.niunaijun.blackdex.util

import android.content.Context
import top.niunaijun.blackdex.R
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.NumberFormat
import java.util.Locale

/** Header facts of one dumped `.dex` file. Counts are 0 when unknown (invalid/compact). */
data class DexStat(
    val file: File,
    val size: Long,
    /** Standard `dex\n0xx\0` or compact `cdex` magic present. */
    val valid: Boolean,
    /** ART compact dex: only the size is reported. */
    val compact: Boolean,
    /** The file is shorter than the header's file_size. */
    val truncated: Boolean,
    val classes: Int,
    val methods: Int,
    val strings: Int,
    /** SHA-1 signature from the header (bytes 12..32), null when the header can't be read. */
    val signatureHex: String?,
)

/** Totals over the unique dex files of one dump directory. */
data class DumpSummary(
    /** Unique dex files, largest first. */
    val dexes: List<DexStat>,
    val totalSize: Long,
    val totalClasses: Int,
    val totalMethods: Int,
    /** Files skipped because another file has the same signature. */
    val duplicates: Int,
    /** Only a tiny shell was captured — the real code is probably still encrypted/unloaded. */
    val shellOnly: Boolean,
)

/**
 * Cheap, header-only inspection of dumped dex files: reads just the first 0x70 bytes of each file,
 * so summarising a large dump costs a few small reads regardless of dex size.
 */
object DexInspector {

    private const val HEADER_SIZE = 0x70
    private const val OFF_SIGNATURE = 12
    private const val SIGNATURE_LEN = 20
    private const val OFF_FILE_SIZE = 32
    private const val OFF_STRING_IDS_SIZE = 56
    private const val OFF_METHOD_IDS_SIZE = 88
    private const val OFF_CLASS_DEFS_SIZE = 96

    /** Below this many classes a dump is almost certainly only a packer shell. */
    private const val SHELL_CLASS_THRESHOLD = 50

    /** Packed apps keep a slightly larger stub; be more suspicious of them. */
    private const val SHELL_CLASS_THRESHOLD_PACKED = 200

    fun isDexFile(file: File): Boolean =
        file.isFile && file.name.endsWith(".dex", ignoreCase = true)

    fun dexFiles(dir: File): List<File> =
        dir.listFiles { f -> isDexFile(f) }?.toList().orEmpty()

    fun inspect(file: File): DexStat {
        val length = file.length()
        val header = ByteArray(HEADER_SIZE)
        val read = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                var total = 0
                while (total < HEADER_SIZE) {
                    val n = raf.read(header, total, HEADER_SIZE - total)
                    if (n < 0) break
                    total += n
                }
                total
            }
        }.getOrDefault(0)

        val isStandard = read >= 8 && header[0] == 'd'.code.toByte() && header[1] == 'e'.code.toByte() &&
            header[2] == 'x'.code.toByte() && header[3] == '\n'.code.toByte() &&
            isDigit(header[4]) && isDigit(header[5]) && isDigit(header[6]) && header[7] == 0.toByte()
        val isCompact = read >= 4 && header[0] == 'c'.code.toByte() && header[1] == 'd'.code.toByte() &&
            header[2] == 'e'.code.toByte() && header[3] == 'x'.code.toByte()

        if (!isStandard && !isCompact) {
            return DexStat(file, length, false, false, false, 0, 0, 0, null)
        }
        val signature = if (read >= OFF_SIGNATURE + SIGNATURE_LEN) {
            toHex(header, OFF_SIGNATURE, SIGNATURE_LEN)
        } else null
        if (isCompact || read < HEADER_SIZE) {
            return DexStat(file, length, true, isCompact, read < HEADER_SIZE && !isCompact, 0, 0, 0, signature)
        }

        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val declaredSize = buf.getInt(OFF_FILE_SIZE).toLong() and 0xFFFFFFFFL
        return DexStat(
            file = file,
            size = length,
            valid = true,
            compact = false,
            truncated = length < declaredSize,
            classes = buf.getInt(OFF_CLASS_DEFS_SIZE).coerceAtLeast(0),
            methods = buf.getInt(OFF_METHOD_IDS_SIZE).coerceAtLeast(0),
            strings = buf.getInt(OFF_STRING_IDS_SIZE).coerceAtLeast(0),
            signatureHex = signature,
        )
    }

    /**
     * Summarises every `.dex` in [dir] (`*.bak` and other files are ignored). Files sharing a
     * header signature are the same dex dumped twice (e.g. `hook_*` and `cookie_*`) and count once.
     */
    fun summarize(dir: File, packerProtected: Boolean = false): DumpSummary {
        val stats = dexFiles(dir).map { inspect(it) }
            .sortedWith(compareByDescending<DexStat> { it.size }.thenBy { it.file.name })
        val seen = HashSet<String>()
        val unique = ArrayList<DexStat>(stats.size)
        var duplicates = 0
        for (stat in stats) {
            val sig = stat.signatureHex
            if (sig != null && !seen.add(sig)) {
                duplicates++
            } else {
                unique.add(stat)
            }
        }
        val classes = unique.sumOf { it.classes }
        val counted = unique.any { it.valid && !it.compact }
        val threshold = if (packerProtected) SHELL_CLASS_THRESHOLD_PACKED else SHELL_CLASS_THRESHOLD
        return DumpSummary(
            dexes = unique,
            totalSize = unique.sumOf { it.size },
            totalClasses = classes,
            totalMethods = unique.sumOf { it.methods },
            duplicates = duplicates,
            shellOnly = unique.isNotEmpty() && counted && classes < threshold,
        )
    }

    /** "2 dex · 6.8 MB · 5,336 classes · 41,210 methods" (counts omitted when unknown). */
    fun formatSummary(context: Context, summary: DumpSummary): String {
        val res = context.resources
        val parts = mutableListOf(
            res.getQuantityString(R.plurals.dex_count, summary.dexes.size, summary.dexes.size),
            formatSize(summary.totalSize),
        )
        if (summary.dexes.any { it.valid && !it.compact }) {
            parts += res.getQuantityString(
                R.plurals.class_count, summary.totalClasses, formatCount(summary.totalClasses)
            )
            parts += res.getQuantityString(
                R.plurals.method_count, summary.totalMethods, formatCount(summary.totalMethods)
            )
        }
        return parts.joinToString(" · ")
    }

    /** One line per dex for the detail sheet. */
    fun formatDex(context: Context, stat: DexStat): String {
        val res = context.resources
        val parts = mutableListOf(formatSize(stat.size))
        when {
            !stat.valid -> parts += context.getString(R.string.dex_invalid)
            stat.compact -> parts += context.getString(R.string.dex_compact)
            else -> {
                parts += res.getQuantityString(R.plurals.class_count, stat.classes, formatCount(stat.classes))
                parts += res.getQuantityString(R.plurals.method_count, stat.methods, formatCount(stat.methods))
            }
        }
        if (stat.truncated) parts += context.getString(R.string.dex_truncated)
        return parts.joinToString(" · ")
    }

    fun formatCount(n: Int): String = NumberFormat.getIntegerInstance().format(n.toLong())

    /** Binary (1024-based) size, e.g. "6.8 MB". */
    fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes / 1024.0
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
    }

    private fun isDigit(b: Byte) = b >= '0'.code.toByte() && b <= '9'.code.toByte()

    private fun toHex(bytes: ByteArray, offset: Int, len: Int): String {
        val sb = StringBuilder(len * 2)
        for (i in offset until offset + len) {
            sb.append(String.format(Locale.ROOT, "%02x", bytes[i].toInt() and 0xFF))
        }
        return sb.toString()
    }
}
