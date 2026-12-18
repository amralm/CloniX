package dev.cloneforge.patcher.installer

import android.util.Log
import java.io.File

/**
 * Root installation helper using Magisk/APatch/KernelSU su / pm CLI.
 * Stages APKs in /data/local/tmp with 0777 permissions so system_server can read them,
 * allowing silent background installation of single-APK or multi-APK clone bundles.
 */
object RootHelper {

    private const val TAG = "RootHelper"

    /**
     * Checks if root access (su with uid=0) is available and granted.
     */
    fun isRootAvailable(): Boolean {
        return runCatching {
            val suBins = listOf("su", "/system/bin/su", "/system/xbin/su", "/data/adb/ap/bin/su")
            for (bin in suBins) {
                try {
                    val process = Runtime.getRuntime().exec(arrayOf(bin, "-c", "id"))
                    val exitCode = process.waitFor()
                    val output = process.inputStream.bufferedReader().readText()
                    if (exitCode == 0 && output.contains("uid=0")) {
                        Log.i(TAG, "Root detected via $bin: $output")
                        return true
                    }
                } catch (_: Exception) {
                    // Try next binary
                }
            }
            false
        }.getOrDefault(false)
    }

    /**
     * Installs [baseApk] and optional [splitApks] silently via su.
     * Uses /data/local/tmp so system_server can parse the APKs without EACCES.
     */
    fun installApk(baseApk: File, splitApks: List<File> = emptyList()): Boolean {
        val tmpDir = "/data/local/tmp/clonix_inst_${System.currentTimeMillis()}"
        return runCatching {
            val suCmd = getSuCommand() ?: "su"

            // 1. Create temp directory in /data/local/tmp and make it accessible to system_server
            execSu(suCmd, "mkdir -p '$tmpDir' && chmod 777 '$tmpDir'")

            // 2. Copy base APK
            val targetBase = "$tmpDir/base.apk"
            execSu(suCmd, "cp '${baseApk.absolutePath}' '$targetBase' && chmod 777 '$targetBase'")

            // Copy splits if any
            val targetSplits = mutableListOf<String>()
            for ((idx, split) in splitApks.withIndex()) {
                val targetSplit = "$tmpDir/split_$idx.apk"
                execSu(suCmd, "cp '${split.absolutePath}' '$targetSplit' && chmod 777 '$targetSplit'")
                targetSplits.add(targetSplit)
            }

            val success = if (targetSplits.isEmpty()) {
                val cmd = "pm install -r -d -t '$targetBase'"
                Log.i(TAG, "Executing single-APK root install: $cmd")
                val (exitCode, output) = execSu(suCmd, cmd)
                Log.i(TAG, "pm install exitCode=$exitCode, output=$output")
                exitCode == 0 && (output.contains("Success") || !output.contains("Failure"))
            } else {
                Log.i(TAG, "Executing multi-APK root install session for ${targetSplits.size + 1} APKs")
                val (_, createOut) = execSu(suCmd, "pm install-create -r -d -t")
                val match = Regex("\\[(\\d+)\\]").find(createOut)
                if (match == null) {
                    Log.e(TAG, "Failed to parse session ID from: $createOut")
                    false
                } else {
                    val sessionId = match.groupValues[1]
                    val all = listOf(targetBase) + targetSplits
                    var writeOk = true
                    for ((idx, apkPath) in all.withIndex()) {
                        val splitName = if (idx == 0) "base" else "split_$idx"
                        val (wExit, _) = execSu(suCmd, "pm install-write $sessionId $splitName '$apkPath'")
                        if (wExit != 0) {
                            writeOk = false
                            break
                        }
                    }
                    if (writeOk) {
                        val (cExit, cOut) = execSu(suCmd, "pm install-commit $sessionId")
                        Log.i(TAG, "install-commit exitCode=$cExit, output=$cOut")
                        cExit == 0 && cOut.contains("Success")
                    } else {
                        execSu(suCmd, "pm install-abandon $sessionId")
                        false
                    }
                }
            }

            // Clean up staging directory
            execSu(suCmd, "rm -rf '$tmpDir'")
            success
        }.getOrElse { t ->
            Log.e(TAG, "Root install threw exception", t)
            runCatching { execSu("su", "rm -rf '$tmpDir'") }
            false
        }
    }

    /**
     * Uninstalls [packageName] silently via su.
     */
    fun uninstallPackage(packageName: String): Boolean {
        if (!isValidPkg(packageName)) return false
        return runCatching {
            val suCmd = getSuCommand() ?: "su"
            val (exitCode, output) = execSu(suCmd, "pm uninstall '$packageName'")
            Log.i(TAG, "Root uninstall $packageName: exitCode=$exitCode, output=$output")
            exitCode == 0 && output.contains("Success")
        }.getOrDefault(false)
    }

    private fun isValidPkg(pkg: String): Boolean =
        pkg.matches(Regex("^[a-zA-Z0-9._]+$"))

