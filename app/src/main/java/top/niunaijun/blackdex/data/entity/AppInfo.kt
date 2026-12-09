package top.niunaijun.blackdex.data.entity

import android.graphics.drawable.Drawable
import top.niunaijun.blackdex.util.PackerInfo

data class AppInfo(
    val name: String,
    val packageName: String,
    val icon: Drawable,
    val packer: PackerInfo = PackerInfo.NONE,
    val system: Boolean = false,
    val versionName: String? = null,
    val versionCode: Long = 0L,
    val targetSdk: Int = 0,
    /** 0 when unknown (ApplicationInfo.minSdkVersion needs API 24+). */
    val minSdk: Int = 0,
    /** Base APK plus all split APKs, in bytes. */
    val apkSize: Long = 0L,
    val splitCount: Int = 0,
    /** Native ABIs shipped (`lib/<abi>/` entries or `config.<abi>` splits); empty = no native code. */
    val abis: List<String> = emptyList(),
) {
    /** Ships native code only for 32-bit ABIs, so a 64-bit host dumps it in the 32-bit helper. */
    val is32BitOnly: Boolean
        get() = abis.isNotEmpty() && abis.none { it in ABIS_64 } && abis.any { it in ABIS_32 }

    companion object {
        val ABIS_64 = setOf("arm64-v8a", "x86_64", "riscv64")
        val ABIS_32 = setOf("armeabi-v7a", "armeabi", "x86")
    }
}
