package dev.cloneforge.app.security

import android.content.Context
import android.content.pm.PackageManager
import dev.cloneforge.app.CloneHistoryStore
import dev.cloneforge.patcher.installer.RootHelper
import org.json.JSONArray
import org.json.JSONObject

/**
 * Unified Single Source of Truth (SSOT) for subscriber accounts & clone-to-email bindings
 * shared across:
 *   1. E-Plus Cloud Subscriber Portal (/api/cloner/accounts & /api/cloner/bindings)
 *   2. E-Plus Bot Desktop Dashboard via USB ADB ContentProvider (EPlusSyncProvider)
 *   3. Offline Zero-Leak OneAuth & Identity inspection on device (RootHelper, zero network packets)
 */
object CloudAccountsStore {

    private const val PREFS_NAME = "eplus_cloner_accounts_ssot_v1"
    private const val KEY_ACCOUNTS_JSON = "accounts_json"
    private const val KEY_ACCOUNTS_VERSION = "accounts_version"
    private const val KEY_LAST_SYNC_MS = "last_sync_ms"
    private val storeLock = Any()

    data class CloudAccountItem(
        val email: String,
        val profile: String = "default",
        val batchNumber: Int = 0,
        val enabled: Boolean = true,
        val suspended: Boolean = false
    )

    data class SyncOutcome(
        val ok: Boolean,
        val totalAccounts: Int,
        val boundClonesCount: Int,
        val accountsVersion: Int,
        val sourceSummary: String
    )

    fun getAccountsVersion(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_ACCOUNTS_VERSION, 0)

