package org.frknkrc44.hma_oss.zygote.service

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.IPackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.provider.Settings
import android.util.Log
import icu.nullptr.hidemyapplist.common.AppPresets
import icu.nullptr.hidemyapplist.common.Constants
import icu.nullptr.hidemyapplist.common.Constants.PARCEL_TYPE_CONFIG
import icu.nullptr.hidemyapplist.common.Constants.PARCEL_TYPE_LOG
import icu.nullptr.hidemyapplist.common.FilterHolder
import icu.nullptr.hidemyapplist.common.HidePolicy
import icu.nullptr.hidemyapplist.common.IHMAService
import icu.nullptr.hidemyapplist.common.JsonConfig
import icu.nullptr.hidemyapplist.common.RiskyPackageUtils
import icu.nullptr.hidemyapplist.common.SettingsPresets
import icu.nullptr.hidemyapplist.common.Utils.binderLocalScope
import icu.nullptr.hidemyapplist.common.Utils.conflictedModules
import icu.nullptr.hidemyapplist.common.Utils.getInstalledApplicationsCompat
import icu.nullptr.hidemyapplist.common.Utils.getPackageInfoCompat
import icu.nullptr.hidemyapplist.common.Utils.isAppInstalled
import icu.nullptr.hidemyapplist.common.settings_presets.ReplacementItem
import org.frknkrc44.hma_oss.common.BuildConfig
import org.frknkrc44.hma_oss.zygote.hook.IFrameworkHook
import org.frknkrc44.hma_oss.zygote.util.BrowserUtils
import org.frknkrc44.hma_oss.zygote.util.BrowserUtils.getDefaultBrowser
import org.frknkrc44.hma_oss.zygote.util.Logcat.logD
import org.frknkrc44.hma_oss.zygote.util.Logcat.logE
import org.frknkrc44.hma_oss.zygote.util.Logcat.logI
import org.frknkrc44.hma_oss.zygote.util.Logcat.logW
import org.frknkrc44.hma_oss.zygote.util.Logcat.logWithLevel
import org.frknkrc44.hma_oss.zygote.util.ServiceUtils.findAndVerifyAppSignature
import org.frknkrc44.hma_oss.zygote.util.ServiceUtils.packageManager
import org.frknkrc44.hma_oss.zygote.util.WebViewUtils
import org.frknkrc44.hma_oss.zygote.util.WebViewUtils.getWebviewProvider
import org.frknkrc44.hma_oss.zygote.util.ZLUtils.callMethodWithTypes
import rikka.hidden.compat.ActivityManagerApis
import java.io.BufferedWriter
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.lang.reflect.Modifier

class HMAService(val pms: IPackageManager, val pmn: Any?, private var managerWorkMode: Int) : IHMAService.Stub() {

    companion object {
        private const val TAG = "HMA-Service"
        var service: HMAService? = null
    }

    @Volatile
    private var logcatAvailable = false

    private val configStore = ConfigStore()
    private val presetRepository = PresetRepository(pms)

    private val configFile get() = configStore.configFile
    private val presetCacheFileNew get() = configStore.presetCacheFileNew
    private val filterCountFile get() = configStore.filterCountFile
    private val logFile get() = configStore.logFile
    private val oldLogFile get() = configStore.oldLogFile

    private val configLock = Any()
    private val loggerLock = Any()
    val systemApps = mutableSetOf<String>()
    private val frameworkHooks = mutableSetOf<IFrameworkHook>()
    internal var appUid = 0
        private set

    val config get() = configStore.config

    private val filterStats = FilterStats()
    val filterHolder: FilterHolder
        get() = filterStats.snapshot()

    @Volatile
    var hidePolicy: HidePolicy = HidePolicy.empty
        private set

    private var logWriter: BufferedWriter? = null

    init {
        configStore.searchDataDir()
        service = this
        logcatAvailable = true
        filterStats.attach(filterCountFile)
        loadFilterCount()
        loadConfig()

        appUid = findAndVerifyAppSignature(pms)

        if (managerWorkMode != Constants.MANAGER_WORK_MODE_NO_HOOKS) {
            frameworkHooks.addAll(HookInstaller.install(pms, systemApps))

            AppPresets.instance.loggerFunction = { level, msg ->
                logWithLevel(level, "AppPresets", msg = msg)
            }
            loadPresetCache()
            rebuildHidePolicy()

            managerWorkMode = Constants.MANAGER_WORK_MODE_OK
        }

        logI(TAG) { "HMA service initialized in mode $managerWorkMode" }
    }

