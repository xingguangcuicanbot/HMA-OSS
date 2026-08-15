package org.frknkrc44.hma_oss.zygote.service

import android.content.pm.IPackageManager
import android.content.pm.PackageManager
import android.os.Build
import icu.nullptr.hidemyapplist.common.Utils.getInstalledApplicationsCompat
import icu.nullptr.hidemyapplist.common.Utils.isSystemApp
import org.frknkrc44.hma_oss.zygote.hook.AccessibilityHook
import org.frknkrc44.hma_oss.zygote.hook.ActivityHook
import org.frknkrc44.hma_oss.zygote.hook.AppDataIsolationHook
import org.frknkrc44.hma_oss.zygote.hook.BroadcastHook
import org.frknkrc44.hma_oss.zygote.hook.ContentProviderHook
import org.frknkrc44.hma_oss.zygote.hook.IFrameworkHook
import org.frknkrc44.hma_oss.zygote.hook.ImmHook
import org.frknkrc44.hma_oss.zygote.hook.PmsHookTarget29
import org.frknkrc44.hma_oss.zygote.hook.PmsHookTarget30
import org.frknkrc44.hma_oss.zygote.hook.PmsHookTarget31
import org.frknkrc44.hma_oss.zygote.hook.PmsHookTarget33
import org.frknkrc44.hma_oss.zygote.hook.PmsHookTarget34
import org.frknkrc44.hma_oss.zygote.hook.PmsPackageEventsHook
import org.frknkrc44.hma_oss.zygote.hook.ZygoteHook
import org.frknkrc44.hma_oss.zygote.util.Logcat.logI

object HookInstaller {
    private const val TAG = "HookInstaller"

    fun install(pms: IPackageManager, systemApps: MutableSet<String>): Set<IFrameworkHook> {
        pms.getInstalledApplicationsCompat(PackageManager.MATCH_ALL.toLong(), 0)
            .mapNotNullTo(systemApps) { appInfo ->
                if (appInfo.isSystemApp()) appInfo.packageName else null
            }

        val hooks = mutableSetOf<IFrameworkHook>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            hooks.add(PmsHookTarget34())
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hooks.add(PmsHookTarget33())
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            hooks.add(PmsHookTarget31())
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            hooks.add(PmsHookTarget30())
        } else {
            hooks.add(PmsHookTarget29())
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            hooks.add(AppDataIsolationHook())
        }

        hooks.add(ActivityHook())
        hooks.add(BroadcastHook())
        hooks.add(PmsPackageEventsHook())
        hooks.add(AccessibilityHook())
        hooks.add(ContentProviderHook())
        hooks.add(ImmHook())
        hooks.add(ZygoteHook())

        hooks.forEach(IFrameworkHook::load)
        logI(TAG) { "Hooks installed" }
        return hooks
    }
}