    fun getOrderedAccounts(context: Context): List<CloudAccountItem> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ACCOUNTS_JSON, "[]").orEmpty()
        val parsed = parseAccountsArray(raw)
        return parsed.sortedWith(
            compareBy<CloudAccountItem> { if (it.enabled && !it.suspended) 0 else 1 }
                .thenBy { if (it.batchNumber > 0) it.batchNumber else Int.MAX_VALUE }
                .thenBy { it.email }
        )
    }

    /**
     * Returns enabled, non-suspended cloud accounts that are not yet bound to any clone of [targetPackage].
     */
    fun getAvailableUnboundAccounts(
        context: Context,
        targetPackage: String,
        history: CloneHistoryStore = CloneHistoryStore(context)
    ): List<CloudAccountItem> {
        val boundEmails = history.clonesOf(targetPackage)
            .mapNotNull { it.boundEmail.trim().lowercase().takeIf { e -> e.isNotEmpty() } }
            .toHashSet()
        return getOrderedAccounts(context).filter { acct ->
            acct.enabled && !acct.suspended && !boundEmails.contains(acct.email.lowercase())
        }
    }

    /**
     * Synchronizes accounts from the E-Plus Cloud server + performs offline zero-network discovery
     * of any already-signed-in Bing clones & spoofed device models on the phone.
     */
    fun syncFromCloudAndDevice(context: Context): SyncOutcome {
        val history = CloneHistoryStore(context)
        var cloudFetched = false
        // 1. Pull live cloud accounts (network I/O outside lock)
        val cloudResp = LicenseManager.fetchCloudAccounts(context)

        var version: Int
        val totalMerged: Int
        val boundCount: Int
        synchronized(storeLock) {
            version = getAccountsVersion(context)
            val mergedByEmail = LinkedHashMap<String, CloudAccountItem>()
            for (existing in getOrderedAccounts(context)) {
                mergedByEmail[existing.email.lowercase()] = existing
            }
            if (cloudResp.ok) {
                cloudFetched = true
                version = cloudResp.accountsVersion
                mergedByEmail.clear()
                for (item in parseAccountsArray(cloudResp.accountsJson)) {
                    mergedByEmail[item.email.lowercase()] = item
                }
                applyRemoteBindings(history, cloudResp.bindingsJson)
            }

            // 2. Offline-only local scan of installed .cf* clones (ZERO app launches, ZERO network requests!)
            discoverInstalledClonesOffline(context, history, mergedByEmail, allowCatalogAppend = !cloudFetched)

            // 3. Persist merged SSOT catalog
            saveAccounts(context, mergedByEmail.values.toList(), version)
            totalMerged = mergedByEmail.size
            boundCount = history.clones().count { it.boundEmail.isNotBlank() }
        }

        // 4. Push updated bindings back to cloud if available (best-effort)
        runCatching {
            val bindingsArr = buildBindingsJsonArray(context, history)
            if (bindingsArr.length() > 0) {
                LicenseManager.pushCloudBindings(context, bindingsArr)
            }
        }

        val src = when {
            cloudFetched -> "تمت المزامنة مع السحابة ($totalMerged حساب)"
            totalMerged > 0 -> "متزامن مع البوت والجهاز ($totalMerged حساب)"
            else -> "لا توجد حسابات متزامنة بعد — زامن من البوت أو بوابة العملاء"
        }
        return SyncOutcome(
            ok = cloudFetched || totalMerged > 0,
            totalAccounts = totalMerged,
            boundClonesCount = boundCount,
            accountsVersion = version,
            sourceSummary = src
        )
    }

    /**
     * Called by EPlusSyncProvider when E-Plus Bot on Windows pushes the subscriber's cloud account
     * catalog and/or clone bindings over USB ADB.
     */
    fun ingestFromBotAdb(context: Context, payloadJson: String): SyncOutcome = synchronized(storeLock) {
        val obj = runCatching { JSONObject(payloadJson) }.getOrElse {
            return SyncOutcome(
                ok = false,
                totalAccounts = getOrderedAccounts(context).size,
                boundClonesCount = CloneHistoryStore(context).clones().count { c -> c.boundEmail.isNotBlank() },
                accountsVersion = getAccountsVersion(context),
                sourceSummary = "بيانات المزامنة غير صالحة"
            )
        }
        val history = CloneHistoryStore(context)
        val version = obj.optInt("accountsVersion", getAccountsVersion(context))

        val incomingArr = obj.optJSONArray("accounts")
        if (incomingArr != null) {
            val list = parseAccountsArray(incomingArr.toString())
            saveAccounts(context, list, version)
        }

        val incomingBindings = obj.optJSONArray("bindings")
        if (incomingBindings != null) {
            applyRemoteBindings(history, incomingBindings.toString())
        }

        val merged = LinkedHashMap<String, CloudAccountItem>()
        getOrderedAccounts(context).forEach { merged[it.email.lowercase()] = it }
        discoverInstalledClonesOffline(context, history, merged, allowCatalogAppend = incomingArr == null)
        if (incomingArr == null && merged.isNotEmpty()) {
            saveAccounts(context, merged.values.toList(), version)
        }

        val total = getOrderedAccounts(context).size
        val boundCount = history.clones().count { it.boundEmail.isNotBlank() }
        SyncOutcome(
            ok = true,
            totalAccounts = total,
            boundClonesCount = boundCount,
            accountsVersion = version,
            sourceSummary = "تمت المزامنة المباشرة مع البوت ($total حساب)"
        )
    }

    fun discoverInstalledClonesOffline(
        context: Context,
        history: CloneHistoryStore = CloneHistoryStore(context),
        catalogOut: MutableMap<String, CloudAccountItem>? = null,
        allowCatalogAppend: Boolean = false
    ) {
        val pm = context.packageManager
        val hasRoot = RootHelper.isRootAvailable()
        val cfRegex = Regex("^(.+)\\.cf(\\d{3,})$")

        // Ensure any installed .cf* package on the device is tracked in CloneHistoryStore
        runCatching {
            pm.getInstalledPackages(0).forEach { pi ->
                val pkg = pi.packageName ?: return@forEach
                val match = cfRegex.matchEntire(pkg) ?: return@forEach
                val origPkg = match.groupValues[1]
                if (history.findByClonePackage(pkg) == null) {
                    val label = runCatching {
                        pi.applicationInfo?.loadLabel(pm)?.toString()
                    }.getOrNull().orEmpty().ifBlank { pkg }
                    history.addClone(
                        originalPackage = origPkg,
                        clonePackage = pkg,
                        cloneLabel = label
                    )
                }
            }
        }

        if (!hasRoot) return

        for (entry in history.clones()) {
            val pkg = entry.clonePackage
            val isInstalled = runCatching { pm.getPackageInfo(pkg, 0); true }.getOrDefault(false)
            if (!isInstalled) continue

            var nextEmail: String? = null
            if (entry.boundEmail.isBlank()) {
                val detected = RootHelper.readCloneSignedInEmail(pkg)
                if (!detected.isNullOrBlank()) {
                    nextEmail = detected
                }
            }

            var nextDeviceSummary: String? = null
            if (entry.deviceModelSummary.isBlank()) {
                val idRaw = RootHelper.readCloneIdentity(pkg)
                if (!idRaw.isNullOrBlank()) {
                    runCatching {
                        val j = JSONObject(idRaw)
                        val mfg = j.optString("manufacturer", "").trim()
                        val mod = j.optString("model", "").trim()
                        val rel = j.optString("release", "").trim()
                        val title = if (mod.startsWith(mfg, ignoreCase = true) || mfg.isEmpty()) mod else "$mfg $mod"
                        if (title.isNotBlank()) {
                            nextDeviceSummary = if (rel.isNotBlank()) "$title · Android $rel" else title
                        }
                    }
                }
            }

            val frozen = RootHelper.isCloneFrozen(pkg)
            val resolvedEmail = (nextEmail ?: entry.boundEmail).trim().lowercase()
            val acctBatch = if (resolvedEmail.isNotEmpty()) {
                catalogOut?.get(resolvedEmail)?.batchNumber ?: entry.batchNumber
            } else entry.batchNumber

            if (nextEmail != null || nextDeviceSummary != null || frozen != entry.isQuarantined || acctBatch != entry.batchNumber) {
                history.updateCloneMetadata(
                    clonePackage = pkg,
                    boundEmail = nextEmail,
                    batchNumber = acctBatch,
                    deviceModelSummary = nextDeviceSummary,
                    isQuarantined = if (frozen) true else entry.isQuarantined
                )
            }

            if (allowCatalogAppend && resolvedEmail.isNotEmpty() && catalogOut != null && !catalogOut.containsKey(resolvedEmail)) {
                catalogOut[resolvedEmail] = CloudAccountItem(email = resolvedEmail)
            }
        }
    }

    fun buildBindingsJsonArray(context: Context, history: CloneHistoryStore): JSONArray {
        val devId = LicenseManager.getDeviceId(context)
        val arr = JSONArray()
        for (entry in history.clones()) {
            if (entry.boundEmail.isBlank()) continue
            arr.put(
                JSONObject()
                    .put("email", entry.boundEmail)
                    .put("clonePackage", entry.clonePackage)
                    .put("cloneLabel", entry.cloneLabel)
                    .put("batchNumber", entry.batchNumber)
                    .put("deviceId", devId)
                    .put("deviceModel", entry.deviceModelSummary)
            )
        }
        return arr
    }

    private fun applyRemoteBindings(history: CloneHistoryStore, bindingsJson: String) {
        runCatching {
            val arr = JSONArray(bindingsJson)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val email = obj.optString("email", "").trim().lowercase()
                val clonePkg = obj.optString("clonePackage", "").trim()
                val batch = obj.optInt("batchNumber", 0)
                if (clonePkg.isNotEmpty() && history.findByClonePackage(clonePkg) != null && email.contains("@")) {
                    history.updateCloneMetadata(
                        clonePackage = clonePkg,
                        boundEmail = email,
                        batchNumber = batch
                    )
                }
            }
        }
    }

    private fun saveAccounts(context: Context, list: List<CloudAccountItem>, version: Int) {
        val arr = JSONArray()
        val seen = HashSet<String>()
        for (item in list) {
            val norm = item.email.trim().lowercase()
            if (norm.isEmpty() || !norm.contains("@") || !seen.add(norm)) continue
            arr.put(
                JSONObject()
                    .put("email", norm)
                    .put("profile", item.profile.ifBlank { "default" })
                    .put("batchNumber", item.batchNumber.coerceAtLeast(0))
                    .put("enabled", item.enabled)
                    .put("suspended", item.suspended)
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ACCOUNTS_JSON, arr.toString())
            .putInt(KEY_ACCOUNTS_VERSION, version)
            .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
            .apply()
    }

    private fun parseAccountsArray(jsonStr: String): List<CloudAccountItem> {
        if (jsonStr.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(jsonStr)
            val out = ArrayList<CloudAccountItem>(arr.length())
            val seen = HashSet<String>()
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                when (item) {
                    is JSONObject -> {
                        val email = item.optString("email", "").trim().lowercase()
                        if (email.contains("@") && seen.add(email)) {
                            out += CloudAccountItem(
                                email = email,
                                profile = item.optString("profile", "default").ifBlank { "default" },
                                batchNumber = item.optInt("batchNumber", 0).coerceAtLeast(0),
                                enabled = item.optBoolean("enabled", true),
                                suspended = item.optBoolean("suspended", false)
                            )
                        }
                    }
                    is String -> {
                        val email = item.trim().lowercase()
                        if (email.contains("@") && seen.add(email)) {
                            out += CloudAccountItem(email = email)
                        }
                    }
                }
            }
            out
        }.getOrDefault(emptyList())
    }
}
