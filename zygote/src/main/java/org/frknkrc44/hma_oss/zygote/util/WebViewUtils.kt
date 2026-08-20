package org.frknkrc44.hma_oss.zygote.util

import android.os.Build
import android.os.ServiceManager
import android.provider.Settings
import android.webkit.IWebViewUpdateService
import icu.nullptr.hidemyapplist.common.Utils.binderLocalScope
import org.frknkrc44.hma_oss.zygote.util.ServiceUtils.contentResolver
import org.frknkrc44.hma_oss.zygote.util.ZygoteConstants.WEBVIEW_PROVIDER_KEY
import org.frknkrc44.hma_oss.zygote.util.ZygoteConstants.WEBVIEW_UPDATE_SERVICE
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

object WebViewUtils {
    private const val TTL_NS = 60_000_000_000L
    private val UNSET = Any()

    private val webViewService by lazy {
        ServiceManager.getService(WEBVIEW_UPDATE_SERVICE) as IWebViewUpdateService
    }
    private val cached = AtomicReference<Any>(UNSET)
    private val cachedAt = AtomicLong(0L)

    fun getWebviewProvider(): String? {
        val now = System.nanoTime()
        val hit = cached.get()
        if (hit !== UNSET && now - cachedAt.get() < TTL_NS) {
            @Suppress("UNCHECKED_CAST")
            return hit as String?
        }
        val value = fetchWebviewProvider()
        cached.set(value)
        cachedAt.set(now)
        return value
    }

    fun invalidate() {
        cached.set(UNSET)
    }

    private fun fetchWebviewProvider(): String? = binderLocalScope {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                webViewService.currentWebViewPackage?.packageName ?: throw NullPointerException()
            } else {
                webViewService.currentWebViewPackageName ?: throw NullPointerException()
            }
        } catch (_: Throwable) {
            Settings.Global.getString(contentResolver, WEBVIEW_PROVIDER_KEY)
        }
    }
}
