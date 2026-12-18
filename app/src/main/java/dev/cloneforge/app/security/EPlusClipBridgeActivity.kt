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
        val latch: CountDownLatch
    )

    companion object {
        private val stagedOpRef = AtomicReference<StagedClipOp?>(null)
        @Volatile
        private var lastOutcomeOk: Boolean = false

        fun executeClipboardWrite(ctx: Context, text: String, clearOnly: Boolean, timeoutMs: Long = 900L): Boolean {
            val latch = CountDownLatch(1)
            lastOutcomeOk = false
            stagedOpRef.set(
                StagedClipOp(
                    text = if (clearOnly) "" else text,
                    clearOnly = clearOnly,
                    expiresAtMs = System.currentTimeMillis() + 6_000L,
                    latch = latch
                )
            )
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
                if (!latch.await(280L, TimeUnit.MILLISECONDS)) {
                    RootHelper.launchInternalComponent(ctx.packageName, EPlusClipBridgeActivity::class.java.name)
                    latch.await(timeoutMs, TimeUnit.MILLISECONDS)
                }
                lastOutcomeOk
            } catch (_: Throwable) {
                stagedOpRef.set(null)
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

    private fun applyIfPendingAndFinish() {
        if (applied) return
        applied = true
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
                    lastOutcomeOk = true
                }
            } catch (_: Throwable) {
                lastOutcomeOk = false
            } finally {
                op.latch.countDown()
            }
        } else {
            op?.latch?.countDown()
        }
        finish()
        overridePendingTransition(0, 0)
    }
}
