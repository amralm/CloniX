package dev.cloneforge.app.security

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Base64
import androidx.core.content.ContextCompat
import dev.cloneforge.app.CloneBus
import dev.cloneforge.app.CloneHistoryStore
import dev.cloneforge.app.CloneService
import dev.cloneforge.patcher.installer.RootHelper
import dev.cloneforge.patcher.installer.ShizukuInstaller
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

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
        val hasShizuku = runCatching { ShizukuInstaller.isShizukuPermissionGranted() }.getOrDefault(false)
        val selfPi = runCatching { pm.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        val clonerVer = selfPi?.versionName.orEmpty().ifEmpty { "2.3.1" }
        val clonerCode = if (selfPi != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) selfPi.longVersionCode
            else @Suppress("DEPRECATION") selfPi.versionCode.toLong()
        } else 4L
        val bingOriginalInstalled = runCatching { pm.getPackageInfo("com.microsoft.bing", 0); true }.getOrDefault(false)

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

        val latestEv = CloneBus.latest.value
        val stagedDirs = JSONArray()
        CloneBus.pendingAdbStageDirs.forEach { stagedDirs.put(it) }
        val forgeStatus = JSONObject()
            .put("running", CloneBus.activeJobRunning)
            .put("cloneIndex", latestEv?.cloneIndex ?: 0)
            .put("totalClones", latestEv?.totalClones ?: 0)
            .put("percent", latestEv?.percent ?: 0)
            .put("message", latestEv?.message.orEmpty())
            .put("finished", latestEv?.finished ?: false)
            .put("success", latestEv?.success ?: false)
            .put("mutatedPackage", latestEv?.mutatedPackage.orEmpty())
            .put("pendingAdbStageDirs", stagedDirs)

        val summary = LicenseManager.getSessionSummary(ctx)
        val payload = JSONObject()
            .put("ok", true)
            .put("deviceId", LicenseManager.getDeviceId(ctx))
            .put("deviceName", LicenseManager.getDeviceName())
            .put("clonerVersion", clonerVer)
            .put("clonerVersionCode", clonerCode)
            .put("bingOriginalInstalled", bingOriginalInstalled)
            .put("hasRoot", hasRoot)
            .put("hasShizuku", hasShizuku)
            .put("licenseActive", LicenseManager.hasActiveInMemoryLease())
            .put("maskedKey", summary.maskedKey)
            .put("plan", summary.planDisplay)
            .put("accountsVersion", CloudAccountsStore.getAccountsVersion(ctx))
            .put("forgeStatus", forgeStatus)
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
                "activate_license" -> {
                    val obj = JSONObject(decodeArgJson(arg))
                    val key = obj.optString("licenseKey", "").trim()
                    val res = LicenseManager.activate(ctx, key, rememberKey = true)
                    JSONObject()
                        .put("ok", res.ok)
                        .put("plan", res.plan)
                        .put("customerName", res.customerName)
                        .put("error", res.errorMessage)
                }
                "start_auto_forge" -> {
                    if (CloneBus.activeJobRunning) {
                        JSONObject().put("ok", false).put("error", "يوجد استنساخ قيد التشغيل حالياً على الهاتف")
                    } else {
                        val obj = JSONObject(decodeArgJson(arg))
                        val targetPkg = obj.optString("targetPackage", "com.microsoft.bing").trim()
                        val labelPrefix = obj.optString("labelPrefix", "Bing").trim().ifEmpty { "Bing" }
                        val emailsArr = obj.optJSONArray("emails") ?: JSONArray()
                        val batchesArr = obj.optJSONArray("batches") ?: JSONArray()
                        val emailsList = ArrayList<String>()
                        val batchesList = ArrayList<Int>()
                        for (i in 0 until emailsArr.length()) {
                            val em = emailsArr.optString(i, "").trim().lowercase()
                            if (em.isNotEmpty()) {
                                emailsList.add(em)
                                batchesList.add(batchesArr.optInt(i, 0))
                            }
                        }
                        val count = obj.optInt("count", emailsList.size).coerceIn(1, 200)
                        val pm = ctx.packageManager
                        val pkgExists = runCatching { pm.getPackageInfo(targetPkg, 0); true }.getOrDefault(false)
                        if (!pkgExists) {
                            JSONObject().put("ok", false).put("code", "BING_MISSING").put("error", "تطبيق Bing الأصلي غير مثبت على الهاتف")
                        } else {
                            var activationError = ""
                            if (!LicenseManager.hasActiveInMemoryLease()) {
                                val storedKey = obj.optString("licenseKey", "").trim().ifEmpty { LicenseManager.getStoredLicenseKey(ctx) }
                                if (storedKey.isNotEmpty()) {
                                    val actRes = LicenseManager.activate(ctx, storedKey, rememberKey = true)
                                    if (!actRes.ok) {
                                        activationError = actRes.errorMessage
                                    }
                                }
                            }
                            if (!LicenseManager.hasActiveInMemoryLease()) {
                                JSONObject()
                                    .put("ok", false)
                                    .put("code", "LICENSE_REQUIRED")
                                    .put("error", activationError.ifBlank { "يرجى تفعيل تطبيق E-Plus Cloner أولاً" })
                            } else {
                                val hasRoot = RootHelper.isRootAvailable()
                                val hasShizuku = runCatching { ShizukuInstaller.isShizukuPermissionGranted() }.getOrDefault(false)
                                val adbStageOnly = !hasRoot && !hasShizuku
                                CloneBus.clear()
                                CloneBus.pendingAdbStageDirs.clear()
                                val intent = Intent(ctx, CloneService::class.java).apply {
                                    putExtra(CloneService.EXTRA_TARGET_PACKAGE, targetPkg)
                                    putExtra(CloneService.EXTRA_APP_LABEL, labelPrefix)
                                    putExtra(CloneService.EXTRA_CLONE_COUNT, count)
                                    putExtra(CloneService.EXTRA_ADD_NUMBER_NAME, true)
                                    putExtra(CloneService.EXTRA_ADD_NUMBER_ICON, true)
                                    putExtra(CloneService.EXTRA_HUE_ENABLED, true)
                                    putExtra(CloneService.EXTRA_ROOT_INSTALL, hasRoot)
                                    putExtra(CloneService.EXTRA_SHIZUKU_INSTALL, !hasRoot && hasShizuku)
                                    putExtra(CloneService.EXTRA_ADB_STAGE_ONLY, adbStageOnly)
                                    putExtra(CloneService.EXTRA_SILENT, true)
                                    if (emailsList.isNotEmpty()) {
                                        putStringArrayListExtra(CloneService.EXTRA_BOUND_EMAILS, emailsList)
                                        putIntegerArrayListExtra(CloneService.EXTRA_BOUND_BATCHES, batchesList)
                                    }
                                }
                                try {
                                    ContextCompat.startForegroundService(ctx, intent)
                                    JSONObject()
                                        .put("ok", true)
                                        .put("count", count)
                                        .put("installEngine", if (hasRoot) "root" else if (hasShizuku) "shizuku" else "adb_stage")
                                } catch (t: Throwable) {
                                    JSONObject()
                                        .put("ok", false)
                                        .put("code", "FGS_START_BLOCKED")
                                        .put("error", t.message ?: "تعذر بدء خدمة الاستنساخ في الخلفية")
                                }
                            }
                        }
                    }
                }
                "ack_adb_staged" -> {
                    val obj = JSONObject(decodeArgJson(arg))
                    val dirPath = obj.optString("dirPath", "").trim()
                    if (dirPath.isNotEmpty()) {
                        CloneBus.pendingAdbStageDirs.remove(dirPath)
                        runCatching {
                            val f = File(dirPath)
                            val canon = f.canonicalPath
                            val allowedRoots = listOfNotNull(
                                ctx.externalCacheDir?.let { File(it, "adb_stage").canonicalPath + File.separator },
                                File(ctx.cacheDir, "adb_stage").canonicalPath + File.separator
                            )
                            if (allowedRoots.any { canon.startsWith(it) }) f.deleteRecursively()
                        }
                    }
                    JSONObject().put("ok", true)
                }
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
                    if (clonePkg.isEmpty()) {
                        JSONObject().put("ok", false).put("error", "clonePackage is required")
                    } else {
                        val q = CloneIsolationGuard.activateExclusive(ctx, clonePkg, freezeSiblingsOnRoot = freeze)
                        JSONObject()
                            .put("ok", true)
                            .put("privileged", q.privilegedEngineUsed)
                            .put("quarantinedCount", q.quarantinedCount)
                    }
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
