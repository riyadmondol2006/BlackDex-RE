package top.niunaijun.blackdex.view.base

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.IntentCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import top.niunaijun.blackdex.view.main.MainActivity

/**
 * Launcher splash and the "Open with" / Share target for APKs. An incoming APK is forwarded to
 * [MainActivity] (re-granting read access to the URI), which imports and dumps it.
 */
open class WelcomeActivity : BaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        val forward = Intent(this, MainActivity::class.java)
        val apk = if (savedInstanceState == null) extractApkUri(intent) else null
        if (apk != null) {
            forward.action = ACTION_IMPORT_APK
            forward.setDataAndType(apk, MIME_APK)
            forward.clipData = ClipData.newRawUri(null, apk)
            forward.addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        } else if (this is ImportApkActivity) {
            // No usable APK: still open the app in its own task, not the trampoline's.
            forward.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(forward)
        finish()
    }

    companion object {
        const val MIME_APK = "application/vnd.android.package-archive"

        /** Internal action: MainActivity is not exported, so only we can send it. */
        private const val ACTION_IMPORT_APK = "top.niunaijun.blackdex.action.IMPORT_APK"

        /** The APK of an ACTION_VIEW / ACTION_SEND intent, or null. */
        private fun extractApkUri(intent: Intent?): Uri? = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            else -> null
        }?.takeIf { it.scheme == "content" || it.scheme == "file" }

        /** The APK MainActivity should import, if [intent] was forwarded by this trampoline. */
        fun incomingApkUri(intent: Intent?): Uri? =
            if (intent?.action == ACTION_IMPORT_APK) intent.data else null
    }
}
