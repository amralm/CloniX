package dev.cloneforge.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dev.cloneforge.app.security.ClonerUpdater
import dev.cloneforge.app.security.LicenseManager
import dev.cloneforge.app.ui.NeonLogoView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Mandatory E-Plus Bot client license gate.
 * Every cold start verifies live with the E-Plus server before entering MainActivity.
 */
class ActivationActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_KICKOUT_REASON = "extra_kickout_reason"
    }

    private lateinit var neonLogo: NeonLogoView
    private lateinit var tilKey: TextInputLayout
    private lateinit var editKey: TextInputEditText
    private lateinit var cbRemember: MaterialCheckBox
    private lateinit var btnActivate: MaterialButton
    private lateinit var progress: ProgressBar
    private lateinit var tvError: TextView
    private lateinit var tvDeviceId: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PreferencesManager(this).applyTheme()

        val kickoutReason = intent?.getStringExtra(EXTRA_KICKOUT_REASON)?.trim().orEmpty()
        if (kickoutReason.isEmpty() && LicenseManager.hasActiveInMemoryLease()) {
            openMain()
            return
        }

        setContentView(R.layout.activity_activation)

        neonLogo = findViewById(R.id.neon_logo_view)
        tilKey = findViewById(R.id.til_license_key)
        editKey = findViewById(R.id.edit_license_key)
        cbRemember = findViewById(R.id.cb_remember_key)
        btnActivate = findViewById(R.id.btn_activate)
        progress = findViewById(R.id.progress_activate)
        tvError = findViewById(R.id.tv_act_error)
        tvDeviceId = findViewById(R.id.tv_device_id)

        playIntroAnimation()
        ClonerUpdater.checkForUpdate(this)

        cbRemember.isChecked = LicenseManager.isRememberKeyEnabled(this)

        val devId = LicenseManager.getDeviceId(this)
        tvDeviceId.text = "معرف الجهاز: $devId"
        tvDeviceId.setOnClickListener { v ->
            runCatching {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("E-Plus Device ID", devId))
                performSafeHaptic(v)
                Toast.makeText(this, "تم نسخ معرف الجهاز", Toast.LENGTH_SHORT).show()
            }
        }

        tilKey.setEndIconOnClickListener { v ->
            runCatching {
                performSafeHaptic(v)
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = cm?.primaryClip
                val raw = if (clip != null && clip.itemCount > 0) {
                    clip.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                } else {
                    ""
                }
                val cleaned = raw.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.isNotEmpty() }
                    .orEmpty()
                    .take(128)
                if (cleaned.isEmpty()) {
                    Toast.makeText(this, "الحافظة فارغة — انسخ مفتاح التفعيل أولاً", Toast.LENGTH_SHORT).show()
                } else {
                    editKey.setText(cleaned)
                    val len = editKey.text?.length ?: 0
                    if (len > 0) editKey.setSelection(len)
                    tvError.visibility = View.GONE
                    Toast.makeText(this, "تم لصق المفتاح", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val stored = LicenseManager.getStoredLicenseKey(this)
        if (stored.isNotEmpty() && cbRemember.isChecked) {
            editKey.setText(stored)
        }

        if (kickoutReason.isNotEmpty()) {
            showError(kickoutReason)
        } else if (stored.isNotEmpty() && cbRemember.isChecked) {
            attemptActivate(stored, true)
        }

        btnActivate.setOnClickListener { v ->
            runCatching {
                performSafeHaptic(v)
                val key = editKey.text?.toString().orEmpty().trim()
                if (key.isEmpty()) {
                    showError("يرجى إدخال أو لصق مفتاح التفعيل")
                    return@setOnClickListener
                }
                attemptActivate(key, cbRemember.isChecked)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ClonerUpdater.resumePendingUpdateIfPermitted(this)
    }

    private fun playIntroAnimation() {
        neonLogo.scaleX = 0.72f
        neonLogo.scaleY = 0.72f
        neonLogo.alpha = 0f
        neonLogo.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(750L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun performSafeHaptic(view: View) {
        val flag = if (Build.VERSION.SDK_INT >= 30) {
            HapticFeedbackConstants.CONFIRM
        } else {
            HapticFeedbackConstants.VIRTUAL_KEY
        }
        view.performHapticFeedback(flag)
    }

    private fun attemptActivate(key: String, rememberKey: Boolean) {
        tvError.visibility = View.GONE
        btnActivate.isEnabled = false
        btnActivate.text = "جاري التحقق من الاشتراك..."
        progress.visibility = View.VISIBLE

        lifecycleScope.launch(Dispatchers.IO) {
            val res = LicenseManager.activate(applicationContext, key, rememberKey)
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                btnActivate.isEnabled = true
                btnActivate.text = getString(R.string.act_button)
                progress.visibility = View.GONE
                if (res.ok) {
                    openMain()
                } else {
                    showError(res.errorMessage)
                }
            }
        }
    }

    private fun showError(msg: String) {
        tvError.text = msg
        tvError.visibility = View.VISIBLE
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
