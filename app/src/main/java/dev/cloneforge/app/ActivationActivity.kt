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
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import dev.cloneforge.app.security.ClonerUpdater
import dev.cloneforge.app.security.LicenseManager
import dev.cloneforge.app.ui.NeonLogoView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Mandatory E-Plus Bot client license gate.
 * Verifies RSA-4096 signed capability leases from rewards_admin_panel before allowing access.
 */
class ActivationActivity : AppCompatActivity() {

    private lateinit var neonLogo: NeonLogoView
    private lateinit var editKey: TextInputEditText
    private lateinit var btnPaste: MaterialButton
    private lateinit var btnActivate: MaterialButton
    private lateinit var btnStealthProof: MaterialButton
    private lateinit var progress: ProgressBar
    private lateinit var tvError: TextView
    private lateinit var tvDeviceId: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (LicenseManager.hasValidLocalLease(this)) {
            openMain()
            return
        }

        setContentView(R.layout.activity_activation)

        neonLogo = findViewById(R.id.neon_logo_view)
        editKey = findViewById(R.id.edit_license_key)
        btnPaste = findViewById(R.id.btn_paste_key)
        btnActivate = findViewById(R.id.btn_activate)
        btnStealthProof = findViewById(R.id.btn_stealth_proof)
        progress = findViewById(R.id.progress_activate)
        tvError = findViewById(R.id.tv_act_error)
        tvDeviceId = findViewById(R.id.tv_device_id)

        playIntroAnimation()
        ClonerUpdater.checkForUpdate(this)

        val devId = LicenseManager.getDeviceId(this)
        tvDeviceId.text = "Device ID (اضغط للنسخ): $devId"
        tvDeviceId.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("E-Plus Device ID", devId))
            performSafeHaptic(it)
            Toast.makeText(this, "تم نسخ معرف الجهاز", Toast.LENGTH_SHORT).show()
        }

        btnPaste.setOnClickListener { v ->
            performSafeHaptic(v)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty().trim()
            if (clipText.isEmpty()) {
                Toast.makeText(this, "الحافظة فارغة — انسخ مفتاح التفعيل أولاً", Toast.LENGTH_SHORT).show()
            } else {
                editKey.setText(clipText)
                editKey.setSelection(clipText.length)
                tvError.visibility = View.GONE
                Toast.makeText(this, "تم لصق المفتاح", Toast.LENGTH_SHORT).show()
            }
        }

        btnStealthProof.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("هندسة الحماية والعزل (Verified)")
                .setMessage(
                    "• تفعيل سيرفر RSA-4096 + تذاكر استنساخ موقّعة ومنفصلة عن مقاعد الكمبيوتر.\n" +
                    "• عزل Google Advertising ID و Play Install Referrer على مستوى IActivityManager.\n" +
                    "• تطهير WebView User-Agent وخصائص النظام C++ (__system_property_get).\n" +
                    "• تزييف الرام (/proc/meminfo + MemoryInfo) وإخفاء حزم الكلونر تلقائياً.\n" +
                    "• يعمل بكامل القوة على أندرويد 9 إلى 16 (روت / شيزوكو / بدون روت)."
                )
                .setPositiveButton("حسناً", null)
                .show()
        }

        val stored = LicenseManager.getStoredLicenseKey(this)
        if (stored.isNotEmpty()) {
            editKey.setText(stored)
            attemptActivate(stored)
        }

        btnActivate.setOnClickListener { v ->
            performSafeHaptic(v)
            val key = editKey.text?.toString().orEmpty().trim()
            if (key.isEmpty()) {
                showError("يرجى إدخال أو لصق مفتاح التفعيل الخاص ببوت E-Plus")
                return@setOnClickListener
            }
            attemptActivate(key)
        }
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

    private fun attemptActivate(key: String) {
        tvError.visibility = View.GONE
        btnActivate.isEnabled = false
        progress.visibility = View.VISIBLE

        lifecycleScope.launch(Dispatchers.IO) {
            val res = LicenseManager.activate(applicationContext, key)
            withContext(Dispatchers.Main) {
                btnActivate.isEnabled = true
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