    private fun loadConfig() {
        if (configStore.loadFromDisk()) {
            rebuildHidePolicy()
        }
    }

    private fun loadFilterCount() {
        if (!filterCountFile.exists()) {
            logI(TAG) { "Filter count file not found" }
            return
        }
        val loading = runCatching {
            val json = filterCountFile.readText()
            FilterHolder.parse(json)
        }.getOrElse {
            logE(TAG, it) { "Failed to parse filter_count.json" }
            return
        }
        filterStats.load(loading)
        logI(TAG) { "Filter counts loaded" }
    }

    private fun loadPresetCache() {
        val fromCache = presetRepository.loadFromDisk(presetCacheFileNew)
        reloadPresets(!fromCache)
    }

    fun increasePMFilterCount(callingUid: Int?, amount: Int = 1) = increaseFilterCount(
        callingUid, amount, FilterHolder.FilterType.PACKAGE_MANAGER
    )

    fun increasePMFilterCount(caller: String?, amount: Int = 1) = increaseFilterCount(
        caller, amount, FilterHolder.FilterType.PACKAGE_MANAGER
    )

    fun increaseALFilterCount(caller: String?, amount: Int = 1) = increaseFilterCount(
        caller, amount, FilterHolder.FilterType.ACTIVITY_LAUNCH
    )

    fun increaseInstallerFilterCount(callingUid: Int?, amount: Int = 1) = increaseFilterCount(
        callingUid, amount, FilterHolder.FilterType.INSTALLER
    )

    fun increaseInstallerFilterCount(caller: String?, amount: Int = 1) = increaseFilterCount(
        caller, amount, FilterHolder.FilterType.INSTALLER
    )

    fun increaseSettingsFilterCount(caller: String?, amount: Int = 1) = increaseFilterCount(
        caller, amount, FilterHolder.FilterType.SETTINGS
    )

    fun increaseOthersFilterCount(caller: String?, amount: Int = 1) = increaseFilterCount(
        caller, amount, FilterHolder.FilterType.OTHERS
    )

    fun increaseFilterCount(uid: Int?, amount: Int = 1, filterType: FilterHolder.FilterType) {
        if (uid == null || amount < 1) return

        val caller = HMAServiceCache.instance.findCallerByUid(uid) ?: return

        return increaseFilterCount(caller, amount, filterType)
    }

    fun increaseFilterCount(caller: String?, amount: Int = 1, filterType: FilterHolder.FilterType) {
        if (caller == null || amount < 1) return
        filterStats.increment(caller, amount, filterType)
    }

    fun isHookEnabled(packageName: String?) = hidePolicy.isHookEnabled(packageName)

    fun isAnySettingsReplacementsEnabled(packageName: String?) =
        hidePolicy.isAnySettingsReplacementsEnabled(packageName)

    fun isAppDataIsolationExcluded(packageName: String?) =
        hidePolicy.isAppDataIsolationExcluded(packageName)

    fun getSpoofedSetting(caller: String?, name: String?, database: String): ReplacementItem? {
        if (caller == null || name == null) return null

        val templates = getEnabledSettingsTemplates(caller)
        val replacement = config.settingsTemplates.firstNotNullOfOrNull { (key, value) ->
            if (key in templates) value.settingsList.firstOrNull { it.name == name } else null
        }
        if (replacement != null) return replacement

        val presets = getEnabledSettingsPresets(caller)
        if (presets.isNotEmpty()) {
            for (presetName in presets) {
                val preset = SettingsPresets.instance.getPresetByName(presetName)
                val replacement = preset?.getSpoofedValue(name)
                if (replacement?.database == database) return replacement
            }
        }

        return null
    }

    fun getEnabledSettingsTemplates(caller: String?) =
        hidePolicy.getEnabledSettingsTemplates(caller)

    fun getEnabledSettingsPresets(caller: String?) =
        hidePolicy.getEnabledSettingsPresets(caller)

    fun isAppInGMSIgnoredPackages(caller: String, query: String) =
        (caller in Constants.gmsPackages) && RiskyPackageUtils.instance.appHasGMSConnection(query)

    fun shouldHide(caller: String?, query: String?, userId: Int) =
        hidePolicy.shouldHide(caller, query, userId)

