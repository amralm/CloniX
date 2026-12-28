package dev.cloneforge.patcher.installer

import android.content.pm.PackageManager
import android.util.Log
import rikka.shizuku.Shizuku
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit

/**
 * Shizuku / ADB silent installer bridge (Spec §7.3 & Roadmap #2).
 *
 * Utilizes Shizuku's privileged shell (uid 2000 / adb) to execute package
 * installations silently without user confirmation prompts, device owner requirements,
 * or root access.
 *
 * Streams APK bytes directly via stdin into `pm install-write -S <bytes> <session> <name> -`
 * to eliminate disk staging overhead and avoid SELinux access violations.
 */
object ShizukuInstaller {

    private const val TAG = "ShizukuInstaller"
    private const val DEFAULT_TIMEOUT_SEC = 30L
    private const val INSTALL_TIMEOUT_SEC = 180L

    private val newProcessMethod: Method by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).apply { isAccessible = true }
    }

    /**
     * Executes a process with Shizuku's privileged shell environment (uid 2000).
     */
    fun newProcess(cmd: Array<String>, env: Array<String>? = null, dir: String? = null): Process {
        return newProcessMethod.invoke(null, cmd, env, dir) as Process
    }

    /**
     * Checks if the Shizuku server binder is alive and responding.
     */
    fun isShizukuAvailable(): Boolean {
        return runCatching {
            Shizuku.pingBinder()
        }.getOrDefault(false)
    }

    /**
     * Checks if Shizuku is alive and this application has been granted permission.
     */
    fun isShizukuPermissionGranted(): Boolean {
        return runCatching {
            if (!isShizukuAvailable()) return false
            if (Shizuku.isPreV11()) return false
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    /**
     * Requests Shizuku authorization from the user if Shizuku is running.
     */
    fun requestPermission(requestCode: Int = 1001) {
        runCatching {
            if (isShizukuAvailable() && !isShizukuPermissionGranted()) {
                Shizuku.requestPermission(requestCode)
            }
        }.onFailure { t ->
            Log.w(TAG, "Failed to request Shizuku permission", t)
        }
    }

    /**
     * Installs [baseApk] and optional [splitApks] silently via Shizuku's privileged shell.
     * Uses atomic session streaming via `pm install-create / install-write / install-commit`.
     */
    fun installApk(baseApk: File, splitApks: List<File> = emptyList()): Boolean {
        if (!isShizukuPermissionGranted()) {
            Log.e(TAG, "Cannot install via Shizuku: permission not granted or service offline")
            return false
        }

        return runCatching {
            // 1. Create install session
            Log.i(TAG, "Creating Shizuku install session (base + ${splitApks.size} splits)...")
            val (createExit, createOut) = execShizuku(
                arrayOf("pm", "install-create", "-r", "-d", "-t"),
                DEFAULT_TIMEOUT_SEC
            )

            if (createExit != 0) {
                Log.e(TAG, "pm install-create failed (exit=$createExit): $createOut")
                return false
            }

            val match = Regex("\\[(\\d+)\\]").find(createOut)
            if (match == null) {
                Log.e(TAG, "Failed to parse session ID from pm install-create: $createOut")
                return false
            }
            val sessionId = match.groupValues[1]
            Log.i(TAG, "Shizuku install session created: id=$sessionId")

            var writeSuccess = true

            // 2. Stream base APK via stdin
            writeSuccess = streamApkToSession(sessionId, "base", baseApk)

            // 3. Stream split APKs if any
            if (writeSuccess) {
                for ((idx, split) in splitApks.withIndex()) {
                    val splitName = "split_$idx"
                    if (!streamApkToSession(sessionId, splitName, split)) {
                        writeSuccess = false
                        break
                    }
                }
            }

            // 4. Commit or abandon session
            if (writeSuccess) {
                Log.i(TAG, "Committing Shizuku install session $sessionId...")
                val (commitExit, commitOut) = execShizuku(
                    arrayOf("pm", "install-commit", sessionId),
                    INSTALL_TIMEOUT_SEC
                )
                Log.i(TAG, "pm install-commit exitCode=$commitExit, output=$commitOut")
                val success = commitExit == 0 && commitOut.contains("Success")
                if (!success) {
                    abandonSession(sessionId)
                }
                success
            } else {
                abandonSession(sessionId)
                false
            }
        }.getOrElse { t ->
            Log.e(TAG, "Shizuku install threw exception", t)
            false
        }
    }

    /**
     * Uninstalls [packageName] silently via Shizuku.
     */
    fun uninstallPackage(packageName: String): Boolean {
        if (!packageName.matches(Regex("^[a-zA-Z0-9._]+$"))) return false
        if (!isShizukuPermissionGranted()) {
            Log.e(TAG, "Cannot uninstall via Shizuku: permission not granted or service offline")
            return false
        }
        return runCatching {
            val (exitCode, output) = execShizuku(
                arrayOf("pm", "uninstall", packageName),
                DEFAULT_TIMEOUT_SEC
            )
            Log.i(TAG, "Shizuku uninstall $packageName: exitCode=$exitCode, output=$output")
            exitCode == 0 && output.contains("Success")
        }.getOrDefault(false)
    }

    /**
     * Stops and restricts background execution of a clone via Shizuku privileged shell (uid 2000, non-root).
     */
    fun quarantineCloneBackground(packageName: String): Boolean {
        if (!isShizukuPermissionGranted() || !packageName.matches(Regex("^[a-zA-Z0-9._]+$"))) return false
        return runCatching {
            val cmd = "am force-stop '$packageName' && (" +
                "cmd appops set '$packageName' RUN_IN_BACKGROUND ignore 2>/dev/null || true; " +
                "cmd appops set '$packageName' RUN_ANY_IN_BACKGROUND ignore 2>/dev/null || true; " +
                "cmd appops set '$packageName' WAKE_LOCK ignore 2>/dev/null || true; " +
                "am set-standby-bucket '$packageName' restricted 2>/dev/null || true)"
            val (exitCode, _) = execShizuku(arrayOf("sh", "-c", cmd), DEFAULT_TIMEOUT_SEC)
            exitCode == 0
        }.getOrDefault(false)
    }

    /**
     * Restores active execution state for the selected clone via Shizuku (uid 2000, non-root).
     */
    fun allowCloneForeground(packageName: String): Boolean {
        if (!isShizukuPermissionGranted() || !packageName.matches(Regex("^[a-zA-Z0-9._]+$"))) return false
        return runCatching {
            val cmd = "(cmd appops set '$packageName' RUN_IN_BACKGROUND allow 2>/dev/null || true); " +
                "(cmd appops set '$packageName' RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true); " +
                "(cmd appops set '$packageName' WAKE_LOCK allow 2>/dev/null || true); " +
                "(am set-standby-bucket '$packageName' active 2>/dev/null || true)"
            val (exitCode, _) = execShizuku(arrayOf("sh", "-c", cmd), DEFAULT_TIMEOUT_SEC)
            exitCode == 0
        }.getOrDefault(false)
    }

    /**
     * Silently grants REQUEST_INSTALL_PACKAGES and POST_NOTIFICATIONS to [packageName] via Shizuku (uid 2000).
     */
    fun grantInstallUnknownAppsPermission(packageName: String): Boolean {
        if (!isShizukuPermissionGranted() || !packageName.matches(Regex("^[a-zA-Z0-9._]+$"))) return false
        return runCatching {
            val cmd = "(cmd appops set '$packageName' REQUEST_INSTALL_PACKAGES allow 2>/dev/null || " +
                "appops set '$packageName' REQUEST_INSTALL_PACKAGES allow 2>/dev/null) && " +
                "(pm grant '$packageName' android.permission.POST_NOTIFICATIONS 2>/dev/null || true)"
            val (exitCode, _) = execShizuku(arrayOf("sh", "-c", cmd), DEFAULT_TIMEOUT_SEC)
            exitCode == 0
        }.getOrDefault(false)
    }

    private fun streamApkToSession(sessionId: String, splitName: String, apkFile: File): Boolean {
        var writeProc: Process? = null
        return runCatching {
            val fileSize = apkFile.length()
            Log.i(TAG, "Streaming $splitName ($fileSize bytes) into session $sessionId...")
            writeProc = newProcess(
                arrayOf("pm", "install-write", "-S", fileSize.toString(), sessionId, splitName, "-"),
                null,
                null
            )
            val proc = writeProc!!
            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            val outReader = startDrainThread(proc.inputStream, outBuf)
            val errReader = startDrainThread(proc.errorStream, errBuf)

            // Pipe APK bytes into process stdin
            proc.outputStream.use { out ->
                apkFile.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
                out.flush()
            }

            val finished = proc.waitFor(INSTALL_TIMEOUT_SEC, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                outReader.join(500)
                errReader.join(500)
                Log.e(TAG, "Timed out writing $splitName into session $sessionId")
                return@runCatching false
            }
            outReader.join(2000)
            errReader.join(2000)
            val writeExit = proc.exitValue()
            val combined = (outBuf.toString() + "\n" + errBuf.toString()).trim()
            if (writeExit != 0 || combined.contains("Failure")) {
                Log.e(TAG, "Failed writing $splitName (exit=$writeExit): $combined")
                false
            } else {
                Log.i(TAG, "Successfully wrote $splitName into session $sessionId")
                true
            }
        }.getOrElse { t ->
            runCatching { writeProc?.destroyForcibly() }
            Log.e(TAG, "Exception streaming $splitName to session $sessionId", t)
            false
        }
    }

    private fun abandonSession(sessionId: String) {
        runCatching {
            execShizuku(arrayOf("pm", "install-abandon", sessionId), 10L)
        }
    }

    private fun execShizuku(cmd: Array<String>, timeoutSeconds: Long): Pair<Int, String> {
        var proc: Process? = null
        return try {
            proc = newProcess(cmd, null, null)
            val outBuf = StringBuilder()
            val errBuf = StringBuilder()
            val outReader = startDrainThread(proc.inputStream, outBuf)
            val errReader = startDrainThread(proc.errorStream, errBuf)
            val finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                outReader.join(500)
                errReader.join(500)
                return Pair(-1, (outBuf.toString() + "\n" + errBuf.toString()).trim())
            }
            outReader.join(2000)
            errReader.join(2000)
            val combined = buildString {
                append(outBuf)
                if (errBuf.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    append(errBuf)
                }
            }.trim()
            Pair(proc.exitValue(), combined)
        } catch (t: Throwable) {
            runCatching { proc?.destroyForcibly() }
            Pair(-1, t.message.orEmpty())
        }
    }

    private fun startDrainThread(stream: java.io.InputStream, dest: StringBuilder): Thread {
        return Thread {
            runCatching {
                stream.bufferedReader().use { reader ->
                    val buf = CharArray(4096)
                    while (true) {
                        val n = reader.read(buf)
                        if (n <= 0) break
                        dest.append(buf, 0, n)
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
    }
}
