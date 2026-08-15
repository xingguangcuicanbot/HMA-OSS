package org.frknkrc44.hma_oss.zygote.util

import android.os.Build
import org.frknkrc44.hma_oss.zygote.service.HMAService.Companion.service
import org.frknkrc44.hma_oss.zygote.util.Logcat.logD
import org.frknkrc44.hma_oss.zygote.util.ZLUtils.callMethodWithTypes
import org.frknkrc44.hma_oss.zygote.util.ZLUtils.getObjectField
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

object BrowserUtils {
    const val TAG = "BrowserUtils"

    private const val TTL_NS = 60_000_000_000L
    private val NULL = Any()
    private val cache = ConcurrentHashMap<Int, Any>()
    private val cachedAt = AtomicLong(0L)

    fun getDefaultBrowser(userId: Int): String? {
        val now = System.nanoTime()
        if (now - cachedAt.get() >= TTL_NS) {
            cache.clear()
            cachedAt.set(now)
        }
        val hit = cache[userId]
        if (hit != null) {
            return if (hit === NULL) null else hit as String
        }
        return try {
            val value = getDefaultBrowserPMN(userId)
            cache[userId] = value ?: NULL
            value
        } catch (e: Throwable) {
            logD(TAG, e) { "Getting default browser failed" }
            cache[userId] = NULL
            null
        }
    }

    fun invalidate() {
        cache.clear()
    }

    private fun getDefaultBrowserPMN(userId: Int): String? {
        val pms = getObjectField(
            service?.pmn ?: return null,
            "mPm",
        ) ?: return null

        return when (Build.VERSION.SDK_INT) {
            Build.VERSION_CODES.Q -> callMethodWithTypes(
                pms,
                "getDefaultBrowserPackageName",
                arrayOf(Int::class.javaPrimitiveType!!),
                arrayOf(userId)
            ) as? String
            Build.VERSION_CODES.R -> {
                val permissionManager = getObjectField(
                    pms,
                    "mPermissionManager",
                ) ?: return null

                callMethodWithTypes(
                    permissionManager,
                    "getDefaultBrowser",
                    arrayOf(Int::class.javaPrimitiveType!!),
                    arrayOf(userId)
                ) as? String
            }
            else -> {
                val defaultAppProvider = getObjectField(
                    pms,
                    "mDefaultAppProvider",
                ) ?: return null

                callMethodWithTypes(
                    defaultAppProvider,
                    "getDefaultBrowser",
                    arrayOf(Int::class.javaPrimitiveType!!),
                    arrayOf(userId)
                ) as? String
            }
        }
    }
}
