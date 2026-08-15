package org.frknkrc44.hma_oss.zygote.service

import icu.nullptr.hidemyapplist.common.JsonConfig
import icu.nullptr.hidemyapplist.common.Utils.cleanRemnantsFromConfig
import icu.nullptr.hidemyapplist.common.Utils.generateRandomString
import org.frknkrc44.hma_oss.common.BuildConfig
import org.frknkrc44.hma_oss.zygote.util.Logcat.logI
import org.frknkrc44.hma_oss.zygote.util.Logcat.logW
import java.io.File

class ConfigStore {
    companion object {
        private const val TAG = "ConfigStore"
    }

    lateinit var dataDir: String
        private set
    lateinit var configFile: File
        private set
    lateinit var presetCacheFileOld: File
        private set
    lateinit var presetCacheFileNew: File
        private set
    lateinit var filterCountFile: File
        private set
    lateinit var logFile: File
        private set
    lateinit var oldLogFile: File
        private set

    var config = JsonConfig()
        private set

    fun searchDataDir() {
        File("/data/system").list()?.forEach {
            if (it.startsWith("hide_my_applist")) {
                if (!this::dataDir.isInitialized) {
                    val newDir = File("/data/misc/$it")
                    File("/data/system/$it").renameTo(newDir)
                    dataDir = newDir.path
                } else {
                    File("/data/system/$it").deleteRecursively()
                }
            }
        }
        File("/data/misc").list()?.forEach {
            if (it.startsWith("hide_my_applist")) {
                if (!this::dataDir.isInitialized) {
                    dataDir = "/data/misc/$it"
                } else if (dataDir != "/data/misc/$it") {
                    File("/data/misc/$it").deleteRecursively()
                }
            }
        }
        if (!this::dataDir.isInitialized) {
            dataDir = "/data/misc/hide_my_applist_" + generateRandomString(
                16,
                ('a'..'z').toList()
            )
        }

        File("$dataDir/log").mkdirs()
        configFile = File("$dataDir/config.json")
        presetCacheFileOld = File("$dataDir/preset_cache.json")
        presetCacheFileNew = File("$dataDir/preset_cache_v2.json")
        filterCountFile = File("$dataDir/filter_count.json")
        logFile = File("$dataDir/log/runtime.log")
        oldLogFile = File("$dataDir/log/old.log")
        logFile.renameTo(oldLogFile)
        logFile.createNewFile()

        logI(TAG) { "Data dir: $dataDir" }
    }

    fun deleteLegacyFiles() {
        File("$dataDir/filter_count").also {
            runCatching {
                if (it.exists()) it.delete()
            }.onFailure { e ->
                logW(TAG, e) { "Failed to delete filter count, skip it" }
            }
        }
        presetCacheFileOld.also {
            runCatching {
                if (it.exists()) it.delete()
            }.onFailure { e ->
                logW(TAG, e) { "Failed to delete preset cache, skip it" }
            }
        }
    }

    fun loadFromDisk(): Boolean {
        deleteLegacyFiles()
        if (!configFile.exists()) {
            logI(TAG) { "Config file not found" }
            return false
        }

        val loading = try {
            JsonConfig.parse(configFile.readText())
        } catch (it: Throwable) {
            logW(TAG, it) { "Failed to parse config.json, skip it" }
            return false
        }

        if (loading.configVersion != BuildConfig.CONFIG_VERSION) {
            logW(TAG) { "Config version mismatch, need to reload" }
            return false
        }

        apply(loading)
        logI(TAG) { "Config loaded" }
        return true
    }

    fun apply(newConfig: JsonConfig) {
        newConfig.cleanRemnantsFromConfig()
        config = newConfig
    }

    fun writeJson(json: String) {
        configFile.writeText(json)
    }

    fun writeBytes(bytes: ByteArray) {
        configFile.writeBytes(bytes)
    }

    fun readJson(): String = config.toString()
}
