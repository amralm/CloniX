package dev.cloneforge.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import dev.cloneforge.app.security.LicenseManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Mandatory E-Plus Bot client license gate.
 * Verifies RSA-4096 signed capability leases from rewards_admin_panel before allowing access.
 */
class ActivationActivity : AppCompatActivity() {

    private lateinit var editKey: TextInputEditText
    private lateinit var btnActivate: MaterialButton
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

        editKey = findViewById(R.id.edit_license_key)
        btnActivate = findViewById(R.id.btn_activate)
        progress = findViewById(R.id.progress_activate)
        tvError = findViewById(R.id.tv_act_error)
        tvDeviceId = findViewById(R.id.tv_device_id)

        tvDeviceId.text = "Device ID: ${LicenseManager.getDeviceId(this)}"
        val stored = LicenseManager.getStoredLicenseKey(this)
        if (stored.isNotEmpty()) {
            editKey.setText(stored)
            attemptActivate(stored)
        }

        btnActivate.setOnClickListener {
            val key = editKey.text?.toString().orEmpty().trim()
            if (key.isEmpty()) {
                showError("Please enter your E-Plus Bot license key")
                return@setOnClickListener
            }
            attemptActivate(key)
        }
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
