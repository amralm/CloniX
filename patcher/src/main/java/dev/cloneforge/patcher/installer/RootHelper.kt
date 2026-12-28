package dev.cloneforge.patcher.installer

import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Root installation helper using Magisk/APatch/KernelSU su / pm CLI.
 * Stages APKs in /data/local/tmp with 0777 permissions so system_server can read them,
 * allowing silent background installation of single-APK or multi-APK clone bundles.
 */
object RootHelper {

    private const val TAG = "RootHelper"
    private const val ROOT_CHECK_TTL_MS = 15_000L
    private const val PROBE_TIMEOUT_SEC = 4L
    private const val DEFAULT_CMD_TIMEOUT_SEC = 30L
    private const val INSTALL_CMD_TIMEOUT_SEC = 180L

    private val SU_BINS = listOf(
        "su",
        "/system/bin/su",
        "/system/xbin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su"
    )

    private data class RootCacheEntry(val available: Boolean, val checkedAtMs: Long)
    private val rootAvailabilityCache = AtomicReference<RootCacheEntry?>(null)

    /**
     * Checks if root access (su with uid=0) is available and granted.
     * Uses a short TTL cache and bounded process timeouts to prevent UI freezes.
     */
    fun isRootAvailable(forceRefresh: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val cached = rootAvailabilityCache.get()
            if (cached != null && (now - cached.checkedAtMs) < ROOT_CHECK_TTL_MS) {
                return cached.available
            }
        }
        val detected = runCatching {
            for (bin in SU_BINS) {
                val (exitCode, output) = runProcessWithTimeout(
                    arrayOf(bin, "-c", "id"),
                    PROBE_TIMEOUT_SEC
                )
                if (exitCode == 0 && output.contains("uid=0")) {
                    Log.i(TAG, "Root detected via $bin: ${output.trim()}")
                    return@runCatching true
                }
            }
            false
        }.getOrDefault(false)

