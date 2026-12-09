package top.niunaijun.blackdex.data

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Build
import android.net.Uri
import android.webkit.URLUtil
import androidx.lifecycle.MutableLiveData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.BlackBoxCore.getPackageManager
import top.niunaijun.blackbox.BlackDexCore
import top.niunaijun.blackbox.utils.AbiUtils
import top.niunaijun.blackdex.R
import top.niunaijun.blackdex.app.App
import top.niunaijun.blackdex.app.AppManager
import top.niunaijun.blackdex.data.entity.AppInfo
import top.niunaijun.blackdex.data.entity.DumpInfo
import top.niunaijun.blackdex.util.PackerDetector
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 *
 * @Description:
 * @Author: wukaicheng
 * @CreateDate: 2021/5/23 14:29
 */
class DexDumpRepository {

    fun getAppList(mAppListLiveData: MutableLiveData<List<AppInfo>>) {

        val pm = getPackageManager()
        val installedApplications: List<ApplicationInfo> = pm.getInstalledApplications(0)
        val installedList = mutableListOf<AppInfo>()

        val showSystem = AppManager.mBlackBoxLoader.isShowSystemApps()
        for (installedApplication in installedApplications) {
            val file = File(installedApplication.sourceDir)

            val isSystem = (installedApplication.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (isSystem && !showSystem) continue
            if (installedApplication.packageName == App.getContext().packageName) continue

            if (!AbiUtils.isSupport(file)) continue

            val scan = PackerDetector.scan(file)
            val packageInfo = runCatching {
                pm.getPackageInfo(installedApplication.packageName, 0)
            }.getOrNull()
            val splits = installedApplication.splitSourceDirs.orEmpty()
            val info = AppInfo(
                    name = installedApplication.loadLabel(pm).toString(),
                    packageName = installedApplication.packageName,
                    icon = installedApplication.loadIcon(pm),
                    packer = scan.packer,
                    system = isSystem,
                    versionName = packageInfo?.versionName,
                    versionCode = packageInfo?.let { versionCodeOf(it) } ?: 0L,
                    targetSdk = installedApplication.targetSdkVersion,
                    minSdk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        installedApplication.minSdkVersion
                    } else 0,
                    apkSize = file.length() + splits.sumOf { File(it).length() },
                    splitCount = splits.size,
                    abis = (scan.abis + splitAbis(splits)).distinct(),
            )
            installedList.add(info)
        }

        installedList.sortBy { it.name.lowercase() }
        mAppListLiveData.postValue(installedList)
    }

    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else info.versionCode.toLong()

    /** ABIs of config splits such as `split_config.arm64_v8a.apk` (bundles keep libs there). */
    private fun splitAbis(splits: Array<out String>): List<String> = splits.mapNotNull { path ->
        val name = File(path).name.removeSuffix(".apk")
        val abi = name.substringAfter("config.", "").replace('_', '-')
        abi.takeIf { it in AppInfo.ABIS_64 || it in AppInfo.ABIS_32 }
    }

    /**
     * Installs [source] into the sandbox, launches it, and waits for the dump to finish.
     *
     * This is a `suspend` function run from the ViewModel's scope, so the wait is cancelled
     * automatically when the ViewModel is cleared.
     *
     * The dump monitor is the primary completion signal (see MainViewModel); this poll is the
     * fallback for when the monitor never fires (e.g. the sandbox process was killed). It must not
     * trust whatever is already in the output dir: the sandbox only wipes it once the guest binds
     * (after our first poll), and the dumper writes in two passes ~1.5 s apart. So the dump counts
     * as done only once the guest process is gone (after a settle grace) or the cap is reached,
     * and it is a SUCCESS only if the dir holds `.dex` files written by THIS run.
     */
    suspend fun dumpDex(source: String, dexDumpLiveData: MutableLiveData<DumpInfo>) {
        dexDumpLiveData.postValue(DumpInfo(DumpInfo.LOADING))
        val startMs = System.currentTimeMillis()
        val result = withContext(Dispatchers.IO) {
            when {
                URLUtil.isValidUrl(source) -> BlackDexCore.get().dumpDex(Uri.parse(source))
                source.contains("/") -> BlackDexCore.get().dumpDex(File(source))
                else -> BlackDexCore.get().dumpDex(source)
            }
        }
        if (result == null) {
            dexDumpLiveData.postValue(DumpInfo(DumpInfo.TIMEOUT))
            return
        }

        val packageName = result.packageName
        val dir = File(BlackBoxCore.get().dexDumpDir, packageName)
        val freshAfter = startMs - FRESH_SLACK_MS
        // fixCodeItem rebuilds every method body and can legitimately run for minutes.
        val capMs = if (AppManager.mBlackBoxLoader.isFixCodeItem()) FIX_CODE_CAP_MS else NORMAL_CAP_MS
        val waitStart = System.currentTimeMillis()
        var seenRunning = false
        while (true) {
            delay(POLL_MS)
            coroutineContext.ensureActive()
            val elapsed = System.currentTimeMillis() - waitStart
            val running = withContext(Dispatchers.IO) { BlackDexCore.get().isRunning }
            if (running) seenRunning = true
            // Grace period before trusting isRunning==false: launchApk may return a beat before
            // the guest process is actually up. If we never saw it running, wait a bit longer
            // unless fresh output already proves it came and went.
            if (!running && elapsed > SETTLE_MS &&
                (seenRunning || elapsed > START_GRACE_MS || hasFreshDex(dir, freshAfter))
            ) break
            if (elapsed > capMs) break
        }

        if (hasFreshDex(dir, freshAfter)) {
            dexDumpLiveData.postValue(
                DumpInfo(DumpInfo.SUCCESS, App.getContext().getString(R.string.dex_save, dir.absolutePath), dir.absolutePath)
            )
        } else {
            dexDumpLiveData.postValue(DumpInfo(DumpInfo.TIMEOUT))
        }
    }

    private suspend fun hasFreshDex(dir: File, notBefore: Long): Boolean = withContext(Dispatchers.IO) {
        dir.listFiles()?.any {
            it.isFile && it.name.endsWith(".dex") && it.lastModified() >= notBefore
        } == true
    }

    companion object {
        private const val POLL_MS = 1_000L
        private const val SETTLE_MS = 3_000L
        /** How long to wait for a guest process we never saw start. */
        private const val START_GRACE_MS = 15_000L
        /** Clock/mtime granularity slack when deciding a dex was written by this run. */
        private const val FRESH_SLACK_MS = 2_000L
        private const val NORMAL_CAP_MS = 90_000L
        private const val FIX_CODE_CAP_MS = 10 * 60_000L
    }
}