    fun getRestrictedZygotePermissions(caller: String?) =
        hidePolicy.getRestrictedZygotePermissions(caller)

    fun shouldHideActivityLaunch(caller: String?, query: String?, userId: Int) =
        hidePolicy.shouldHideActivityLaunch(caller, query, userId)

    fun shouldHideInstallationSource(caller: String?, query: String?, callingUser: Int): Int {
        val mode = hidePolicy.installationSourceMode(caller, query)
        if (mode == Constants.FAKE_INSTALLATION_SOURCE_DISABLED) {
            return Constants.FAKE_INSTALLATION_SOURCE_DISABLED
        }
        if (caller == null || query == null) return Constants.FAKE_INSTALLATION_SOURCE_DISABLED
        logD(TAG) { "@shouldHideInstallationSource $caller: $query" }

        val installed = try {
            val cached = HMAServiceCache.instance.getInstalled(query, callingUser)
            if (cached != null) {
                cached
            } else {
                val value = pms.isAppInstalled(query, callingUser)
                HMAServiceCache.instance.putInstalled(query, callingUser, value)
                value
            }
        } catch (e: Throwable) {
            logD(TAG, e) { "@shouldHideInstallationSource UID error for $caller, $callingUser" }
            return Constants.FAKE_INSTALLATION_SOURCE_DISABLED
        }
        logD(TAG) { "@shouldHideInstallationSource UID for $caller, ${callingUser}: $query, $installed" }
        if (!installed) return Constants.FAKE_INSTALLATION_SOURCE_DISABLED

        return mode
    }

    fun rebuildHidePolicy() {
        hidePolicy = HidePolicy.from(
            config = config,
            systemApps = systemApps,
            presetPackages = { name ->
                AppPresets.instance.getPresetByName(name)?.packages ?: emptySet()
            },
            appHasGms = { pkg -> RiskyPackageUtils.instance.appHasGMSConnection(pkg) },
            webViewProvider = { getWebviewProvider() },
            defaultBrowser = { userId -> getDefaultBrowser(userId) },
        )
    }

    fun ensureManagerWorkModeOK(silent: Boolean = false): Boolean {
        if (managerWorkMode == Constants.MANAGER_WORK_MODE_NO_HOOKS) {
            if (!silent) logW(TAG) { "Cannot write while in no hooks mode" }
            return false
        }

        return true
    }

    fun addLog(parsedMsg: String) {
        if (!ensureManagerWorkModeOK(true)) return

        synchronized(loggerLock) {
            if (!logcatAvailable) return
            if (logFile.length() / 1024 > config.maxLogSize) clearLogs()
            try {
                val writer = logWriter ?: OutputStreamWriter(
                    FileOutputStream(logFile, true),
                    Charsets.UTF_8,
                ).buffered(8192).also { logWriter = it }
                writer.append(parsedMsg)
                writer.flush()
            } catch (e: Throwable) {
                logWriter = null
                logE(TAG, e) { "Failed to append log" }
            }
        }
    }

    override fun writeConfig(json: String) {
        if (!ensureManagerWorkModeOK()) return

        synchronized(configLock) {
            runCatching {
                val newConfig = JsonConfig.parse(json)
                if (newConfig.configVersion != BuildConfig.CONFIG_VERSION) {
                    logW(TAG) { "Sync config: version mismatch, need reboot" }
                    return
                }
                configStore.apply(newConfig)
                configStore.writeJson(json)
                HMAServiceCache.instance.clearUidCache()
                WebViewUtils.invalidate()
                BrowserUtils.invalidate()
                filterStats.retain(config.scope.keys)
                rebuildHidePolicy()
            }.onSuccess {
                logD(TAG) { "Config synced" }
            }.onFailure {
                return@synchronized
            }
        }

        writeFilterCount(true)
    }

    private fun writeFilterCount(force: Boolean = false) {
        if (!ensureManagerWorkModeOK()) return
        if (force) {
            filterStats.flushNow()
        }
    }

    override fun getServiceVersion() = BuildConfig.SERVICE_VERSION

    override fun getFilterCount() = filterStats.totalCount

    override fun getLogs() = synchronized(loggerLock) {
        logFile.readText()
    }

