package org.frknkrc44.hma_oss.zygote.service

import android.content.pm.ApplicationInfo
import android.content.pm.IPackageManager
import icu.nullptr.hidemyapplist.common.AppPresets
import icu.nullptr.hidemyapplist.common.PresetCache
import icu.nullptr.hidemyapplist.common.Utils.binderLocalScope
import icu.nullptr.hidemyapplist.common.Utils.getInstalledApplicationsCompat
import org.frknkrc44.hma_oss.zygote.util.Logcat.logD
import org.frknkrc44.hma_oss.zygote.util.Logcat.logE
import org.frknkrc44.hma_oss.zygote.util.Logcat.logI
import rikka.hidden.compat.UserManagerApis
import java.io.File

class PresetRepository(private val pms: IPackageManager) {
    companion object {
        private const val TAG = "PresetRepository"
    }

    fun loadFromDisk(cacheFile: File): Boolean {
        if (!cacheFile.exists()) return false
        val loading = runCatching {
            PresetCache.parse(cacheFile.readText())
        }.getOrElse {
            logE(TAG, it) { "Failed to parse preset cache V2" }
            return false
        }
        AppPresets.instance.importCache(loading)
        return true
    }

    fun reload(fromScratch: Boolean) {
        logI(TAG) { "Reloading presets " + if (fromScratch) "from scratch" else "over cache" }

        val apps = mutableListOf<ApplicationInfo>().apply {
            binderLocalScope {
                UserManagerApis.getUserIdsNoThrow().forEach { id ->
                    addAll(pms.getInstalledApplicationsCompat(0L, id))
                }
            }
        }

        AppPresets.instance.reloadPresets(apps, fromScratch)
        logI(TAG) { "All presets are loaded" }
    }

    fun exportAndWrite(cacheFile: File) {
        HMAServiceCache.instance.presetCache = AppPresets.instance.exportCache()
        runCatching {
            cacheFile.writeText(HMAServiceCache.instance.presetCache.toString())
            logD(TAG) { "Preset cache synced" }
        }.onFailure {
            logE(TAG, it) { "Failed to write into preset cache file" }
        }
    }

    fun handleAdded(packageName: String, onModifyCache: (String) -> Unit) {
        AppPresets.instance.handlePackageAdded(pms, packageName, onModifyCache)
    }

    fun handleRemoved(packageName: String, onModifyCache: (String) -> Unit) {
        AppPresets.instance.handlePackageRemoved(packageName, onModifyCache)
    }
}
