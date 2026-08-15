package org.frknkrc44.hma_oss.zygote.service

import icu.nullptr.hidemyapplist.common.FilterHolder
import org.frknkrc44.hma_oss.zygote.util.Logcat.logD
import org.frknkrc44.hma_oss.zygote.util.Logcat.logE
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lock-free filter counters. Persistence is coalesced onto a background thread.
 */
class FilterStats {
    companion object {
        private const val TAG = "FilterStats"
        private const val FLUSH_DELAY_MS = 30_000L
    }

    private class AtomicFilterCount {
        val packageManager = AtomicInteger()
        val activityLaunch = AtomicInteger()
        val installer = AtomicInteger()
        val settings = AtomicInteger()
        val others = AtomicInteger()

        fun toFilterCount() = FilterHolder.FilterCount(
            packageManagerCount = packageManager.get(),
            activityLaunchCount = activityLaunch.get(),
            installerCount = installer.get(),
            settingsCount = settings.get(),
            othersCount = others.get(),
        )
    }

    private val counts = ConcurrentHashMap<String, AtomicFilterCount>()
    private val total = AtomicInteger()
    private val flushScheduled = AtomicBoolean(false)
    private var persistFile: File? = null

    private val writer = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "HMA-FilterStats").apply { isDaemon = true }
    }

    fun attach(file: File) {
        persistFile = file
    }

    fun load(holder: FilterHolder) {
        counts.clear()
        var sum = 0
        for ((caller, count) in holder.filterCounts) {
            val atomic = AtomicFilterCount()
            atomic.packageManager.set(count.packageManagerCount)
            atomic.activityLaunch.set(count.activityLaunchCount)
            atomic.installer.set(count.installerCount)
            atomic.settings.set(count.settingsCount)
            atomic.others.set(count.othersCount)
            counts[caller] = atomic
            sum += count.totalCount
        }
        total.set(sum)
    }

    fun increment(caller: String, amount: Int, filterType: FilterHolder.FilterType) {
        if (amount < 1) return
        val bucket = counts.getOrPut(caller) { AtomicFilterCount() }
        when (filterType) {
            FilterHolder.FilterType.PACKAGE_MANAGER -> bucket.packageManager.addAndGet(amount)
            FilterHolder.FilterType.ACTIVITY_LAUNCH -> bucket.activityLaunch.addAndGet(amount)
            FilterHolder.FilterType.INSTALLER -> bucket.installer.addAndGet(amount)
            FilterHolder.FilterType.SETTINGS -> bucket.settings.addAndGet(amount)
            FilterHolder.FilterType.OTHERS -> bucket.others.addAndGet(amount)
        }
        total.addAndGet(amount)
        scheduleFlush()
    }

    val totalCount: Int get() = total.get()

    fun snapshot(): FilterHolder {
        val holder = FilterHolder()
        counts.forEach { (caller, bucket) ->
            holder.filterCounts[caller] = bucket.toFilterCount()
        }
        return holder
    }

    fun snapshotJson(): String = snapshot().toString()

    fun retain(validCallers: Set<String>) {
        counts.keys.removeIf { it !in validCallers }
        total.set(snapshot().totalCount)
        scheduleFlush()
    }

    fun clear() {
        counts.clear()
        total.set(0)
        flushNow()
    }

    fun flushNow() {
        flushScheduled.set(false)
        val file = persistFile ?: return
        runCatching {
            file.writeText(snapshotJson())
            logD(TAG) { "Filter count synced" }
        }.onFailure {
            logE(TAG, it) { "Failed to persist filter counts" }
        }
    }

    private fun scheduleFlush() {
        if (!flushScheduled.compareAndSet(false, true)) return
        writer.schedule({
            if (flushScheduled.getAndSet(false)) {
                flushNow()
            }
        }, FLUSH_DELAY_MS, TimeUnit.MILLISECONDS)
    }
}
