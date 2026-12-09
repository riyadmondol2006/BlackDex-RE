package top.niunaijun.blackdex.data.entity

import android.graphics.drawable.Drawable
import java.io.File

/** One dump directory (`<root>/<package>/` holding at least one `.dex`). */
data class DumpEntry(
    val packageName: String,
    val dir: File,
    /** Number of `.dex` files on disk (duplicates included). */
    val dexCount: Int,
    /** Bytes used by everything in [dir]. */
    val sizeBytes: Long,
    /** Newest `.dex` modification time. */
    val lastModified: Long,
    /** App label, or [packageName] when the app is not installed. */
    val label: String,
    val icon: Drawable?,
)
