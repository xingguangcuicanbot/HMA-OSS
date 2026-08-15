package org.frknkrc44.hma_oss.zygote.service

import icu.nullptr.hidemyapplist.common.PresetCache
import icu.nullptr.hidemyapplist.common.RiskyPackageUtils
import java.util.concurrent.ConcurrentHashMap

class HMAServiceCache private constructor() {
    companion object {
        val instance by lazy { HMAServiceCache() }

        private const val MAX_UIDS = 512
        private const val MAX_QUERIES_PER_UID = 2048
    }

    private class UidEntry {
        @Volatile
        var caller: String? = null
        val hidden: MutableSet<String> = ConcurrentHashMap.newKeySet()
        val visible: MutableSet<String> = ConcurrentHashMap.newKeySet()

        fun size() = hidden.size + visible.size

        fun clearQueries() {
            hidden.clear()
            visible.clear()
        }
    }

    private val uidHideCache = ConcurrentHashMap<Int, UidEntry>()
    private val uidPackages = ConcurrentHashMap<Int, Array<String>>()
    private val installerCache = ConcurrentHashMap<String, Int>()
    private val installedCache = ConcurrentHashMap<String, Boolean>()

    var presetCache = PresetCache()
        internal set

    fun addIntoPresetCache(preset: String, packageName: String): Boolean {
        var returnedValue = false

        returnedValue = returnedValue or (presetCache.cache[preset]?.add(packageName) ?: false)
        if (RiskyPackageUtils.instance.appHasGMSConnection(packageName, true)) {
            returnedValue = returnedValue or presetCache.riskyPackageCache.add(packageName)
        }

        return returnedValue
    }

    fun removeFromPresetCache(preset: String, packageName: String): Boolean {
        var returnedValue = false

        returnedValue = returnedValue or (presetCache.cache[preset]?.remove(packageName) ?: false)
        returnedValue = returnedValue or presetCache.riskyPackageCache.remove(packageName)

        return returnedValue
    }

    fun findCallerByUid(uid: Int) = uidHideCache[uid]?.caller

    fun shouldHideFromUid(uid: Int, query: String?): Boolean? {
        if (query == null) return null
        val entry = uidHideCache[uid] ?: return null
        if (query in entry.hidden) return true
        if (query in entry.visible) return false
        return null
    }

    fun putHideDecision(uid: Int, caller: String?, query: String, hide: Boolean) {
        if (uidHideCache.size >= MAX_UIDS && !uidHideCache.containsKey(uid)) {
            uidHideCache.clear()
        }
        val entry = uidHideCache.getOrPut(uid) { UidEntry() }
        if (entry.size() >= MAX_QUERIES_PER_UID) {
            entry.clearQueries()
        }
        if (hide) {
            entry.visible.remove(query)
            entry.hidden.add(query)
            if (caller != null) entry.caller = caller
        } else {
            entry.hidden.remove(query)
            entry.visible.add(query)
        }
    }

    @Deprecated("Use putHideDecision", ReplaceWith("putHideDecision(uid, caller, query, true)"))
    fun putShouldHideUidCache(uid: Int, caller: String, query: String) {
        putHideDecision(uid, caller, query, true)
    }

    fun getPackagesForUid(uid: Int): Array<String>? = uidPackages[uid]

    fun putPackagesForUid(uid: Int, packages: Array<String>) {
        uidPackages[uid] = packages
    }

    fun getInstallerDecision(uid: Int, query: String): Int? =
        installerCache[installerKey(uid, query)]

    fun putInstallerDecision(uid: Int, query: String, mode: Int) {
        installerCache[installerKey(uid, query)] = mode
    }

    fun getInstalled(packageName: String, userId: Int): Boolean? =
        installedCache[installedKey(packageName, userId)]

    fun putInstalled(packageName: String, userId: Int, installed: Boolean) {
        installedCache[installedKey(packageName, userId)] = installed
    }

    fun invalidatePackage(packageName: String) {
        uidHideCache.values.forEach { entry ->
            entry.hidden.remove(packageName)
            entry.visible.remove(packageName)
        }
        uidPackages.clear()
        installerCache.keys.removeIf { it.endsWith("\u0000$packageName") }
        installedCache.keys.removeIf { it.startsWith("$packageName\u0000") }
    }

    fun clearUidCache() {
        uidHideCache.clear()
        uidPackages.clear()
        installerCache.clear()
        installedCache.clear()
    }

    private fun installerKey(uid: Int, query: String) = "$uid\u0000$query"

    private fun installedKey(packageName: String, userId: Int) = "$packageName\u0000$userId"
}
