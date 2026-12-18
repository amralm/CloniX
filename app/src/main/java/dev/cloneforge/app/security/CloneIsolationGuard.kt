package dev.cloneforge.app.security

import android.content.Context
import dev.cloneforge.app.CloneHistoryStore
import dev.cloneforge.patcher.installer.RootHelper
import dev.cloneforge.patcher.installer.ShizukuInstaller

/**
 * Single-Active-Clone Isolation Guard.
 *
 * Guarantees that when the user (or E-Plus Bot over ADB) launches a clone (e.g. Bing #2),
 * ALL sibling clones (Bing #1, Bing #3..#16) are immediately force-stopped and locked out
 * of Android background execution / wake-locks so two accounts NEVER emit concurrent
 * network telemetry on the same IP.
 */
object CloneIsolationGuard {

    data class QuarantineSummary(
        val privilegedEngineUsed: Boolean,
        val quarantinedCount: Int
    )

    /**
     * Force-stops and background-locks every sibling clone of the same original app
     * before unfreezing and allowing [targetClonePackage].
     */
    fun activateExclusive(
        context: Context,
        targetClonePackage: String,
        freezeSiblingsOnRoot: Boolean = false
    ): QuarantineSummary {
        val history = CloneHistoryStore(context)
        val targetEntry = history.findByClonePackage(targetClonePackage)
        val origPkg = targetEntry?.originalPackage
            ?: targetClonePackage.substringBeforeLast(".cf", "")

        val hasRoot = RootHelper.isRootAvailable()
        val hasShizuku = ShizukuInstaller.isShizukuPermissionGranted()
        var quarantined = 0

        val siblings = if (origPkg.isNotBlank()) {
            history.clonesOf(origPkg).filter { it.clonePackage != targetClonePackage }
        } else {
            history.clones().filter { it.clonePackage != targetClonePackage }
        }

        for (sib in siblings) {
            val ok = when {
                hasRoot -> RootHelper.quarantineCloneBackground(sib.clonePackage, freezeSiblingsOnRoot)
                hasShizuku -> ShizukuInstaller.quarantineCloneBackground(sib.clonePackage)
                else -> false
            }
            if (ok) {
                quarantined++
                history.updateCloneMetadata(clonePackage = sib.clonePackage, isQuarantined = true)
            }
        }

        when {
            hasRoot -> RootHelper.allowCloneForeground(targetClonePackage)
            hasShizuku -> ShizukuInstaller.allowCloneForeground(targetClonePackage)
        }
        history.updateCloneMetadata(clonePackage = targetClonePackage, isQuarantined = false)

        return QuarantineSummary(
            privilegedEngineUsed = hasRoot || hasShizuku,
            quarantinedCount = quarantined
        )
    }

    /**
     * Stops and locks background execution of ALL tracked clones immediately
     * (ideal right before rotating Mobile IP / Airplane Mode).
     */
    fun quarantineAll(context: Context, freezeOnRoot: Boolean = false): QuarantineSummary {
        val history = CloneHistoryStore(context)
        val hasRoot = RootHelper.isRootAvailable()
        val hasShizuku = ShizukuInstaller.isShizukuPermissionGranted()
        var count = 0

        for (entry in history.clones()) {
            val ok = when {
                hasRoot -> RootHelper.quarantineCloneBackground(entry.clonePackage, freezeOnRoot)
                hasShizuku -> ShizukuInstaller.quarantineCloneBackground(entry.clonePackage)
                else -> false
            }
            if (ok) {
                count++
                history.updateCloneMetadata(clonePackage = entry.clonePackage, isQuarantined = true)
            }
        }
        return QuarantineSummary(
            privilegedEngineUsed = hasRoot || hasShizuku,
            quarantinedCount = count
        )
    }
}