    override fun clearLogs() {
        if (!ensureManagerWorkModeOK()) return

        synchronized(loggerLock) {
            try {
                logWriter?.flush()
                logWriter?.close()
            } catch (_: Throwable) {
            }
            logWriter = null
            oldLogFile.delete()
            logFile.renameTo(oldLogFile)
            logFile.createNewFile()
        }
    }

    override fun handlePackageEvent(eventType: String?, packageName: String?, extras: Bundle?) {
        if (eventType == null || packageName == null) return

        HMAServiceCache.instance.invalidatePackage(packageName)
        WebViewUtils.invalidate()
        BrowserUtils.invalidate()

        when (eventType) {
            Intent.ACTION_PACKAGE_ADDED -> {
                if (packageName == BuildConfig.APP_PACKAGE_NAME && appUid < 0) {
                    appUid = findAndVerifyAppSignature(pms)
                }

                /**
                 * - Ignore when the default config was not available
                 * - Ignore for the manager app
                 * - Ignore for the package updates
                 * - Ignore when the target app had a config
                 */
                val isDefConfigApplied = config.defaultConfig != null &&
                        packageName != BuildConfig.APP_PACKAGE_NAME &&
                        extras?.getBoolean(Intent.EXTRA_REPLACING) != true &&
                        config.scope.putIfAbsent(packageName, config.defaultConfig!!) == null

                if (isDefConfigApplied) {
                    writeConfig(config.toString())
                }

                presetRepository.handleAdded(packageName) { preset ->
                    if (HMAServiceCache.instance.addIntoPresetCache(preset, packageName)) {
                        writePresetCache()
                        rebuildHidePolicy()
                    }
                }
            }
            Intent.ACTION_PACKAGE_REMOVED -> {
                if (extras?.getBoolean(Intent.EXTRA_REPLACING) == true) {
                    return
                }

                if (packageName == BuildConfig.APP_PACKAGE_NAME && appUid >= 0) {
                    logI(TAG) { "The manager app is uninstalled, looking for alternatives" }

                    appUid = findAndVerifyAppSignature(pms)
                }

                presetRepository.handleRemoved(packageName) { preset ->
                    if (HMAServiceCache.instance.removeFromPresetCache(preset, packageName)) {
                        writePresetCache()
                        rebuildHidePolicy()
                    }
                }
            }
        }
    }

    override fun getPackagesForPreset(presetName: String) =
        AppPresets.instance.getPresetByName(presetName)?.packages?.toTypedArray()

    override fun readConfig() = config.toString()

    override fun forceStop(packageName: String?, userId: Int) {
        binderLocalScope {
            runCatching {
                ActivityManagerApis.forceStopPackage(packageName, userId)
            }.onFailure { error ->
                this.log(Log.ERROR, TAG, error.stackTraceToString())
            }
        }
    }

    override fun log(level: Int, tag: String, message: String) {
        logWithLevel(level, tag) { message }
    }

    override fun getPackageNames(userId: Int) = binderLocalScope {
        pms.getInstalledApplicationsCompat(0L, userId).map { it.packageName }.toTypedArray()
    }

    override fun getPackageInfo(
        packageName: String,
        userId: Int
    ) = binderLocalScope {
        pms.getPackageInfoCompat(packageName, 0L, userId)
    }

    override fun listAllSettings(databaseName: String): Array<String> {
        val settingClass = when (databaseName) {
            Constants.SETTINGS_GLOBAL -> Settings.Global::class.java
            Constants.SETTINGS_SECURE -> Settings.Secure::class.java
            Constants.SETTINGS_SYSTEM -> Settings.System::class.java
            else -> throw IllegalArgumentException("Invalid database name $databaseName")
        }

        val readableVariables = settingClass.declaredFields.mapNotNull { field ->
            if (Modifier.isStatic(field.modifiers) && field.type.simpleName == "String") field.get(null) as String else null
        }

        return readableVariables.sorted().toTypedArray()
    }

    override fun getLogFileLocation(): String = logFile.absolutePath

    private fun reloadPresets(fromScratch: Boolean) {
        presetRepository.reload(fromScratch)
        rebuildHidePolicy()
        writePresetCache()
    }

    fun writePresetCache() {
        presetRepository.exportAndWrite(presetCacheFileNew)
    }

    override fun reloadPresetsFromScratch() = reloadPresets(true)

    override fun getDetailedFilterStats() = filterStats.snapshotJson()

    override fun clearFilterStats() {
        filterStats.clear()
    }

