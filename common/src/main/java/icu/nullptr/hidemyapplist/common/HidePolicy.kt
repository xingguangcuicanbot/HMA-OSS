package icu.nullptr.hidemyapplist.common

import org.frknkrc44.hma_oss.common.BuildConfig

/**
 * Immutable hide-decision snapshot. Built when config or presets change; hook threads only read.
 */
class HidePolicy(
    private val appPackageName: String,
    private val webViewProtection: Boolean,
    private val disableActivityLaunchProtection: Boolean,
    private val ignoredPackagesForPresets: Set<String>,
    private val systemApps: Set<String>,
    private val callers: Map<String, CallerRules>,
    private val appHasGms: (String) -> Boolean,
    private val webViewProvider: () -> String?,
    private val defaultBrowser: (Int) -> String?,
) {
    class CallerRules(
        val useWhitelist: Boolean,
        val excludeSystemApps: Boolean,
        val extraAppList: Set<String>,
        val extraOppositeAppList: Set<String>,
        val templateApps: Set<String>,
        val presetApps: Set<String>,
        val hideInstallationSource: Boolean,
        val hideSystemInstallationSource: Boolean,
        val excludeTargetInstallationSource: Boolean,
        val invertActivityLaunchProtection: Boolean,
        val excludeVoldIsolation: Boolean,
        val applySettingsPresets: Set<String>,
        val applySettingTemplates: Set<String>,
        val restrictedZygotePermissions: List<Int>,
    )

    fun isHookEnabled(packageName: String?) = packageName != null && callers.containsKey(packageName)

    fun isAnySettingsReplacementsEnabled(packageName: String?): Boolean {
        val rules = callers[packageName] ?: return false
        return rules.applySettingsPresets.isNotEmpty() || rules.applySettingTemplates.isNotEmpty()
    }

    fun isAppDataIsolationExcluded(packageName: String?) =
        callers[packageName]?.excludeVoldIsolation == true

    fun getRestrictedZygotePermissions(caller: String?) =
        callers[caller]?.restrictedZygotePermissions

    fun getEnabledSettingsPresets(caller: String?) =
        callers[caller]?.applySettingsPresets ?: emptySet()

    fun getEnabledSettingsTemplates(caller: String?) =
        callers[caller]?.applySettingTemplates ?: emptySet()

    fun shouldHide(caller: String?, query: String?, userId: Int): Boolean {
        if (caller == null || query == null) return false
        if (caller == appPackageName) return false
        if (caller in Constants.packagesShouldNotHide || query in Constants.packagesShouldNotHide) return false
        if (caller == query) return false
        val rules = callers[caller] ?: return false

        if (webViewProtection) {
            val webviewProvider = webViewProvider()
            if (webviewProvider == caller || webviewProvider == query) return false
            val currentBrowser = defaultBrowser(userId)
            if (currentBrowser == caller || currentBrowser == query) return false
        }

        if (query in rules.extraAppList) return !rules.useWhitelist
        if (query in rules.extraOppositeAppList) return rules.useWhitelist

        if (query in rules.templateApps) {
            if (isAppInGmsIgnoredPackages(caller, query)) return false
            return !rules.useWhitelist
        }

        if (query !in ignoredPackagesForPresets && query in rules.presetApps) {
            val overriddenCaller = if (caller == Constants.VENDING_PACKAGE_NAME) {
                Constants.GMS_PACKAGE_NAME
            } else {
                caller
            }
            return !isAppInGmsIgnoredPackages(overriddenCaller, query)
        }

        if (rules.useWhitelist && rules.excludeSystemApps && query in systemApps) return false

        return rules.useWhitelist
    }

    fun shouldHideActivityLaunch(caller: String?, query: String?, userId: Int): Boolean {
        val rules = callers[caller] ?: return false
        if (!shouldHide(caller, query, userId)) return false
        return if (rules.invertActivityLaunchProtection) {
            disableActivityLaunchProtection
        } else {
            !disableActivityLaunchProtection
        }
    }

    /**
     * @return [Constants.FAKE_INSTALLATION_SOURCE_DISABLED] if this caller does not spoof,
     *   otherwise USER or SYSTEM. Caller still has to verify the query package is installed.
     */
    fun installationSourceMode(caller: String?, query: String?): Int {
        if (caller == null || query == null) return Constants.FAKE_INSTALLATION_SOURCE_DISABLED
        if (caller == appPackageName) return Constants.FAKE_INSTALLATION_SOURCE_DISABLED
        val rules = callers[caller] ?: return Constants.FAKE_INSTALLATION_SOURCE_DISABLED
        if (!rules.hideInstallationSource) return Constants.FAKE_INSTALLATION_SOURCE_DISABLED
        if (caller == query && rules.excludeTargetInstallationSource) {
            return Constants.FAKE_INSTALLATION_SOURCE_DISABLED
        }
        return if (query in systemApps) {
            if (rules.hideSystemInstallationSource) {
                Constants.FAKE_INSTALLATION_SOURCE_SYSTEM
            } else {
                Constants.FAKE_INSTALLATION_SOURCE_DISABLED
            }
        } else {
            Constants.FAKE_INSTALLATION_SOURCE_USER
        }
    }

    private fun isAppInGmsIgnoredPackages(caller: String, query: String) =
        caller in Constants.gmsPackages && appHasGms(query)

    companion object {
        fun from(
            config: JsonConfig,
            systemApps: Set<String>,
            presetPackages: (String) -> Set<String>,
            appHasGms: (String) -> Boolean,
            webViewProvider: () -> String?,
            defaultBrowser: (Int) -> String?,
            appPackageName: String = BuildConfig.APP_PACKAGE_NAME,
        ): HidePolicy {
            val callers = HashMap<String, CallerRules>(config.scope.size)
            for ((pkg, appConfig) in config.scope) {
                val templateApps = HashSet<String>()
                for (tplName in appConfig.applyTemplates) {
                    config.templates[tplName]?.let { templateApps.addAll(it.appList) }
                }
                val presetApps = HashSet<String>()
                for (presetName in appConfig.applyPresets) {
                    presetApps.addAll(presetPackages(presetName))
                }
                callers[pkg] = CallerRules(
                    useWhitelist = appConfig.useWhitelist,
                    excludeSystemApps = appConfig.excludeSystemApps,
                    extraAppList = appConfig.extraAppList.toSet(),
                    extraOppositeAppList = appConfig.extraOppositeAppList.toSet(),
                    templateApps = templateApps,
                    presetApps = presetApps,
                    hideInstallationSource = appConfig.hideInstallationSource,
                    hideSystemInstallationSource = appConfig.hideSystemInstallationSource,
                    excludeTargetInstallationSource = appConfig.excludeTargetInstallationSource,
                    invertActivityLaunchProtection = appConfig.invertActivityLaunchProtection,
                    excludeVoldIsolation = appConfig.excludeVoldIsolation,
                    applySettingsPresets = appConfig.applySettingsPresets.toSet(),
                    applySettingTemplates = appConfig.applySettingTemplates.toSet(),
                    restrictedZygotePermissions = appConfig.restrictedZygotePermissions.toList(),
                )
            }
            return HidePolicy(
                appPackageName = appPackageName,
                webViewProtection = config.webViewProtection,
                disableActivityLaunchProtection = config.disableActivityLaunchProtection,
                ignoredPackagesForPresets = config.ignoredPackagesForPresets.toSet(),
                systemApps = HashSet(systemApps),
                callers = callers,
                appHasGms = appHasGms,
                webViewProvider = webViewProvider,
                defaultBrowser = defaultBrowser,
            )
        }

        val empty by lazy { from(
            config = JsonConfig(),
            systemApps = emptySet(),
            presetPackages = { emptySet() },
            appHasGms = { false },
            webViewProvider = { null },
            defaultBrowser = { null },
        )
        }
    }
}
