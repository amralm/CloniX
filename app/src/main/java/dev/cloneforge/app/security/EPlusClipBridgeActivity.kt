package dev.cloneforge.app.security

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import dev.cloneforge.patcher.installer.RootHelper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Zero-UI (<45ms) Foreground Clipboard Focus Bridge for Android 14–16.
 * Android 14+ blocks background services/providers from calling ClipboardManager.setPrimaryClip
 * unless the package holds foreground window focus.
 *
 * Security Guarantees:
 *   - android:exported="false": cannot be invoked by any third-party app.
 *   - Secret text is NEVER placed into Intent extras (zero logcat leakage); held strictly in an
 *     ephemeral in-process AtomicReference with a 6-second TTL and wiped immediately on consumption.
 */
class EPlusClipBridgeActivity : Activity() {

    private data class StagedClipOp(
        val text: String,
        val clearOnly: Boolean,
        val expiresAtMs: Long,
        val latch: CountDownLatch,
        val outcomeOk: AtomicBoolean = AtomicBoolean(false)
    )

    companion object {
        private val stagedOpRef = AtomicReference<StagedClipOp?>(null)

        fun executeClipboardWrite(ctx: Context, text: String, clearOnly: Boolean, timeoutMs: Long = 900L): Boolean {
            val op = StagedClipOp(
                text = if (clearOnly) "" else text,
                clearOnly = clearOnly,
                expiresAtMs = System.currentTimeMillis() + 6_000L,
                latch = CountDownLatch(1)
            )
            // Release any previous waiter so concurrent calls never hang until timeout.
            stagedOpRef.getAndSet(op)?.latch?.countDown()
            return try {
                val intent = Intent(ctx, EPlusClipBridgeActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION or
                            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                }
                ctx.startActivity(intent)
                if (!op.latch.await(280L, TimeUnit.MILLISECONDS)) {
                    RootHelper.launchInternalComponent(ctx.packageName, EPlusClipBridgeActivity::class.java.name)
                    op.latch.await(timeoutMs, TimeUnit.MILLISECONDS)
                }
                stagedOpRef.compareAndSet(op, null)
                op.outcomeOk.get()
            } catch (_: Throwable) {
                stagedOpRef.compareAndSet(op, null)
                op.latch.countDown()
                false
            }
        }
    }

    private var applied = false
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(0, 0)
        window?.apply {
            addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            attributes = attributes.apply {
                width = 1
                height = 1
                alpha = 0f
            }
        }
        // Failsafe self-close if window focus callback is delayed
        mainHandler.postDelayed({ applyIfPendingAndFinish() }, 420L)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyIfPendingAndFinish()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        if (!applied) {
            applied = true
            stagedOpRef.getAndSet(null)?.latch?.countDown()
        }
        super.onDestroy()
    }

    private fun applyIfPendingAndFinish() {
        if (applied) return
        applied = true
        mainHandler.removeCallbacksAndMessages(null)
        val op = stagedOpRef.getAndSet(null)
        if (op != null && System.currentTimeMillis() <= op.expiresAtMs) {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (cm != null) {
                    if (op.clearOnly) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            cm.clearPrimaryClip()
                        } else {
                            cm.setPrimaryClip(ClipData.newPlainText("", ""))
                        }
                    } else {
                        cm.setPrimaryClip(ClipData.newPlainText("eplus", op.text))
                    }
                    op.outcomeOk.set(true)
                }
            } catch (_: Throwable) {
                op.outcomeOk.set(false)
            } finally {
                op.latch.countDown()
            }
        } else {
            op?.latch?.countDown()
        }
        if (!isFinishing) {
            finish()
            overridePendingTransition(0, 0)
        }
    }
}
