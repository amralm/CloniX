package dev.cloneforge.app

import android.content.Intent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * Simple process-wide event bus for clone progress.
 *
 * [CloneService] publishes here; [MainActivity] collects and can react
 * (e.g. refresh the "Your clones" section) without any explicit wiring.
 * Chosen over a Broadcast Intent to avoid the deprecated LocalBroadcastManager.
 */
object CloneBus {

    data class CloneProgressEvent(
        val targetPackage: String,
        val labelPrefix: String,
        val cloneIndex: Int,
        val totalClones: Int,
        /** Pipeline percent 0..100, or -1 while unknown. */
        val percent: Int,
        val message: String,
        /** True once this clone finished (success or failure). */
        val finished: Boolean,
        val success: Boolean,
        val mutatedPackage: String?,
        val sessionId: Int,
        val apkPath: String? = null,
        /** 1-based step position within the current batch (1..totalClones), 0 when unspecified. */
        val stepIndex: Int = 0,
        /** Foreground-launchable PackageInstaller confirmation Intent for STATUS_PENDING_USER_ACTION. */
        val confirmIntent: Intent? = null
    )

    private val _events = MutableSharedFlow<CloneProgressEvent>(
        replay = 4,
        extraBufferCapacity = 64
    )

    /** Hot stream of progress/finish events; late collectors get the last 4 events. */
    val events: SharedFlow<CloneProgressEvent> = _events

    private val _latest = MutableStateFlow<CloneProgressEvent?>(null)

    /** Last event emitted, for quick state inspection. */
    val latest: StateFlow<CloneProgressEvent?> = _latest

    private val activeJobCount = AtomicInteger(0)

    @Volatile
    var mainActivityInForeground: Boolean = false

    val activeJobRunning: Boolean
        get() = activeJobCount.get() > 0

    fun beginJob(): Int = activeJobCount.incrementAndGet()

    fun endJob(): Int = activeJobCount.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }

    /** Directories staged under externalCacheDir/adb_stage/<pkg> awaiting silent Windows ADB pm install. */
    val pendingAdbStageDirs: ConcurrentLinkedQueue<String> = ConcurrentLinkedQueue()

    fun post(event: CloneProgressEvent) {
        _latest.value = event
        _events.tryEmit(event)
    }

    fun clear() {
        _latest.value = null
    }
}
