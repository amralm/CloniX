package dev.cloneforge.app.security

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.cloneforge.patcher.installer.RootHelper
import dev.cloneforge.patcher.installer.ShizukuInstaller
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Signed Manifest In-App Updater for E-Plus Cloner.
 * Verifies RSA-4096 CLONER_UPDATE_V1 signatures + SHA-256 checksums before prompting install.
 */
object ClonerUpdater {

    enum class UpdateCheckStatus {
        UPDATE_AVAILABLE,
        UP_TO_DATE,
        ERROR
    }

    data class CheckResult(
        val status: UpdateCheckStatus,
        val latestVersion: String = "",
        val message: String = ""
    )

    private const val MANIFEST_URL =
        "https://rewards-admin-panel-production.onrender.com/api/public/cloner/manifest"
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val isChecking = AtomicBoolean(false)
    private val isDownloading = AtomicBoolean(false)

    @Volatile
    private var pendingUpdateApk: File? = null

    fun resumePendingUpdateIfPermitted(activity: Activity) {
        val apk = pendingUpdateApk ?: return
        if (!apk.exists()) {
            pendingUpdateApk = null
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            return
        }
        pendingUpdateApk = null
        launchSystemApkInstall(activity, apk)
    }

    private fun launchSystemApkInstall(activity: Activity, outApk: File) {
        if (activity.isFinishing || activity.isDestroyed) return
        val uri = runCatching {
            FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                outApk
            )
        }.getOrNull() ?: return
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            runCatching { activity.startActivity(installIntent) }.onFailure {
                Toast.makeText(activity, "تعذر فتح مثبّت التحديثات على هذا الجهاز", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun checkForUpdate(
        activity: Activity,
        manual: Boolean = false,
        onResult: ((CheckResult) -> Unit)? = null
    ) {
        if (!isChecking.compareAndSet(false, true)) {
            if (manual) {
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        onResult?.invoke(
                            CheckResult(
                                status = UpdateCheckStatus.ERROR,
                                message = "جاري التحقق من التحديثات بالفعل…"
                            )
                        )
                    }
                }
            }
            return
        }
        val actRef = WeakReference(activity)
        val currentCode = currentVersionCode(activity)
        val currentVerName = currentVersionName(activity)

        fun dispatchResult(result: CheckResult) {
            val act = actRef.get() ?: return
            act.runOnUiThread {
                if (!act.isFinishing && !act.isDestroyed) {
                    onResult?.invoke(result)
                }
            }
        }

        ioExecutor.execute {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(MANIFEST_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8_000
                    readTimeout = 10_000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "EPlusCloner/$currentVerName")
                }
                if (conn.responseCode !in 200..299) {
                    dispatchResult(
                        CheckResult(
                            status = UpdateCheckStatus.ERROR,
                            message = "تعذر الاتصال بسيرفر التحديثات (HTTP ${conn.responseCode})"
                        )
                    )
                    return@execute
                }
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(text)
                if (!json.optBoolean("ok", false)) {
                    dispatchResult(
                        CheckResult(
                            status = UpdateCheckStatus.ERROR,
                            message = json.optString("error", "تعذر قراءة بيانات التحديث من السيرفر")
                        )
                    )
                    return@execute
                }

                val version = json.optString("version", "")
                val remoteCode = json.optInt("versionCode", 0)
                val mandatory = json.optBoolean("mandatory", false)
                val downloadUrl = json.optString("downloadUrl", "")
                val sha256 = json.optString("sha256", "").trim()
                val sizeBytes = json.optLong("sizeBytes", 0L)
                val sig = json.optString("signature", "")

                if (downloadUrl.isEmpty() || remoteCode <= currentCode) {
                    dispatchResult(
                        CheckResult(
                            status = UpdateCheckStatus.UP_TO_DATE,
                            latestVersion = version.ifBlank { currentVerName },
                            message = "أنت تستخدم أحدث إصدار حالياً (v$currentVerName)"
                        )
                    )
                    return@execute
                }

                if (sha256.isEmpty()) {
                    dispatchResult(
                        CheckResult(
                            status = UpdateCheckStatus.ERROR,
                            message = "تعذر التحقق من بصمة ملف التحديث"
                        )
                    )
                    return@execute
                }

                val canonical = "CLONER_UPDATE_V1|$version|$remoteCode|$mandatory|$downloadUrl|$sha256|$sizeBytes"
                if (!LicenseManager.verifyExternalRsaSignature(canonical, sig)) {
                    dispatchResult(
                        CheckResult(
                            status = UpdateCheckStatus.ERROR,
                            message = "فشل التحقق من التوقيع الرقمي للتحديث"
                        )
                    )
                    return@execute
                }

                val notes = buildString {
                    val arr = json.optJSONArray("changelog")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            append("• ").append(arr.optString(i)).append('\n')
                        }
                    }
                }.trim()

                val act = actRef.get() ?: return@execute
                act.runOnUiThread {
                    if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                    onResult?.invoke(
                        CheckResult(
                            status = UpdateCheckStatus.UPDATE_AVAILABLE,
                            latestVersion = version,
                            message = "يتوفر إصدار جديد v$version"
                        )
                    )
                    val dlg = MaterialAlertDialogBuilder(act)
                        .setTitle("تحديث E-Plus Cloner v$version")
                        .setMessage(notes.ifEmpty { "يتوفر إصدار جديد أكثر أماناً واستقراراً." })
                        .setCancelable(!mandatory)
                        .setPositiveButton("تحديث الآن") { _, _ ->
                            downloadAndInstall(act, version, downloadUrl, sha256)
                        }
                    if (!mandatory) {
                        dlg.setNegativeButton("لاحقاً", null)
                    }
                    dlg.show()
                }
            } catch (_: Throwable) {
                dispatchResult(
                    CheckResult(
                        status = UpdateCheckStatus.ERROR,
                        message = "تعذر الاتصال بسيرفر التحديثات — تأكد من الإنترنت"
                    )
                )
            } finally {
                runCatching { conn?.disconnect() }
                isChecking.set(false)
            }
        }
    }

    private fun currentVersionName(activity: Activity): String {
        return runCatching {
            activity.packageManager.getPackageInfo(activity.packageName, 0).versionName.orEmpty()
        }.getOrDefault("").ifBlank { "2.3.1" }
    }

    private fun currentVersionCode(activity: Activity): Long {
        return runCatching {
            val pi = activity.packageManager.getPackageInfo(activity.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode
            else @Suppress("DEPRECATION") pi.versionCode.toLong()
        }.getOrDefault(2L)
    }

    private fun downloadAndInstall(
        activity: Activity,
        version: String,
        urlStr: String,
        expectedSha256: String
    ) {
        if (expectedSha256.isBlank() || !urlStr.startsWith("https://", ignoreCase = true)) {
            Toast.makeText(activity, "فشل التحقق من رابط أو توقيع ملف التحديث", Toast.LENGTH_LONG).show()
            return
        }
        if (!isDownloading.compareAndSet(false, true)) {
            Toast.makeText(activity, "جاري تنزيل التحديث بالفعل…", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(activity, "جاري تنزيل التحديث v$version…", Toast.LENGTH_SHORT).show()
        val actRef = WeakReference(activity)
        val appCtx = activity.applicationContext
        val safeVersion = version.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val maxApkBytes = 150L * 1024L * 1024L

        ioExecutor.execute {
            var conn: HttpURLConnection? = null
            var tmpApk: File? = null
            try {
                val updatesDir = File(appCtx.cacheDir, "updates").apply { mkdirs() }
                val outApk = File(updatesDir, "eplus-cloner-$safeVersion.apk")
                tmpApk = File(updatesDir, "eplus-cloner-$safeVersion.tmp_${System.nanoTime()}")

                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "EPlusCloner/2.3.1")
                }
                if (conn.responseCode !in 200..299) {
                    throw IllegalStateException("HTTP ${conn.responseCode}")
                }
                if (!conn.url.protocol.equals("https", ignoreCase = true)) {
                    throw SecurityException("Non-HTTPS redirect blocked")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var totalBytes = 0L
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(tmpApk).use { output ->
                        val buf = ByteArray(16_384)
                        var n: Int
                        while (input.read(buf).also { n = it } != -1) {
                            totalBytes += n
                            if (totalBytes > maxApkBytes) {
                                throw IllegalStateException("APK exceeds 150 MB safety limit")
                            }
                            output.write(buf, 0, n)
                            digest.update(buf, 0, n)
                        }
                        output.flush()
                    }
                }
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
                    tmpApk.delete()
                    actRef.get()?.let { act ->
                        act.runOnUiThread {
                            if (!act.isFinishing && !act.isDestroyed) {
                                Toast.makeText(act, "فشل التحقق من سلامة ملف التحديث", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    return@execute
                }

                if (outApk.exists()) outApk.delete()
                if (!tmpApk.renameTo(outApk)) {
                    tmpApk.copyTo(outApk, overwrite = true)
                    tmpApk.delete()
                }
                tmpApk = null

                val silentOk = when {
                    RootHelper.isRootAvailable() -> RootHelper.installApk(outApk)
                    ShizukuInstaller.isShizukuPermissionGranted() -> ShizukuInstaller.installApk(outApk)
                    else -> false
                }
                if (silentOk) {
                    actRef.get()?.let { act ->
                        act.runOnUiThread {
                            if (!act.isFinishing && !act.isDestroyed) {
                                Toast.makeText(act, "تم تثبيت التحديث v$version بنجاح", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    return@execute
                }

                val act = actRef.get() ?: return@execute
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appCtx.packageManager.canRequestPackageInstalls()) {
                    val autoGranted = when {
                        RootHelper.isRootAvailable() -> RootHelper.grantInstallUnknownAppsPermission(appCtx.packageName)
                        ShizukuInstaller.isShizukuPermissionGranted() -> ShizukuInstaller.grantInstallUnknownAppsPermission(appCtx.packageName)
                        else -> false
                    }
                    if (!autoGranted || !appCtx.packageManager.canRequestPackageInstalls()) {
                        pendingUpdateApk = outApk
                        act.runOnUiThread {
                            if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                            Toast.makeText(act, "فعّل السماح بتثبيت التطبيقات لـ E-Plus Cloner لإكمال التحديث تلقائياً", Toast.LENGTH_LONG).show()
                            val ok = runCatching {
                                act.startActivity(
                                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${appCtx.packageName}"))
                                )
                                true
                            }.getOrDefault(false)
                            if (!ok) {
                                runCatching { act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)) }
                            }
                        }
                        return@execute
                    }
                }
                launchSystemApkInstall(act, outApk)
            } catch (_: Throwable) {
                actRef.get()?.let { act ->
                    act.runOnUiThread {
                        if (!act.isFinishing && !act.isDestroyed) {
                            Toast.makeText(act, "تعذر تنزيل التحديث", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } finally {
                runCatching { conn?.disconnect() }
                if (tmpApk != null && tmpApk.exists()) {
                    runCatching { tmpApk.delete() }
                }
                isDownloading.set(false)
            }
        }
    }
}
