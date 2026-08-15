package icu.nullptr.hidemyapplist.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HidePolicyTest {
    private val managerPkg = "org.frknkrc44.hma_oss"
    private val caller = "com.detector.app"
    private val hidden = "com.topjohnwu.magisk"
    private val normal = "com.example.mail"
    private val systemPkg = "com.android.systemui"

    private fun policy(
        appConfig: JsonConfig.AppConfig,
        systemApps: Set<String> = setOf(systemPkg),
        gms: Set<String> = emptySet(),
        webView: String? = "com.google.android.webview",
        browser: String? = "com.android.chrome",
        webViewProtection: Boolean = false,
        disableActivityLaunchProtection: Boolean = false,
        ignoredForPresets: Set<String> = emptySet(),
    ): HidePolicy {
        val config = JsonConfig(
            webViewProtection = webViewProtection,
            disableActivityLaunchProtection = disableActivityLaunchProtection,
            ignoredPackagesForPresets = ignoredForPresets.toMutableSet(),
            templates = mutableMapOf(
                "root_tpl" to JsonConfig.Template(isWhitelist = false, appList = setOf(hidden)),
            ),
        )
        config.scope[caller] = appConfig
        return HidePolicy.from(
            config = config,
            systemApps = systemApps,
            presetPackages = { name -> if (name == "root_apps") setOf(hidden) else emptySet() },
            appHasGms = { it in gms },
            webViewProvider = { webView },
            defaultBrowser = { browser },
            appPackageName = managerPkg,
        )
    }

    @Test
    fun rejectsNullAndSelfAndSystemPackages() {
        val p = policy(JsonConfig.AppConfig(extraAppList = mutableSetOf(hidden)))
        assertFalse(p.shouldHide(null, hidden, 0))
        assertFalse(p.shouldHide(caller, null, 0))
        assertFalse(p.shouldHide(managerPkg, hidden, 0))
        assertFalse(p.shouldHide("android", hidden, 0))
        assertFalse(p.shouldHide(caller, "android", 0))
        assertFalse(p.shouldHide(caller, caller, 0))
        assertFalse(p.shouldHide("com.unknown", hidden, 0))
    }

    @Test
    fun blacklistHidesExtraAndShowsOthers() {
        val p = policy(JsonConfig.AppConfig(useWhitelist = false, extraAppList = mutableSetOf(hidden)))
        assertTrue(p.shouldHide(caller, hidden, 0))
        assertFalse(p.shouldHide(caller, normal, 0))
    }

    @Test
    fun whitelistShowsExtraAndHidesOthers() {
        val p = policy(JsonConfig.AppConfig(useWhitelist = true, extraAppList = mutableSetOf(normal)))
        assertFalse(p.shouldHide(caller, normal, 0))
        assertTrue(p.shouldHide(caller, hidden, 0))
    }

    @Test
    fun extraOppositeInvertsMembership() {
        val black = policy(
            JsonConfig.AppConfig(useWhitelist = false, extraOppositeAppList = mutableSetOf(hidden)),
        )
        assertFalse(black.shouldHide(caller, hidden, 0))

        val white = policy(
            JsonConfig.AppConfig(useWhitelist = true, extraOppositeAppList = mutableSetOf(hidden)),
        )
        assertTrue(white.shouldHide(caller, hidden, 0))
    }

    @Test
    fun templateMembershipHonorsGmsException() {
        val p = policy(JsonConfig.AppConfig(applyTemplates = mutableSetOf("root_tpl")))
        assertTrue(p.shouldHide(caller, hidden, 0))

        val gmsCaller = "com.google.android.gms"
        val config = JsonConfig(
            templates = mutableMapOf(
                "root_tpl" to JsonConfig.Template(false, setOf(hidden)),
            ),
        )
        config.scope[gmsCaller] = JsonConfig.AppConfig(applyTemplates = mutableSetOf("root_tpl"))
        val gmsPolicy = HidePolicy.from(
            config,
            emptySet(),
            { emptySet() },
            { it == hidden },
            { null },
            { null },
            managerPkg,
        )
        assertFalse(gmsPolicy.shouldHide(gmsCaller, hidden, 0))
    }

    @Test
    fun presetHidesRegardlessOfWhitelistUnlessGms() {
        val p = policy(JsonConfig.AppConfig(useWhitelist = true, applyPresets = mutableSetOf("root_apps")))
        assertTrue(p.shouldHide(caller, hidden, 0))

        val vending = Constants.VENDING_PACKAGE_NAME
        val config = JsonConfig()
        config.scope[vending] = JsonConfig.AppConfig(applyPresets = mutableSetOf("root_apps"))
        val vendingPolicy = HidePolicy.from(
            config,
            emptySet(),
            { if (it == "root_apps") setOf(hidden) else emptySet() },
            { it == hidden },
            { null },
            { null },
            managerPkg,
        )
        assertFalse(vendingPolicy.shouldHide(vending, hidden, 0))
    }

    @Test
    fun whitelistExcludesSystemApps() {
        val p = policy(
            JsonConfig.AppConfig(useWhitelist = true, excludeSystemApps = true),
        )
        assertFalse(p.shouldHide(caller, systemPkg, 0))
        assertTrue(p.shouldHide(caller, normal, 0))
    }

    @Test
    fun webViewProtectionSkipsProviderAndBrowser() {
        val p = policy(
            JsonConfig.AppConfig(useWhitelist = true),
            webViewProtection = true,
            webView = "com.google.android.webview",
            browser = "com.android.chrome",
        )
        assertFalse(p.shouldHide(caller, "com.google.android.webview", 0))
        assertFalse(p.shouldHide(caller, "com.android.chrome", 0))
        assertTrue(p.shouldHide(caller, hidden, 0))
    }

    @Test
    fun activityLaunchFollowsGlobalAndInvertFlags() {
        val normal = policy(
            JsonConfig.AppConfig(useWhitelist = false, extraAppList = mutableSetOf(hidden)),
            disableActivityLaunchProtection = false,
        )
        assertTrue(normal.shouldHideActivityLaunch(caller, hidden, 0))

        val inverted = policy(
            JsonConfig.AppConfig(
                useWhitelist = false,
                extraAppList = mutableSetOf(hidden),
                invertActivityLaunchProtection = true,
            ),
            disableActivityLaunchProtection = false,
        )
        assertFalse(inverted.shouldHideActivityLaunch(caller, hidden, 0))
    }

    @Test
    fun installationSourceModes() {
        val p = policy(
            JsonConfig.AppConfig(
                hideInstallationSource = true,
                hideSystemInstallationSource = true,
                excludeTargetInstallationSource = true,
            ),
        )
        assertEquals(
            Constants.FAKE_INSTALLATION_SOURCE_USER,
            p.installationSourceMode(caller, normal),
        )
        assertEquals(
            Constants.FAKE_INSTALLATION_SOURCE_SYSTEM,
            p.installationSourceMode(caller, systemPkg),
        )
        assertEquals(
            Constants.FAKE_INSTALLATION_SOURCE_DISABLED,
            p.installationSourceMode(caller, caller),
        )
        assertEquals(
            Constants.FAKE_INSTALLATION_SOURCE_DISABLED,
            p.installationSourceMode(managerPkg, normal),
        )
    }

    @Test
    fun ignoredPackagesSkipPresetMatch() {
        val p = policy(
            JsonConfig.AppConfig(applyPresets = mutableSetOf("root_apps")),
            ignoredForPresets = setOf(hidden),
        )
        assertFalse(p.shouldHide(caller, hidden, 0))
    }
}
