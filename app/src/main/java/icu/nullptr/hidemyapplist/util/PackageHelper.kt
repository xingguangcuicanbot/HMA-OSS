package icu.nullptr.hidemyapplist.util

import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Binder
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import android.util.LruCache
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.drawable.toDrawable
import icu.nullptr.hidemyapplist.MyApp.Companion.hmaApp
import icu.nullptr.hidemyapplist.common.Constants
import icu.nullptr.hidemyapplist.service.ConfigManager
import icu.nullptr.hidemyapplist.service.PrefManager
import icu.nullptr.hidemyapplist.service.ServiceClient
import icu.nullptr.hidemyapplist.ui.util.ThemeUtils.asDrawable
import icu.nullptr.hidemyapplist.ui.util.asComponentName
import icu.nullptr.hidemyapplist.ui.util.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.frknkrc44.hma_oss.BuildConfig
import org.frknkrc44.hma_oss.R
import java.text.Collator
import java.util.Locale

object PackageHelper {
    const val TAG = "PackageHelper"

    class PackageCache(
        val info: PackageInfo,
        val label: String,
        val userId: Int,
        val isSystem: Boolean,
    )

    object Comparators {
        val byLabel = Comparator<String> { o1, o2 ->
            try {
                val n1 = loadAppLabel(o1).lowercase(Locale.getDefault())
                val n2 = loadAppLabel(o2).lowercase(Locale.getDefault())
                Collator.getInstance(Locale.getDefault()).compare(n1, n2)
            } catch (_: Throwable) {
                byPackageName.compare(o1, o2)
            }
        }
        val byPackageName = Comparator<String> { o1, o2 ->
            val n1 = o1.lowercase(Locale.getDefault())
            val n2 = o2.lowercase(Locale.getDefault())
            Collator.getInstance(Locale.getDefault()).compare(n1, n2)
        }
        val byInstallTime = Comparator<String> { o1, o2 ->
            try {
                val n1 = loadPackageInfo(o1).firstInstallTime
                val n2 = loadPackageInfo(o2).firstInstallTime
                n2.compareTo(n1)
            } catch (_: Throwable) {
                byPackageName.compare(o1, o2)
            }
        }
        val byUpdateTime = Comparator<String> { o1, o2 ->
            try {
                val n1 = loadPackageInfo(o1).lastUpdateTime
                val n2 = loadPackageInfo(o2).lastUpdateTime
                n2.compareTo(n1)
            } catch (_: Throwable) {
                byPackageName.compare(o1, o2)
            }
        }
    }

    private val packageCache = MutableSharedFlow<Map<String, PackageCache>>(replay = 1)
    val appList = MutableSharedFlow<List<String>>(replay = 1)

    val isRefreshing = MutableSharedFlow<Boolean>(replay = 1)

    @Volatile
    private var cacheSnapshot: Map<String, PackageCache> = emptyMap()

    private val iconCache = LruCache<String, Drawable>(64)

    val refreshing get() = isRefreshing.replayCache.isEmpty() || isRefreshing.get()

    init {
        packageCache.tryEmit(emptyMap())
        appList.tryEmit(emptyList())
        isRefreshing.tryEmit(false)
    }

    fun ensureLoaded() {
        if (cacheSnapshot.isEmpty() && !refreshing) {
            invalidateCache()
        }
    }