    override fun getServiceVersionName() = BuildConfig.APP_VERSION_NAME

    override fun getLoadedHooks(): Array<String> {
        val hookList = mutableListOf<String>()

        for ((className, hookElements) in BulkHooker.instance.hooks) {
            for (element in hookElements) {
                hookList.add(
                    JsonConfig.HookItem(
                        className,
                        element.methodName,
                        element.argumentCount,
                    ).toString()
                )
            }
        }

        return hookList.toTypedArray()
    }

    override fun readFD(type: Int): ParcelFileDescriptor {
        return when (type) {
            PARCEL_TYPE_LOG -> {
                ParcelFileDescriptor.open(logFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            PARCEL_TYPE_CONFIG -> {
                ParcelFileDescriptor.open(configFile, ParcelFileDescriptor.MODE_READ_ONLY)
            }
            else -> throw RemoteException("Invalid type for read: $type")
        }
    }

    override fun writeFD(type: Int, fd: ParcelFileDescriptor) {
        val receiveStream = FileInputStream(fd.fileDescriptor)

        when (type) {
            PARCEL_TYPE_CONFIG -> {
                writeConfig(receiveStream.readBytes().decodeToString())
            }
            else -> throw RemoteException("Invalid type for write: $type")
        }

        receiveStream.close()
        fd.close()
    }

    override fun getManagerWorkMode() = managerWorkMode

    override fun startMainActivityAsUser(packageName: String, userId: Int) = binderLocalScope {
        val pkgInfo = pms.getPackageInfoCompat(packageName, 0, userId)
                ?: throw RemoteException("Cannot find package info for $packageName")

        if (pkgInfo.applicationInfo?.enabled == true) {
            val intentToLaunch = getLaunchIntentForPackageAsUser(packageName, userId)
            if (intentToLaunch != null) {
                ActivityManagerApis.startActivity(intentToLaunch, null, userId)
            } else {
                throw RemoteException("No main activity found to launch this app")
            }
        } else {
            throw RemoteException("Package is disabled")
        }
    }

    override fun migrateData(packageName: String): Boolean {
        if (packageName !in conflictedModules) return false

        @SuppressLint("SdCardPath")
        fun getDataFile(): File? {
            // Android 11+
            val dataMirror = File("/data_mirror/data_ce/null/0/$packageName/files/config.json")
            if (dataMirror.exists()) return dataMirror

            // Android 10-
            val data = File("/data/data/$packageName/files/config.json")
            if (data.exists()) return data

            return null
        }

        val dataFile = getDataFile() ?: return false

        val bytes = dataFile.readBytes()
        configStore.writeBytes(bytes)

        return true
    }

    override fun reloadConfigFromFile() {
        val loading = runCatching {
            assert(configFile.exists())
            JsonConfig.parse(configFile.readText())
        }.getOrElse {
            logE(TAG, it) { "Failed to parse config.json" }
            return
        }

        configStore.apply(loading)
        HMAServiceCache.instance.clearUidCache()
        WebViewUtils.invalidate()
        BrowserUtils.invalidate()
        rebuildHidePolicy()
    }

    // This part is a copy of Android code
    fun getLaunchIntentForPackageAsUser(packageName: String, userId: Int): Intent? {
        // I am lazy to call IPackageManager
        @Suppress("UNCHECKED_CAST")
        fun queryIntentActivitiesAsUser(intent: Intent, userId: Int) = callMethodWithTypes(
            packageManager,
            "queryIntentActivitiesAsUser",
            arrayOf(
                Intent::class.java,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
            ),
            arrayOf(intent, /* flags */ 0, userId)
        ) as List<ResolveInfo>?

        val intentToResolve = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_INFO)
            setPackage(packageName)
        }

        var resolveInfos = queryIntentActivitiesAsUser(intentToResolve, userId)
        if (resolveInfos.isNullOrEmpty()) {
            intentToResolve.apply {
                removeCategory(Intent.CATEGORY_INFO)
                addCategory(Intent.CATEGORY_LAUNCHER)
                setPackage(packageName)
            }

            resolveInfos = queryIntentActivitiesAsUser(intentToResolve, userId)
        }

        return if (resolveInfos.isNullOrEmpty()) {
            null
        } else {
            Intent(intentToResolve).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK

                resolveInfos.first().activityInfo.let {
                    setClassName(it.packageName, it.name)
                }
            }
        }
    }
}