    fun readCloneIdentity(packageName: String): String? {
        if (!isValidPkg(packageName)) return null
        return runCatching {
            val suCmd = getSuCommand() ?: return null
            val (exitCode, output) = execSu(
                suCmd,
                "cat '/data_mirror/data_ce/null/0/$packageName/files/.cf_identity.json' 2>/dev/null || " +
                "cat '/data/user/0/$packageName/files/.cf_identity.json' 2>/dev/null || " +
                "cat '/data/data/$packageName/files/.cf_identity.json' 2>/dev/null"
            )
            if (exitCode == 0 && output.trim().startsWith("{")) output.trim() else null
        }.getOrNull()
    }

    /**
     * Reads the signed-in Microsoft / OneAuth email inside a Bing clone completely OFFLINE
     * (zero app launches, zero network requests, zero shared-IP telemetry).
     */
    fun readCloneSignedInEmail(packageName: String): String? {
        if (!isValidPkg(packageName)) return null
        return runCatching {
            val suCmd = getSuCommand() ?: return null
            val (exitCode, output) = execSu(
                suCmd,
                "cat '/data_mirror/data_ce/null/0/$packageName/shared_prefs/com.microsoft.oneauth.accounts.xml' 2>/dev/null || " +
                "cat '/data/user/0/$packageName/shared_prefs/com.microsoft.oneauth.accounts.xml' 2>/dev/null || " +
                "cat '/data/data/$packageName/shared_prefs/com.microsoft.oneauth.accounts.xml' 2>/dev/null"
            )
            if (exitCode != 0 || output.isBlank()) return null
            val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
            emailRegex.find(output)?.value?.trim()?.lowercase()
        }.getOrNull()
    }

    /**
     * Force-stops a clone and locks its Android 14-16 AppOps background execution & wake-locks
     * so Firebase / WorkManager / JobScheduler cannot leak packets while another clone is active.
     */
    fun quarantineCloneBackground(packageName: String, freezePackage: Boolean = false): Boolean {
        if (!isValidPkg(packageName)) return false
        return runCatching {
            val suCmd = getSuCommand() ?: return false
            val freezeCmd = if (freezePackage) "; pm disable-user --user 0 '$packageName' 2>/dev/null" else ""
            val cmd = "am force-stop '$packageName'; " +
                "cmd appops set '$packageName' RUN_IN_BACKGROUND ignore 2>/dev/null; " +
                "cmd appops set '$packageName' RUN_ANY_IN_BACKGROUND ignore 2>/dev/null; " +
                "cmd appops set '$packageName' WAKE_LOCK ignore 2>/dev/null; " +
                "am set-standby-bucket '$packageName' restricted 2>/dev/null" +
                freezeCmd
            val (exitCode, _) = execSu(suCmd, cmd)
            exitCode == 0
        }.getOrDefault(false)
    }

    /**
     * Restores foreground & background execution permissions for the single active clone slot.
     */
    fun allowCloneForeground(packageName: String): Boolean {
        if (!isValidPkg(packageName)) return false
        return runCatching {
            val suCmd = getSuCommand() ?: return false
            val cmd = "pm enable '$packageName' 2>/dev/null; " +
                "cmd appops set '$packageName' RUN_IN_BACKGROUND allow 2>/dev/null; " +
                "cmd appops set '$packageName' RUN_ANY_IN_BACKGROUND allow 2>/dev/null; " +
                "cmd appops set '$packageName' WAKE_LOCK allow 2>/dev/null; " +
                "am set-standby-bucket '$packageName' active 2>/dev/null"
            val (exitCode, _) = execSu(suCmd, cmd)
            exitCode == 0
        }.getOrDefault(false)
    }

    fun rotateCloneIdentity(packageName: String): Boolean {
        if (!isValidPkg(packageName)) return false
        return runCatching {
            val suCmd = getSuCommand() ?: return false
            val (exitCode, _) = execSu(
                suCmd,
                "am force-stop '$packageName'; pm clear '$packageName'; rm -f '/data/data/$packageName/files/.cf_identity.json'"
            )
            exitCode == 0
        }.getOrDefault(false)
    }

    fun isCloneFrozen(packageName: String): Boolean {
        if (!isValidPkg(packageName)) return false
        return runCatching {
            val suCmd = getSuCommand() ?: return false
            val (_, output) = execSu(suCmd, "pm list packages -d '$packageName'")
            output.lines().any { it.trim() == "package:$packageName" }
        }.getOrDefault(false)
    }

    fun setCloneFrozen(packageName: String, freeze: Boolean): Boolean {
        if (!isValidPkg(packageName)) return false
        return runCatching {
            val suCmd = getSuCommand() ?: return false
            val cmd = if (freeze) {
                "am force-stop '$packageName'; pm disable-user --user 0 '$packageName'"
            } else {
                "pm enable '$packageName'"
            }
            val (exitCode, _) = execSu(suCmd, cmd)
            exitCode == 0
        }.getOrDefault(false)
    }