    fun invalidateCache(
        onFinished: ((Throwable?) -> Unit)? = null
    ) {
        hmaApp.globalScope.launch {
            isRefreshing.emit(true)
            val cache = withContext(Dispatchers.IO) {
                val pm = hmaApp.packageManager
                val um = hmaApp.getSystemService(Context.USER_SERVICE) as UserManager
                val profiles = um.userProfiles

                mutableMapOf<String, PackageCache>().also { cacheMap ->
                    for (userProfile: UserHandle in profiles) {
                        val packages = if (ConfigManager.packageQueryWorkaround) {
                            loadPackagesViaService(pm, userProfile.hashCode())
                        } else {
                            getInstalledPackagesAsUser(pm, userProfile.hashCode())
                        }
                        for (packageInfo in packages) {
                            if (packageInfo.packageName in Constants.packagesShouldNotHide) continue
                            packageInfo.applicationInfo?.let { appInfo ->
                                val label = pm.getApplicationLabel(appInfo).toString()
                                if (!cacheMap.containsKey(packageInfo.packageName)) {
                                    cacheMap[packageInfo.packageName] = PackageCache(
                                        info = packageInfo,
                                        label = label,
                                        userId = userProfile.hashCode(),
                                        isSystem = appInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            cacheSnapshot = cache
            iconCache.evictAll()
            packageCache.emit(cache)
            appList.emit(cache.keys.toList())
            isRefreshing.emit(false)
        }.apply {
            if (onFinished != null) {
                invokeOnCompletion(onFinished)
            }
        }
    }

    private fun loadPackagesViaService(pm: PackageManager, userId: Int): List<PackageInfo> {
        val names = ServiceClient.getPackageNames(userId) ?: return emptyList()
        return names.mapNotNull { name ->
            ServiceClient.getPackageInfo(name, userId)
        }
    }

    suspend fun sortList(firstComparator: Comparator<String>) {
        var comparator = when (PrefManager.appFilter_sortMethod) {
            PrefManager.SortMethod.BY_LABEL -> Comparators.byLabel
            PrefManager.SortMethod.BY_PACKAGE_NAME -> Comparators.byPackageName
            PrefManager.SortMethod.BY_INSTALL_TIME -> Comparators.byInstallTime
            PrefManager.SortMethod.BY_UPDATE_TIME -> Comparators.byUpdateTime
        }
        if (PrefManager.appFilter_reverseOrder) comparator = comparator.reversed()
        val list = appList.first().sortedWith(firstComparator.then(comparator))
        appList.emit(list)
    }

    fun exists(packageName: String) = cacheSnapshot.contains(packageName)

    fun loadPackageInfo(packageName: String): PackageInfo =
        cacheSnapshot[packageName]?.info ?: throw NoSuchElementException(packageName)

    fun loadAppLabel(packageName: String): String =
        cacheSnapshot[packageName]?.label ?: packageName

    fun loadAppIcon(packageName: String): Drawable {
        iconCache.get(packageName)?.let { return it }
        val appInfo = cacheSnapshot[packageName]?.info?.applicationInfo
        val icon = if (appInfo != null) {
            loadAppIconFromAppInfo(appInfo)
        } else {
            android.R.drawable.sym_def_app_icon.asDrawable(hmaApp)
        }
        iconCache.put(packageName, icon)
        return icon
    }

    fun loadUserId(packageName: String): Int =
        cacheSnapshot[packageName]?.userId ?: 0

    fun isSystem(packageName: String): Boolean =
        cacheSnapshot[packageName]?.isSystem == true

    fun loadAppIconFromAppInfo(appInfo: ApplicationInfo): Drawable {
        return if (appInfo.packageName == BuildConfig.APPLICATION_ID) {
            val activityName = findEnabledAppComponent(hmaApp)
            if (activityName == null) {
                R.mipmap.ic_launcher.asDrawable(hmaApp)
            } else {
                hmaApp.packageManager.getActivityIcon(activityName)
            }
        } else {
            try {
                hmaApp.appIconLoader.loadIcon(appInfo).toDrawable(hmaApp.resources)
            } catch (e: Throwable) {
                ServiceClient.log(Log.ERROR, TAG, e.stackTraceToString())

                try {
                    appInfo.loadIcon(hmaApp.packageManager)
                } catch (x: Throwable) {
                    ServiceClient.log(Log.ERROR, TAG, x.stackTraceToString())

                    return ResourcesCompat.getDrawable(
                        hmaApp.resources,
                        android.R.drawable.sym_def_app_icon,
                        hmaApp.theme,
                    )!!
                }
            }
        }
    }

    fun findEnabledAppComponent(context: Context): ComponentName? {
        with (context.packageManager) {
            val pkgInfo =  getPackageInfo(BuildConfig.APPLICATION_ID, PackageManager.GET_ACTIVITIES)!!

            return pkgInfo.activities?.firstOrNull { it.targetActivity != null }?.asComponentName()
        }
    }

    fun getInstalledPackagesAsUser(pm: PackageManager, userId: Int): List<PackageInfo> {
        return if (userId == currentUserID) {
            pm.getInstalledPackages(0)
        } else {
            loadPackagesViaService(pm, userId)
        }
    }

    val currentUserID by lazy { Binder.getCallingUid() / 100000 }
}