        if (!detected) {
            cachedSuPrefix = null
        }
        rootAvailabilityCache.set(RootCacheEntry(detected, System.currentTimeMillis()))
        return detected
    }

    private fun shellQuote(arg: String): String = "'" + arg.replace("'", "'\\''") + "'"

    /**
     * Installs [baseApk] and optional [splitApks] silently via su.
     * Uses /data/local/tmp so system_server can parse the APKs without EACCES.
     */
    fun installApk(baseApk: File, splitApks: List<File> = emptyList()): Boolean {
        val tmpDir = "/data/local/tmp/clonix_inst_${System.currentTimeMillis()}"
        val suCmd = getSuCommand() ?: "su"
        return try {
            // 1. Create temp directory in /data/local/tmp and make it readable/traversable by system_server (0755, never 0777)
            val (mkExit, mkOut) = execSu(suCmd, "mkdir -p '$tmpDir' && chmod 755 '$tmpDir'")
            if (mkExit != 0) {
                Log.e(TAG, "Failed to create staging dir $tmpDir (exit=$mkExit): $mkOut")
                return false
            }

            // 2. Copy base APK
            val targetBase = "$tmpDir/base.apk"
            val (cpBaseExit, cpBaseOut) = execSu(
                suCmd,
                "cp ${shellQuote(baseApk.absolutePath)} '$targetBase' && chmod 644 '$targetBase'",
                INSTALL_CMD_TIMEOUT_SEC
            )
            if (cpBaseExit != 0) {
                Log.e(TAG, "Failed to copy base APK (exit=$cpBaseExit): $cpBaseOut")
                return false
            }

            // Copy splits if any
            val targetSplits = mutableListOf<String>()
            for ((idx, split) in splitApks.withIndex()) {
                val targetSplit = "$tmpDir/split_$idx.apk"
                val (cpSplitExit, cpSplitOut) = execSu(
                    suCmd,
                    "cp ${shellQuote(split.absolutePath)} '$targetSplit' && chmod 644 '$targetSplit'",
                    INSTALL_CMD_TIMEOUT_SEC
                )
                if (cpSplitExit != 0) {
                    Log.e(TAG, "Failed to copy split $idx (exit=$cpSplitExit): $cpSplitOut")
                    return false
                }
                targetSplits.add(targetSplit)
            }

            if (targetSplits.isEmpty()) {
                val cmd = "pm install -r -d -t '$targetBase'"
                Log.i(TAG, "Executing single-APK root install: $cmd")
                val (exitCode, output) = execSu(suCmd, cmd, INSTALL_CMD_TIMEOUT_SEC)
                Log.i(TAG, "pm install exitCode=$exitCode, output=$output")
                exitCode == 0 && (output.contains("Success") || !output.contains("Failure"))
            } else {
                Log.i(TAG, "Executing multi-APK root install session for ${targetSplits.size + 1} APKs")
                val (createExit, createOut) = execSu(suCmd, "pm install-create -r -d -t")
                val match = if (createExit == 0) Regex("\\[(\\d+)\\]").find(createOut) else null
                if (match == null) {
                    Log.e(TAG, "Failed to parse session ID (exit=$createExit) from: $createOut")
                    false
                } else {
                    val sessionId = match.groupValues[1]
                    val all = listOf(targetBase) + targetSplits
                    var writeOk = true
                    for ((idx, apkPath) in all.withIndex()) {
                        val splitName = if (idx == 0) "base" else "split_$idx"
                        val (wExit, wOut) = execSu(
                            suCmd,
                            "pm install-write $sessionId $splitName '$apkPath'",
                            INSTALL_CMD_TIMEOUT_SEC
                        )
                        if (wExit != 0) {
                            Log.e(TAG, "pm install-write failed for $splitName (exit=$wExit): $wOut")
                            writeOk = false
                            break
                        }
                    }
                    if (writeOk) {
                        val (cExit, cOut) = execSu(
                            suCmd,
                            "pm install-commit $sessionId",
                            INSTALL_CMD_TIMEOUT_SEC
                        )
                        Log.i(TAG, "install-commit exitCode=$cExit, output=$cOut")
                        val ok = cExit == 0 && cOut.contains("Success")
                        if (!ok) {
                            execSu(suCmd, "pm install-abandon $sessionId")
                        }
                        ok
                    } else {
                        execSu(suCmd, "pm install-abandon $sessionId")
                        false
                    }
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Root install threw exception", t)
            false
        } finally {
            runCatching { execSu(suCmd, "rm -rf '$tmpDir'") }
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
            val freezeCmd = if (freezePackage) "; pm disable-user --user 0 '$packageName' 2>/dev/null || true" else ""
            val cmd = "am force-stop '$packageName' && (" +
                "cmd appops set '$packageName' RUN_IN_BACKGROUND ignore 2>/dev/null || true; " +
                "cmd appops set '$packageName' RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true; " +
                "cmd appops set '$packageName' WAKE_LOCK ignore 2>/dev/null || true; " +
                "am set-standby-bucket '$packageName' restricted 2>/dev/null || true" +
                freezeCmd + ")"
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
            val cmd = "(pm enable '$packageName' 2>/dev/null || true); " +
                "(cmd appops set '$packageName' RUN_IN_BACKGROUND allow 2>/dev/null || true); " +
                "(cmd appops set '$packageName' RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true); " +
                "(cmd appops set '$packageName' WAKE_LOCK allow 2>/dev/null || true); " +
                "(am set-standby-bucket '$packageName' active 2>/dev/null || true)"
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
                "am force-stop '$packageName'; pm clear '$packageName' && rm -f '/data/data/$packageName/files/.cf_identity.json'"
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
        if (cleanPort.isNotEmpty()) {
            val parsedPort = cleanPort.toIntOrNull()
            if (parsedPort == null || parsedPort !in 1..65535) return false
        }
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
                "(echo '$b64' | base64 -d > '$tmp' && " +
                "OWNER=\$(stat -c '%u:%g' '/data/data/$packageName') && " +
                "mv '$tmp' '$path' && chown \$OWNER '$path' && chmod 600 '$path' && " +
                "(restorecon '$path' 2>/dev/null || true) && am force-stop '$packageName') || " +
                "(rm -f '$tmp'; exit 1)"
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
                "tar -czf '$out' -C '/data/data' '$packageName'",
                INSTALL_CMD_TIMEOUT_SEC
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
                "(restorecon -R '/data/data/$packageName' 2>/dev/null || true)",
                INSTALL_CMD_TIMEOUT_SEC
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
            val cmd = "(cmd appops set '$packageName' REQUEST_INSTALL_PACKAGES allow 2>/dev/null || " +
                "appops set '$packageName' REQUEST_INSTALL_PACKAGES allow 2>/dev/null) && " +
                "(pm grant '$packageName' android.permission.POST_NOTIFICATIONS 2>/dev/null || true)"
            val (exitCode, _) = execSu(suCmd, cmd)
            exitCode == 0
        }.getOrDefault(false)
    }

    @Volatile
    private var cachedSuPrefix: Array<String>? = null

    private fun resolveSuPrefix(): Array<String>? {
        cachedSuPrefix?.let { return it }
        for (bin in SU_BINS) {
            val (mmExit, mmOut) = runProcessWithTimeout(
                arrayOf(bin, "--mount-master", "-c", "id"),
                PROBE_TIMEOUT_SEC
            )
            if (mmExit == 0 && mmOut.contains("uid=0")) {
                val arr = arrayOf(bin, "--mount-master", "-c")
                cachedSuPrefix = arr
                return arr
            }
            val (pExit, pOut) = runProcessWithTimeout(
                arrayOf(bin, "-c", "id"),
                PROBE_TIMEOUT_SEC
            )
            if (pExit == 0 && pOut.contains("uid=0")) {
                val arr = arrayOf(bin, "-c")
                cachedSuPrefix = arr
                return arr
            }
        }
        return null
    }

    private fun getSuCommand(): String? = resolveSuPrefix()?.firstOrNull()

    private fun execSu(
        suBin: String,
        shellCmd: String,
        timeoutSeconds: Long = DEFAULT_CMD_TIMEOUT_SEC
    ): Pair<Int, String> {
        val prefix = resolveSuPrefix() ?: arrayOf(suBin, "-c")
        return runProcessWithTimeout(prefix + shellCmd, timeoutSeconds)
    }

    /**
     * Executes a command with merged stdout+stderr (preventing Unix pipe deadlocks)
     * and enforces a hard wall-clock timeout so hung su/pm calls cannot block forever.
     */
    private fun runProcessWithTimeout(
        command: Array<String>,
        timeoutSeconds: Long
    ): Pair<Int, String> {
        var process: Process? = null
        return try {
            process = ProcessBuilder(*command)
                .redirectErrorStream(true)
                .start()
            val outputBuilder = StringBuilder()
            val readerThread = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { reader ->
                        val buf = CharArray(4096)
                        while (true) {
                            val n = reader.read(buf)
                            if (n <= 0) break
                            outputBuilder.append(buf, 0, n)
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                Log.w(TAG, "Command timed out after ${timeoutSeconds}s: ${command.firstOrNull()}")
                process.destroyForcibly()
                readerThread.join(500)
                return Pair(-1, outputBuilder.toString())
            }
            readerThread.join(2000)
            Pair(process.exitValue(), outputBuilder.toString())
        } catch (t: Throwable) {
            runCatching { process?.destroyForcibly() }
            Pair(-1, t.message.orEmpty())
        }
    }
}