    fun setCloneProxy(packageName: String, host: String, port: String): Boolean {
        if (!isValidPkg(packageName)) return false
        val cleanHost = host.trim().replace("\"", "").replace("'", "")
        val cleanPort = port.trim().replace("\"", "").replace("'", "")
        if (cleanPort.isNotEmpty() && !cleanPort.matches(Regex("^\\d{1,5}$"))) return false
        return runCatching {
            val suCmd = getSuCommand() ?: return false
            val path = "/data/data/$packageName/files/.cf_identity.json"
            val raw = readCloneIdentity(packageName) ?: return false
            val json = org.json.JSONObject(raw)
            json.put("proxy_host", cleanHost)
            json.put("proxy_port", cleanPort)
            val tmp = "/data/local/tmp/cf_id_${System.currentTimeMillis()}.json"
            val b64 = android.util.Base64.encodeToString(
                json.toString().toByteArray(Charsets.UTF_8),
                android.util.Base64.NO_WRAP
            )
            val (exitCode, _) = execSu(
                suCmd,
                "echo '$b64' | base64 -d > '$tmp' && " +
                "OWNER=\$(stat -c '%u:%g' '/data/data/$packageName') && " +
                "mv '$tmp' '$path' && chown \$OWNER '$path' && chmod 600 '$path' && " +
                "restorecon '$path' 2>/dev/null; am force-stop '$packageName'"
            )
            exitCode == 0
        }.getOrDefault(false)
    }

    fun backupCloneData(packageName: String): String? {
        if (!isValidPkg(packageName)) return null
        return runCatching {
            val suCmd = getSuCommand() ?: return null
            val dir = "/sdcard/Download/CloniX_Backups"
            val out = "$dir/$packageName.tar.gz"
            val (exitCode, _) = execSu(
                suCmd,
                "mkdir -p '$dir' && am force-stop '$packageName' && " +
                "tar -czf '$out' -C '/data/data' '$packageName'"
            )
            if (exitCode == 0) out else null
        }.getOrNull()
    }

    fun restoreCloneData(packageName: String): Boolean {
        if (!isValidPkg(packageName)) return false
        return runCatching {
            val suCmd = getSuCommand() ?: return false
            val src = "/sdcard/Download/CloniX_Backups/$packageName.tar.gz"
            val (exitCode, _) = execSu(
                suCmd,
                "[ -f '$src' ] && am force-stop '$packageName' && " +
                "OWNER=\$(stat -c '%u:%g' '/data/data/$packageName') && " +
                "tar -xzf '$src' -C '/data/data' && " +
                "chown -R \$OWNER '/data/data/$packageName' && " +
                "restorecon -R '/data/data/$packageName' 2>/dev/null"
            )
            exitCode == 0
        }.getOrDefault(false)
    }

    fun launchInternalComponent(packageName: String, className: String): Boolean {
        val safeRe = Regex("^[a-zA-Z0-9._$]+$")
        if (!safeRe.matches(packageName) || !safeRe.matches(className)) return false
        return runCatching {
            val suCmd = getSuCommand() ?: return false
            val (exitCode, _) = execSu(suCmd, "am start --activity-no-animation -n '$packageName/$className'")
            exitCode == 0
        }.getOrDefault(false)
    }

    /**
     * Silently grants REQUEST_INSTALL_PACKAGES and POST_NOTIFICATIONS to [packageName] via root appops/pm.
     */
    fun grantInstallUnknownAppsPermission(packageName: String): Boolean {
        if (!isValidPkg(packageName)) return false
        return runCatching {
            val suCmd = getSuCommand() ?: return false
            val cmd = "cmd appops set '$packageName' REQUEST_INSTALL_PACKAGES allow 2>/dev/null; " +
                "appops set '$packageName' REQUEST_INSTALL_PACKAGES allow 2>/dev/null; " +
                "pm grant '$packageName' android.permission.POST_NOTIFICATIONS 2>/dev/null"
            val (exitCode, _) = execSu(suCmd, cmd)
            exitCode == 0
        }.getOrDefault(false)
    }

    @Volatile
    private var cachedSuPrefix: Array<String>? = null

    private fun resolveSuPrefix(): Array<String>? {
        cachedSuPrefix?.let { return it }
        val suBins = listOf("su", "/system/bin/su", "/system/xbin/su", "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su")
        for (bin in suBins) {
            try {
                val pm = Runtime.getRuntime().exec(arrayOf(bin, "--mount-master", "-c", "id"))
                if (pm.waitFor() == 0) {
                    val arr = arrayOf(bin, "--mount-master", "-c")
                    cachedSuPrefix = arr
                    return arr
                }
            } catch (_: Exception) {}
            try {
                val p = Runtime.getRuntime().exec(arrayOf(bin, "-c", "id"))
                if (p.waitFor() == 0) {
                    val arr = arrayOf(bin, "-c")
                    cachedSuPrefix = arr
                    return arr
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun getSuCommand(): String? = resolveSuPrefix()?.firstOrNull()

    private fun execSu(suBin: String, shellCmd: String): Pair<Int, String> {
        val prefix = resolveSuPrefix() ?: arrayOf(suBin, "-c")
        val process = Runtime.getRuntime().exec(prefix + shellCmd)
        val output = process.inputStream.bufferedReader().readText() +
                process.errorStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        return Pair(exitCode, output)
    }
}
