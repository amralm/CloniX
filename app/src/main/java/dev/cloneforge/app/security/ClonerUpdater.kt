package dev.cloneforge.app.security

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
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
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Signed Manifest In-App Updater for E-Plus Cloner.
 * Verifies RSA-4096 CLONER_UPDATE_V1 signatures + SHA-256 checksums before prompting install.
 */
object ClonerUpdater {

    private const val MANIFEST_URL =
        "https://rewards-admin-panel-production.onrender.com/api/public/cloner/manifest"
    private val ioExecutor = Executors.newSingleThreadExecutor()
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
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            outApk
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.runOnUiThread { activity.startActivity(installIntent) }
    }

    fun checkForUpdate(activity: Activity) {
        ioExecutor.execute {
            try {
                val conn = (URL(MANIFEST_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8_000
                    readTimeout = 10_000
                    setRequestProperty("Accept", "application/json")
                }
                if (conn.responseCode !in 200..299) return@execute
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(text)
                if (!json.optBoolean("ok", false)) return@execute

                val version = json.optString("version", "")
                val remoteCode = json.optInt("versionCode", 0)
                val mandatory = json.optBoolean("mandatory", false)
                val downloadUrl = json.optString("downloadUrl", "")
                val sha256 = json.optString("sha256", "")
                val sizeBytes = json.optLong("sizeBytes", 0L)
                val sig = json.optString("signature", "")

                if (downloadUrl.isEmpty() || remoteCode <= currentVersionCode(activity)) return@execute
                val canonical = "CLONER_UPDATE_V1|$version|$remoteCode|$mandatory|$downloadUrl|$sha256|$sizeBytes"
                if (!LicenseManager.verifyExternalRsaSignature(canonical, sig)) return@execute

                val notes = buildString {
                    val arr = json.optJSONArray("changelog")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            append("• ").append(arr.optString(i)).append('\n')
                        }
                    }
                }.trim()

                activity.runOnUiThread {
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    val dlg = MaterialAlertDialogBuilder(activity)
                        .setTitle("تحديث E-Plus Cloner v$version")
                        .setMessage(notes.ifEmpty { "يتوفر إصدار جديد أكثر أماناً واستقراراً." })
                        .setCancelable(!mandatory)
                        .setPositiveButton("تحديث الآن") { _, _ ->
                            downloadAndInstall(activity, version, downloadUrl, sha256)
                        }
                    if (!mandatory) {
                        dlg.setNegativeButton("لاحقاً", null)
                    }
                    dlg.show()
                }
            } catch (_: Throwable) {
            }
        }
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
        Toast.makeText(activity, "جاري تنزيل التحديث v$version…", Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            try {
                val updatesDir = File(activity.cacheDir, "updates").apply { mkdirs() }
                val outApk = File(updatesDir, "eplus-cloner-$version.apk")
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 60_000
                }
                val digest = MessageDigest.getInstance("SHA-256")
                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(outApk).use { output ->
                        val buf = ByteArray(16_384)
                        var n: Int
                        while (input.read(buf).also { n = it } != -1) {
                            output.write(buf, 0, n)
                            digest.update(buf, 0, n)
                        }
                    }
                }
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (expectedSha256.isNotEmpty() && !actualSha.equals(expectedSha256, ignoreCase = true)) {
                    outApk.delete()
                    activity.runOnUiThread {
                        Toast.makeText(activity, "فشل التحقق من سلامة ملف التحديث", Toast.LENGTH_LONG).show()
                    }
                    return@execute
                }
                val silentOk = when {
                    RootHelper.isRootAvailable() -> RootHelper.installApk(outApk)
                    ShizukuInstaller.isShizukuPermissionGranted() -> ShizukuInstaller.installApk(outApk)
                    else -> false
                }
                if (silentOk) {
                    activity.runOnUiThread {
                        Toast.makeText(activity, "تم تثبيت التحديث v$version بنجاح", Toast.LENGTH_LONG).show()
                    }
                    return@execute
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
                    val autoGranted = when {
                        RootHelper.isRootAvailable() -> RootHelper.grantInstallUnknownAppsPermission(activity.packageName)
                        ShizukuInstaller.isShizukuPermissionGranted() -> ShizukuInstaller.grantInstallUnknownAppsPermission(activity.packageName)
                        else -> false
                    }
                    if (!autoGranted || !activity.packageManager.canRequestPackageInstalls()) {
                        pendingUpdateApk = outApk
                        activity.runOnUiThread {
                            Toast.makeText(activity, "فعّل السماح بتثبيت التطبيقات لـ E-Plus Cloner لإكمال التحديث تلقائياً", Toast.LENGTH_LONG).show()
                            val ok = runCatching {
                                activity.startActivity(
                                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                                )
                                true
                            }.getOrDefault(false)
                            if (!ok) {
                                runCatching { activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)) }
                            }
                        }
                        return@execute
                    }
                }
                launchSystemApkInstall(activity, outApk)
            } catch (_: Throwable) {
                activity.runOnUiThread {
                    Toast.makeText(activity, "تعذر تنزيل التحديث", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
