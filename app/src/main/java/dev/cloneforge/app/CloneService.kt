package dev.cloneforge.app

import android.app.Notification
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dev.cloneforge.patcher.pipeline.CloneForgePipeline
import dev.cloneforge.patcher.pipeline.CloneResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground service (dataSync) that drives [CloneForgePipeline] for every
 * clone index the user requested and reports progress through [CloneBus].
 * Supports batch cloning across multiple apps sequentially.
 */
class CloneService : LifecycleService() {

    private val notificationManager by lazy { NotificationManagerCompat.from(this) }
    private val jobMutex = Mutex()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        CloneForgeApp.ensureChannels(this)
        goForeground()

        val targets: ArrayList<String> = intent?.getStringArrayListExtra(EXTRA_TARGET_PACKAGES)
            ?: intent?.getStringExtra(EXTRA_TARGET_PACKAGE)?.let { arrayListOf(it) }
            ?: arrayListOf()

        if (targets.isEmpty()) {
            stopForegroundCompat()
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        val labelPrefix = intent?.getStringExtra(EXTRA_APP_LABEL)?.takeIf { it.isNotBlank() }
        val cloneCount = intent?.getIntExtra(EXTRA_CLONE_COUNT, 1)?.coerceAtLeast(1) ?: 1
        val addNumberName = intent?.getBooleanExtra(EXTRA_ADD_NUMBER_NAME, true) ?: true
        val addNumberIcon = intent?.getBooleanExtra(EXTRA_ADD_NUMBER_ICON, true) ?: true
        val hueEnabled = intent?.getBooleanExtra(EXTRA_HUE_ENABLED, true) ?: true
        val rootInstall = intent?.getBooleanExtra(EXTRA_ROOT_INSTALL, false) ?: false
        val shizukuInstall = intent?.getBooleanExtra(EXTRA_SHIZUKU_INSTALL, false) ?: false
        val silent = intent?.getBooleanExtra(EXTRA_SILENT, false) ?: false
        val adbStageOnly = intent?.getBooleanExtra(EXTRA_ADB_STAGE_ONLY, false) ?: false
        val boundEmails: List<String> = intent?.getStringArrayListExtra(EXTRA_BOUND_EMAILS) ?: emptyList()
        val boundBatches: List<Int> = intent?.getIntegerArrayListExtra(EXTRA_BOUND_BATCHES) ?: emptyList()

        lifecycleScope.launch(Dispatchers.IO) {
            runClones(
                startId = startId,
                targetPackages = targets,
                labelPrefix = labelPrefix,
                cloneCount = cloneCount,
                addNumberName = addNumberName,
                addNumberIcon = addNumberIcon,
                hueEnabled = hueEnabled,
                rootInstall = rootInstall,
                shizukuInstall = shizukuInstall,
                silent = silent,
                adbStageOnly = adbStageOnly,
                boundEmails = boundEmails,
                boundBatches = boundBatches
            )
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Foreground service dataSync timeout reached (startId=$startId, fgsType=$fgsType)")
        stopForegroundCompat()
        stopSelf(startId)
    }

    private suspend fun runClones(
        startId: Int,
        targetPackages: List<String>,
        labelPrefix: String?,
        cloneCount: Int,
        addNumberName: Boolean,
        addNumberIcon: Boolean,
        hueEnabled: Boolean,
        rootInstall: Boolean,
        shizukuInstall: Boolean,
        silent: Boolean,
        adbStageOnly: Boolean = false,
        boundEmails: List<String> = emptyList(),
        boundBatches: List<Int> = emptyList(),
        serverProfileJson: String? = null
    ) {
        val history = CloneHistoryStore(this)
        val totalApps = targetPackages.size
        CloneBus.beginJob()
        try {
            jobMutex.withLock {
                for ((pkgIdx, targetPackage) in targetPackages.withIndex()) {
                    val effectivePrefix = if (totalApps == 1 && !labelPrefix.isNullOrBlank()) {
                        labelPrefix
                    } else {
                        defaultLabel(targetPackage)
                    }

                    CloneBus.post(
                        CloneBus.CloneProgressEvent(
                            targetPackage = targetPackage,
                            labelPrefix = effectivePrefix,
                            cloneIndex = 1,
                            totalClones = cloneCount,
                            percent = 3,
                            message = "جاري التحقق السحابي وحجز بصمة هاتف معزولة للنسخة…",
                            finished = false,
                            success = false,
                            mutatedPackage = null,
                            sessionId = -1
                        )
                    )

                    val ticket = dev.cloneforge.app.security.LicenseManager
                        .requestForgeTicket(applicationContext, targetPackage, cloneCount)
                    if (!ticket.ok) {
                        val err = ticket.errorMessage.ifEmpty { "Server license verification failed" }
                        CloneBus.post(
                            CloneBus.CloneProgressEvent(
                                targetPackage = targetPackage,
                                labelPrefix = effectivePrefix,
                                cloneIndex = 1,
                                totalClones = cloneCount,
                                percent = -1,
                                message = err,
                                finished = true,
                                success = false,
                                mutatedPackage = null,
                                sessionId = -1
                            )
                        )
                        continue
                    }

                    val indices = allocateCloneIndices(targetPackage, cloneCount, history)
                    for ((stepPos, actualIndex) in indices.withIndex()) {
                        val stepNum = stepPos + 1
                        val profileForStep = ticket.profilesJson.getOrNull(stepPos)
                        val assignedEmail = if (totalApps == 1) boundEmails.getOrNull(stepPos).orEmpty() else ""
                        val assignedBatch = if (totalApps == 1) (boundBatches.getOrNull(stepPos) ?: 0) else 0
                        runCatching {
                            buildOneClone(
                                history = history,
                                targetPackage = targetPackage,
                                labelPrefix = effectivePrefix,
                                index = actualIndex,
                                stepNum = stepNum,
                                cloneCount = cloneCount,
                                appIndex = pkgIdx + 1,
                                totalApps = totalApps,
                                addNumberName = addNumberName,
                                addNumberIcon = addNumberIcon,
                                hueEnabled = hueEnabled,
                                rootInstall = rootInstall,
                                shizukuInstall = shizukuInstall,
                                silent = silent,
                                adbStageOnly = adbStageOnly,
                                serverProfileJson = profileForStep,
                                assignedEmail = assignedEmail,
                                assignedBatch = assignedBatch
                            )
                        }.onFailure { t ->
                            Log.e(TAG, "clone #$actualIndex of $targetPackage crashed", t)
                            CloneBus.post(
                                CloneBus.CloneProgressEvent(
                                    targetPackage = targetPackage,
                                    labelPrefix = effectivePrefix,
                                    cloneIndex = actualIndex,
                                    totalClones = cloneCount,
                                    percent = -1,
                                    message = t.message ?: getString(R.string.notif_install_failed_generic),
                                    finished = true,
                                    success = false,
                                    mutatedPackage = null,
                                    sessionId = -1,
                                    stepIndex = stepNum
                                )
                            )
                        }
                    }
                }
            }
        } finally {
            val remaining = CloneBus.endJob()
            withContext(Dispatchers.Main.immediate) {
                if (remaining <= 0) {
                    stopForegroundCompat()
                }
                stopSelfResult(startId)
            }
        }
    }

    private fun allocateCloneIndices(
        targetPackage: String,
        count: Int,
        history: CloneHistoryStore
    ): List<Int> {
        val usedIndices = HashSet<Int>()
        val pkgRegex = Regex("^" + Regex.escape(targetPackage) + "\\.cf(\\d+)$")
        runCatching {
            packageManager.getInstalledPackages(0).forEach { info ->
                pkgRegex.matchEntire(info.packageName)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
                    usedIndices.add(it)
                }
            }
        }
        val suffixRegex = Regex("\\.cf(\\d+)$")
        history.clonesOf(targetPackage).forEach { entry ->
            suffixRegex.find(entry.clonePackage)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
                usedIndices.add(it)
            }
        }
        val result = ArrayList<Int>(count)
        var candidate = 1
        while (result.size < count) {
            if (!usedIndices.contains(candidate)) {
                result.add(candidate)
                usedIndices.add(candidate)
            }
            candidate++
        }
        return result
    }

    private suspend fun buildOneClone(
        history: CloneHistoryStore,
        targetPackage: String,
        labelPrefix: String,
        index: Int,
        stepNum: Int,
        cloneCount: Int,
        appIndex: Int,
        totalApps: Int,
        addNumberName: Boolean,
        addNumberIcon: Boolean,
        hueEnabled: Boolean,
        rootInstall: Boolean,
        shizukuInstall: Boolean,
        silent: Boolean,
        adbStageOnly: Boolean = false,
        serverProfileJson: String? = null,
        assignedEmail: String = "",
        assignedBatch: Int = 0
    ) {
        val contentLabel = if (addNumberName) "$labelPrefix #$index" else labelPrefix
        val badgeText = if (addNumberIcon) "#$index" else null
        val hueShiftDeg = if (hueEnabled) ((index * 137.5f) % 360f) else 0f

        val appTag = if (totalApps > 1) "[$appIndex/$totalApps] " else ""

        val pipeline = CloneForgePipeline(applicationContext) { percent, message ->
            val pct = percent.coerceIn(0, 100)
            CloneBus.post(CloneBus.CloneProgressEvent(
                targetPackage = targetPackage,
                labelPrefix = labelPrefix,
                cloneIndex = index,
                totalClones = cloneCount,
                percent = pct,
                message = "$appTag$message",
                finished = false,
                success = false,
                mutatedPackage = null,
                sessionId = -1,
                stepIndex = stepNum
            ))
            updateProgressNotification(pct, contentLabel, message, stepNum, cloneCount, appIndex, totalApps)
        }

        CloneBus.post(CloneBus.CloneProgressEvent(
            targetPackage = targetPackage,
            labelPrefix = labelPrefix,
            cloneIndex = index,
            totalClones = cloneCount,
            percent = 0,
            message = "$appTag${getString(R.string.clone_step_starting)}",
            finished = false,
            success = false,
            mutatedPackage = null,
            sessionId = -1,
            stepIndex = stepNum
        ))

        val compactStorage = PreferencesManager(applicationContext).isCompactStorageEnabled
        val leaseBindingToken = dev.cloneforge.app.security.LicenseManager.buildCloneBindingToken(
            applicationContext,
            targetPackage,
            dev.cloneforge.patcher.CfConstants.cloneSuffix(index)
        )
        val result: CloneResult = pipeline.buildAndInstall(
            targetPackage = targetPackage,
            cloneIndex = index,
            appLabel = contentLabel,
            hueShiftDeg = hueShiftDeg,
            silent = silent,
            badgeEnabled = addNumberIcon,
            useRoot = rootInstall,
            useShizuku = shizukuInstall,
            compactStorage = compactStorage,
            serverProfileJson = serverProfileJson,
            leaseBindingToken = leaseBindingToken,
            adbStageOnly = adbStageOnly
        )

        var deviceSummary: String? = null
        if (!serverProfileJson.isNullOrBlank()) {
            runCatching {
                val j = org.json.JSONObject(serverProfileJson)
                val mfg = j.optString("manufacturer", "").trim()
                val mod = j.optString("model", "").trim()
                val rel = j.optString("release", "").trim()
                val title = if (mod.startsWith(mfg, ignoreCase = true) || mfg.isEmpty()) mod else "$mfg $mod"
                if (title.isNotBlank()) {
                    deviceSummary = if (rel.isNotBlank()) "$title · Android $rel" else title
                }
            }
        }

        if (result.success) {
            val mutated = result.mutatedPackage ?: defaultMutated(targetPackage, index)
            val stageDir = result.adbStageDir ?: result.apkPath
            if (result.sessionId == -300 && !stageDir.isNullOrBlank()) {
                CloneBus.pendingAdbStageDirs.add(stageDir)
            }
            val autoQuarantined = when {
                dev.cloneforge.patcher.installer.RootHelper.isRootAvailable() ->
                    dev.cloneforge.patcher.installer.RootHelper.quarantineCloneBackground(mutated, false)
                dev.cloneforge.patcher.installer.ShizukuInstaller.isShizukuPermissionGranted() ->
                    dev.cloneforge.patcher.installer.ShizukuInstaller.quarantineCloneBackground(mutated)
                else -> false
            }
            history.addClone(
                originalPackage = targetPackage,
                clonePackage = mutated,
                cloneLabel = contentLabel,
                apkPath = result.apkPath.orEmpty(),
                boundEmail = assignedEmail.takeIf { it.isNotBlank() },
                batchNumber = if (assignedEmail.isNotBlank()) assignedBatch else null,
                deviceModelSummary = deviceSummary,
                isQuarantined = autoQuarantined
            )
            if (assignedEmail.isNotBlank()) {
                runCatching {
                    val bindingsArr = dev.cloneforge.app.security.CloudAccountsStore
                        .buildBindingsJsonArray(applicationContext, history)
                    if (bindingsArr.length() > 0) {
                        dev.cloneforge.app.security.LicenseManager.pushCloudBindings(applicationContext, bindingsArr)
                    }
                }
            }
        }

        withContext(Dispatchers.Main.immediate) {
            val awaitingSystemConfirm = result.success && result.sessionId > 0 && !silent && !rootInstall && !shizukuInstall && !adbStageOnly
            CloneBus.post(CloneBus.CloneProgressEvent(
                targetPackage = targetPackage,
                labelPrefix = labelPrefix,
                cloneIndex = index,
                totalClones = cloneCount,
                percent = if (awaitingSystemConfirm) 97 else 100,
                message = "$appTag${result.message}",
                finished = !awaitingSystemConfirm,
                success = result.success,
                mutatedPackage = result.mutatedPackage,
                sessionId = result.sessionId,
                apkPath = result.apkPath,
                stepIndex = stepNum
            ))

            if (result.success) {
                val mutated = result.mutatedPackage ?: defaultMutated(targetPackage, index)
                notifyCompletion(
                    notificationId = completionId(result.sessionId, index),
                    title = getString(R.string.notif_clone_installed_title, contentLabel),
                    text = if (assignedEmail.isNotBlank()) "$mutated · $assignedEmail" else mutated
                )
            } else {
                notifyCompletion(
                    notificationId = completionId(result.sessionId, index),
                    title = getString(R.string.notif_clone_failed_title, contentLabel),
                    text = result.message
                )
            }
        }
    }

    // ---- notifications ------------------------------------------------------

    private fun goForeground() {
        val notification = NotificationFactory(this).build(
            title = getString(R.string.notif_clone_running_title),
            text = getString(R.string.notif_preparing),
            channel = CloneForgeApp.CHANNEL_CLONE_JOBS,
            ongoing = true,
            progress = -1
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIF_PROGRESS_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIF_PROGRESS_ID, notification)
            }
        }.onFailure { t ->
            Log.w(TAG, "Unable to enter foreground service state (Android 12+ restriction)", t)
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    private fun updateProgressNotification(
        percent: Int,
        contentLabel: String,
        message: String,
        index: Int,
        cloneCount: Int,
        appIndex: Int,
        totalApps: Int
    ) {
        val title = if (totalApps > 1) {
            "Batch Cloning ($appIndex of $totalApps apps)"
        } else {
            getString(R.string.notif_clone_running_title)
        }
        val subtitle = if (cloneCount > 1) {
            getString(
                R.string.notif_clone_progress_arg,
                index, cloneCount, contentLabel
            ) + " · " + message
        } else {
            "$contentLabel · $message"
        }

        val notification = NotificationFactory(this).build(
            title = title,
            text = subtitle,
            channel = CloneForgeApp.CHANNEL_CLONE_JOBS,
            ongoing = true,
            progress = percent.coerceIn(0, 100)
        )
        runCatching { notificationManager.notify(NOTIF_PROGRESS_ID, notification) }
            .onFailure { Log.w(TAG, "cannot update clone progress notification", it) }
    }

    private fun notifyCompletion(notificationId: Int, title: String, text: String) {
        val notification = NotificationFactory(this)
            .build(title, text, CloneForgeApp.CHANNEL_INSTALL_JOBS, ongoing = false, progress = -1)
        runCatching { notificationManager.notify(notificationId, notification) }
            .onFailure { Log.w(TAG, "cannot post install notification", it) }
    }

    private fun defaultLabel(targetPackage: String): String = try {
        val ai: ApplicationInfo = packageManager.getApplicationInfo(targetPackage, 0)
        packageManager.getApplicationLabel(ai).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        targetPackage
    }

    companion object {
        private const val TAG = "CloneService"

        // Extras sent by MainActivity.
        const val EXTRA_TARGET_PACKAGE = "dev.cloneforge.EXTRA_TARGET_PACKAGE"
        const val EXTRA_TARGET_PACKAGES = "dev.cloneforge.EXTRA_TARGET_PACKAGES"
        const val EXTRA_APP_LABEL = "dev.cloneforge.EXTRA_APP_LABEL"
        const val EXTRA_CLONE_COUNT = "dev.cloneforge.EXTRA_CLONE_COUNT"
        const val EXTRA_ADD_NUMBER_NAME = "dev.cloneforge.EXTRA_ADD_NUMBER_NAME"
        const val EXTRA_ADD_NUMBER_ICON = "dev.cloneforge.EXTRA_ADD_NUMBER_ICON"
        const val EXTRA_HUE_ENABLED = "dev.cloneforge.EXTRA_HUE_ENABLED"
        const val EXTRA_BADGE_ENABLED = "dev.cloneforge.EXTRA_BADGE_ENABLED"
        const val EXTRA_ROOT_INSTALL = "dev.cloneforge.EXTRA_ROOT_INSTALL"
        const val EXTRA_SHIZUKU_INSTALL = "dev.cloneforge.EXTRA_SHIZUKU_INSTALL"
        const val EXTRA_SILENT = "dev.cloneforge.EXTRA_SILENT"
        const val EXTRA_ADB_STAGE_ONLY = "dev.cloneforge.EXTRA_ADB_STAGE_ONLY"
        const val EXTRA_BOUND_EMAILS = "dev.cloneforge.EXTRA_BOUND_EMAILS"
        const val EXTRA_BOUND_BATCHES = "dev.cloneforge.EXTRA_BOUND_BATCHES"

        const val NOTIF_PROGRESS_ID = 2001

        private val completionIds = AtomicInteger(3000)

        fun defaultMutated(targetPackage: String, index: Int): String =
            "$targetPackage.cf" + index.toString().padStart(3, '0')

        private fun completionId(sessionId: Int, index: Int): Int =
            if (sessionId > 0) 3000 + sessionId % 10_000 else completionIds.incrementAndGet()
    }
}

/**
 * Builds the service notifications: linking to MainActivity, styled for the
 * `clone_jobs` / `install_jobs` channels created in [CloneForgeApp].
 */
private class NotificationFactory(context: CloneService) {
    private val appContext = context.applicationContext

    fun build(
        title: String,
        text: String,
        channel: String,
        ongoing: Boolean,
        progress: Int
    ): Notification {
        val builder = NotificationCompat.Builder(appContext, channel)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(ongoing)
            .setOnlyAlertOnce(ongoing)
            .setAutoCancel(!ongoing)
            .setContentIntent(openAppPointer(appContext))
        if (progress >= 0) {
            builder.setProgress(100, progress, false)
        }
        return builder.build()
    }

    private fun openAppPointer(context: android.content.Context): android.app.PendingIntent =
        android.app.PendingIntent.getActivity(
            context,
            1,
            Intent(context, MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            ),
            android.app.PendingIntent.FLAG_IMMUTABLE
        )
}
