package top.niunaijun.blackdex.view.base

/**
 * Entry point for "Open with" / Share of an APK. It is a separate activity from the launcher
 * [WelcomeActivity] with an empty task affinity and no history: if the filters lived on the
 * launcher activity (the root of our task), a NEW_TASK hand-off while the app is already open
 * would just bring the task to the front and the APK would never be imported. Each hand-off
 * here is a fresh instance that forwards the APK to MainActivity and finishes.
 */
class ImportApkActivity : WelcomeActivity()
