package dev.cloneforge.app.security

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.util.Base64
import dev.cloneforge.app.CloneHistoryStore
import dev.cloneforge.patcher.installer.RootHelper
import org.json.JSONArray
import org.json.JSONObject

/**
 * High-speed (<15ms) bidirectional IPC ContentProvider bridging E-Plus Bot (Windows ADB)
 * and E-Plus Cloner (Android) as a Unified Single Source of Truth.
 *
 * Security Boundary: STRICTLY restricted to calling UIDs:
 *   - Process.myUid() (self)
 *   - 0 (root)
 *   - 2000 (Process.SHELL_UID / ADB USB bridge / Shizuku)
 * Any regular third-party app (UID >= 10000) is immediately rejected with SecurityException.
 */
class EPlusSyncProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun enforcePrivilegedCaller() {
        val callingUid = Binder.getCallingUid()
        if (callingUid != Process.myUid() && callingUid != 0 && callingUid != Process.SHELL_UID) {
            throw SecurityException("EPlusSyncProvider: unauthorized caller uid=$callingUid")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        enforcePrivilegedCaller()
        val ctx = context ?: throw IllegalStateException("Context unavailable")
        val history = CloneHistoryStore(ctx)
        val merged = LinkedHashMap<String, CloudAccountsStore.CloudAccountItem>()
        CloudAccountsStore.getOrderedAccounts(ctx).forEach { merged[it.email.lowercase()] = it }
        CloudAccountsStore.discoverInstalledClonesOffline(ctx, history, merged, allowCatalogAppend = false)

        val pm = ctx.packageManager
        val hasRoot = RootHelper.isRootAvailable()
        val clonesJson = JSONArray()
        for (entry in history.clones()) {
            val installed = runCatching { pm.getPackageInfo(entry.clonePackage, 0); true }.getOrDefault(false)
            val frozen = if (installed && hasRoot) RootHelper.isCloneFrozen(entry.clonePackage) else false
            clonesJson.put(
                JSONObject()
                    .put("originalPackage", entry.originalPackage)
                    .put("clonePackage", entry.clonePackage)
                    .put("cloneLabel", entry.cloneLabel)
                    .put("boundEmail", entry.boundEmail)
                    .put("batchNumber", entry.batchNumber)
                    .put("deviceModelSummary", entry.deviceModelSummary)
                    .put("isInstalled", installed)
                    .put("isQuarantined", entry.isQuarantined || frozen)
                    .put("isFrozen", frozen)
            )
        }

        val accountsJson = JSONArray()
        for (acct in CloudAccountsStore.getOrderedAccounts(ctx)) {
            accountsJson.put(
                JSONObject()
                    .put("email", acct.email)
                    .put("profile", acct.profile)
                    .put("batchNumber", acct.batchNumber)
                    .put("enabled", acct.enabled)
                    .put("suspended", acct.suspended)
            )
        }

        val summary = LicenseManager.getSessionSummary(ctx)
        val payload = JSONObject()
            .put("ok", true)
            .put("deviceId", LicenseManager.getDeviceId(ctx))
            .put("deviceName", LicenseManager.getDeviceName())
            .put("hasRoot", hasRoot)
            .put("licenseActive", LicenseManager.hasActiveInMemoryLease())
            .put("maskedKey", summary.maskedKey)
            .put("plan", summary.planDisplay)
            .put("accountsVersion", CloudAccountsStore.getAccountsVersion(ctx))
            .put("accounts", accountsJson)
            .put("clones", clonesJson)

        val cursor = MatrixCursor(arrayOf("payload_json"), 1)
        cursor.addRow(arrayOf(payload.toString()))
        return cursor
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        enforcePrivilegedCaller()
        val ctx = context ?: throw IllegalStateException("Context unavailable")
        val out = Bundle()
        val resJson = try {
            when (method) {
                "sync_from_bot" -> {
                    val decoded = decodeArgJson(arg)
                    val outcome = CloudAccountsStore.ingestFromBotAdb(ctx, decoded)
                    JSONObject()
                        .put("ok", outcome.ok)
                        .put("totalAccounts", outcome.totalAccounts)
                        .put("boundClonesCount", outcome.boundClonesCount)
                        .put("accountsVersion", outcome.accountsVersion)
                        .put("message", outcome.sourceSummary)
                }
                "bind_email" -> {
                    val obj = JSONObject(decodeArgJson(arg))
                    val clonePkg = obj.optString("clonePackage", "").trim()
                    val email = obj.optString("email", "").trim().lowercase()
                    val batch = obj.optInt("batchNumber", 0)
                    val history = CloneHistoryStore(ctx)
                    if (clonePkg.isEmpty() || history.findByClonePackage(clonePkg) == null) {
                        JSONObject().put("ok", false).put("error", "Clone not found: $clonePkg")
                    } else {
                        history.updateCloneMetadata(
                            clonePackage = clonePkg,
                            boundEmail = email,
                            batchNumber = batch
                        )
                        JSONObject().put("ok", true).put("clonePackage", clonePkg).put("boundEmail", email)
                    }
                }
                "activate_exclusive" -> {
                    val rawArg = (arg ?: "").trim()
                    val (clonePkg, freeze) = if (rawArg.startsWith("{")) {
                        val j = JSONObject(rawArg)
                        j.optString("clonePackage", "").trim() to j.optBoolean("freeze", true)
                    } else {
                        rawArg to (extras?.getBoolean("freeze", true) ?: true)
                    }
                    val q = CloneIsolationGuard.activateExclusive(ctx, clonePkg, freezeSiblingsOnRoot = freeze)
                    JSONObject()
                        .put("ok", true)
                        .put("privileged", q.privilegedEngineUsed)
                        .put("quarantinedCount", q.quarantinedCount)
                }
                "quarantine_all" -> {
                    val rawArg = (arg ?: "").trim()
                    val freeze = if (rawArg.startsWith("{")) {
                        JSONObject(rawArg).optBoolean("freeze", false)
                    } else {
                        extras?.getBoolean("freeze", false) ?: false
                    }
                    val q = CloneIsolationGuard.quarantineAll(ctx, freezeOnRoot = freeze)
                    JSONObject()
                        .put("ok", true)
                        .put("privileged", q.privilegedEngineUsed)
                        .put("quarantinedCount", q.quarantinedCount)
                }
                "set_clipboard" -> {
                    val obj = JSONObject(decodeArgJson(arg))
                    val text = obj.optString("text", "")
                    val ok = EPlusClipBridgeActivity.executeClipboardWrite(ctx, text = text, clearOnly = false)
                    JSONObject().put("ok", ok)
                }
                "clear_clipboard" -> {
                    val ok = EPlusClipBridgeActivity.executeClipboardWrite(ctx, text = "", clearOnly = true)
                    JSONObject().put("ok", ok)
                }
                else -> JSONObject().put("ok", false).put("error", "Unknown method: $method")
            }
        } catch (t: Throwable) {
            JSONObject().put("ok", false).put("error", t.message ?: "Provider error")
        }
        out.putString("result_json", resJson.toString())
        return out
    }

    private fun decodeArgJson(arg: String?): String {
        val raw = arg?.trim().orEmpty()
        if (raw.isEmpty()) return "{}"
        if (raw.startsWith("{")) return raw
        return String(Base64.decode(raw, Base64.DEFAULT), Charsets.UTF_8)
    }

    override fun getType(uri: Uri): String = "vnd.android.cursor.item/vnd.eplusbot.sync"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
