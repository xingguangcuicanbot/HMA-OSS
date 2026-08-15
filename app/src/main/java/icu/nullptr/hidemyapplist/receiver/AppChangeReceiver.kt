package icu.nullptr.hidemyapplist.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import icu.nullptr.hidemyapplist.service.ServiceClient
import icu.nullptr.hidemyapplist.util.PackageHelper

class AppChangeReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "AppChangeReceiver"
        private const val DEBOUNCE_MS = 400L

        private val actions = setOf(
            Intent.ACTION_PACKAGE_ADDED,
            Intent.ACTION_PACKAGE_REMOVED,
            Intent.ACTION_PACKAGE_REPLACED
        )

        fun register(context: Context) {
            val filter = IntentFilter().apply {
                actions.forEach(::addAction)
                addDataScheme("package")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(AppChangeReceiver(), filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(AppChangeReceiver(), filter)
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val refreshRunnable = Runnable { PackageHelper.invalidateCache() }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action in actions) {
            ServiceClient.log(Log.INFO, TAG, "Received intent: $intent")
            handler.removeCallbacks(refreshRunnable)
            handler.postDelayed(refreshRunnable, DEBOUNCE_MS)
        }
    }
}
