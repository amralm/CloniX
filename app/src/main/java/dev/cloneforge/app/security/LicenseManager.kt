package dev.cloneforge.app.security

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Base64
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * Server-Side License Authority & RSA-4096 Capability Lease Verifier for E-Plus Cloner.
 * Connects to rewards_admin_panel (/api/cloner/activate and /api/cloner/forge-ticket).
 */
object LicenseManager {

    private const val SERVER_URL = "https://rewards-admin-panel-production.onrender.com"
    private const val PREFS_NAME = "eplus_cloner_license_v1"
    private const val KEY_LICENSE = "license_key"
    private const val KEY_PLAN = "plan"
    private const val KEY_CUSTOMER = "customer_name"
    private const val KEY_EXPIRES_AT = "lease_expires_at"
    private const val KEY_ISSUED_AT = "lease_issued_at"
    private const val KEY_NONCE = "lease_nonce"
    private const val KEY_SIG = "lease_sig"
    private const val KEY_USED_DEVICES = "used_devices"
    private const val KEY_MAX_DEVICES = "max_devices"

    private const val RSA_PUBLIC_KEY_B64 =
        "MIICIjANBgkqhkiG9w0BAQEFAAOCAg8AMIICCgKCAgEAsEtJMF0yAVqrqOsl167y" +
        "W42TeHDxuSCYg8spX9W+qX/T79WcoX9gKUt42g7McZ2fA9ycedgROE92flJbxLol" +
        "jIX65O1LNnclx0ltqzxC8cEg+6N2ZAMphIe/g2PnTUH5KKXo80yerhu2MOW8BMNh" +
        "pUXGf3rfYMCvOL8+NvnNjhH10ZPn3TGgmxx85v9cJ2M1FtdgSbqurBkPbBbVMvSd" +
        "/bT/wJdEgBOqbk5kHEXaB/FXPfvOjMCuhjK8ocCjpDJrIsVkvKXxM13eJzpcnyAU" +
        "BlIIhMZzCmfxa/PcRK7ra6n92kKaoghL5G8vMlu5WkzSz2AOfsw86JV7ysas9xUE" +
        "2p5Ot6kM6hu7ctppf/OOaAK+wEAZjbf5PKrIIQD4WaKgMbWsI6WCUGjHmNC9Lgqf" +
        "vJNMdD8lvuv85L+kWpz1xGrrh1LWkfq5aOO1G1m2ifJ/DSmhdf1CloKU7XvwLcrJ" +
        "udnjjorF0Esv30x3zLaZwss7PZDbbEAaar3zwBOW8ye73kM7BTHHs6jKNLXdEe3V" +
        "RcYKgh/OBKb80mBt1YmanM2t1b2/5qNtdxiLWRJEPuJjsId1kobCcY8OmkMXSY2y" +
        "S0YfHyjtf7d3wdutqI3KUKqq5F7C7DSsrFBDwrE5eXQ6JyHZzSFx6+xMTWSf2bys" +
        "KHrjnmNKAHBJw/eGsHezvmECAwEAAQ=="

    data class ActivationResult(
        val ok: Boolean,
        val plan: String = "",
        val customerName: String = "",
        val usedDevices: Int = 0,
        val maxDevices: Int = 2,
        val errorMessage: String = ""
    )

    data class ForgeTicketResult(
        val ok: Boolean,
        val profilesJson: List<String> = emptyList(),
        val errorMessage: String = ""
    )

    @SuppressLint("HardwareIds")
    fun getDeviceId(context: Context): String {
        val aid = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()
        val raw = "$aid:${Build.BRAND}:${Build.MODEL}:${Build.BOARD}:${Build.HARDWARE}"
        return "AND-" + sha256Hex(raw).take(32)
    }

    fun getDeviceName(): String {
        val mfg = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return "$mfg $model".trim().ifEmpty { "Android Device" }.take(64)
    }

    fun getStoredLicenseKey(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LICENSE, "").orEmpty().trim()
    }

    fun hasValidLocalLease(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val key = prefs.getString(KEY_LICENSE, "").orEmpty()
        val plan = prefs.getString(KEY_PLAN, "").orEmpty()
        val nonce = prefs.getString(KEY_NONCE, "").orEmpty()
        val issuedAt = prefs.getLong(KEY_ISSUED_AT, 0L)
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L)
        val sig = prefs.getString(KEY_SIG, "").orEmpty()
        if (key.isEmpty() || sig.isEmpty() || expiresAt <= System.currentTimeMillis()) {
            return false
        }
        val deviceId = getDeviceId(context)
        val canonical = "CLONER_LEASE_V1|$key|$deviceId|$plan|$nonce|$issuedAt|$expiresAt"
        return verifyRsaSignature(canonical, sig)
    }

    fun hasStoredKey(context: Context): Boolean = getStoredLicenseKey(context).isNotEmpty()

    fun clearSession(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun activate(context: Context, rawKey: String): ActivationResult {
        val licenseKey = rawKey.trim().uppercase()
        if (licenseKey.length < 8) {
            return ActivationResult(ok = false, errorMessage = "Invalid license key format")
        }
        val deviceId = getDeviceId(context)
        val nonce = generateNonce()
        val payload = JSONObject().apply {
            put("licenseKey", licenseKey)
            put("deviceId", deviceId)
            put("deviceName", getDeviceName())
            put("nonce", nonce)
        }

        val resp = postJson("$SERVER_URL/api/cloner/activate", payload)
            ?: return ActivationResult(ok = false, errorMessage = "Cannot reach E-Plus license server")

        if (!resp.optBoolean("ok", false)) {
            val code = resp.optString("code", "ERROR")
            val err = resp.optString("error", "Activation failed ($code)")
            return ActivationResult(ok = false, errorMessage = mapServerError(code, err))
        }

        val lease = resp.optJSONObject("lease")
            ?: return ActivationResult(ok = false, errorMessage = "Malformed server lease")
        val sig = resp.optString("signature", "")

        val rKey = lease.optString("licenseKey", "")
        val rDevice = lease.optString("deviceId", "")
        val plan = lease.optString("plan", "standard")
        val rNonce = lease.optString("nonce", "")
        val issuedAt = lease.optLong("issuedAt", 0L)
        val expiresAt = lease.optLong("expiresAt", 0L)
        val customerName = lease.optString("customerName", "")
        val usedDevices = lease.optInt("usedDevices", 1)
        val maxDevices = lease.optInt("maxDevices", 2)

        if (rNonce != nonce || rDevice != deviceId) {
            return ActivationResult(ok = false, errorMessage = "Lease binding mismatch")
        }

        val canonical = "CLONER_LEASE_V1|$rKey|$rDevice|$plan|$rNonce|$issuedAt|$expiresAt"
        if (!verifyRsaSignature(canonical, sig)) {
            return ActivationResult(ok = false, errorMessage = "RSA-4096 signature verification failed")
        }

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_LICENSE, rKey)
            .putString(KEY_PLAN, plan)
            .putString(KEY_CUSTOMER, customerName)
            .putString(KEY_NONCE, rNonce)
            .putLong(KEY_ISSUED_AT, issuedAt)
            .putLong(KEY_EXPIRES_AT, expiresAt)
            .putString(KEY_SIG, sig)
            .putInt(KEY_USED_DEVICES, usedDevices)
            .putInt(KEY_MAX_DEVICES, maxDevices)
            .apply()

        return ActivationResult(
            ok = true,
            plan = plan,
            customerName = customerName,
            usedDevices = usedDevices,
            maxDevices = maxDevices
        )
    }

    fun requestForgeTicket(context: Context, targetPackage: String, cloneCount: Int): ForgeTicketResult {
        val licenseKey = getStoredLicenseKey(context)
        if (licenseKey.isEmpty()) {
            return ForgeTicketResult(ok = false, errorMessage = "App not activated. Please enter your license key.")
        }
        val deviceId = getDeviceId(context)
        val nonce = generateNonce()
        val payload = JSONObject().apply {
            put("licenseKey", licenseKey)
            put("deviceId", deviceId)
            put("nonce", nonce)
            put("targetPackage", targetPackage)
            put("cloneCount", cloneCount)
        }

        val resp = postJson("$SERVER_URL/api/cloner/forge-ticket", payload)
            ?: return ForgeTicketResult(ok = false, errorMessage = "Cannot reach E-Plus license server")

        if (!resp.optBoolean("ok", false)) {
            val code = resp.optString("code", "ERROR")
            val err = resp.optString("error", "Forge authorization denied ($code)")
            if (code == "LICENSE_REVOKED" || code == "TAMPER_FLAGGED" || code == "LICENSE_EXPIRED" || code == "INVALID_KEY") {
                clearSession(context)
            }
            return ForgeTicketResult(ok = false, errorMessage = mapServerError(code, err))
        }

        val ticket = resp.optJSONObject("ticket")
            ?: return ForgeTicketResult(ok = false, errorMessage = "Missing server forge ticket")
        val profilesArr = resp.optJSONArray("profiles")
            ?: return ForgeTicketResult(ok = false, errorMessage = "Missing server device profiles")
        val sig = resp.optString("signature", "")

        val rKey = ticket.optString("licenseKey", "")
        val rDevice = ticket.optString("deviceId", "")
        val rPkg = ticket.optString("targetPackage", "")
        val rCount = ticket.optInt("cloneCount", 0)
        val rNonce = ticket.optString("nonce", "")
        val issuedAt = ticket.optLong("issuedAt", 0L)
        val expiresAt = ticket.optLong("expiresAt", 0L)
        val profilesHash = ticket.optString("profilesHash", "")

        if (rNonce != nonce || rDevice != deviceId || rPkg != targetPackage || rCount != cloneCount) {
            return ForgeTicketResult(ok = false, errorMessage = "Forge ticket mismatch")
        }
        val computedHash = sha256Hex(profilesArr.toString())
        if (!computedHash.equals(profilesHash, ignoreCase = true)) {
            return ForgeTicketResult(ok = false, errorMessage = "Server profile integrity mismatch")
        }

        val canonical = "CLONER_FORGE_V1|$rKey|$rDevice|$rPkg|$rCount|$rNonce|$issuedAt|$expiresAt|$profilesHash"
        if (!verifyRsaSignature(canonical, sig)) {
            return ForgeTicketResult(ok = false, errorMessage = "Forge ticket RSA-4096 signature invalid")
        }

        val list = ArrayList<String>(profilesArr.length())
        for (i in 0 until profilesArr.length()) {
            val obj = profilesArr.optJSONObject(i) ?: continue
            list.add(obj.toString())
        }
        if (list.isEmpty()) {
            return ForgeTicketResult(ok = false, errorMessage = "Server returned empty profiles")
        }
        return ForgeTicketResult(ok = true, profilesJson = list)
    }

    private fun mapServerError(code: String, fallback: String): String {
        return when (code) {
            "INVALID_KEY" -> "مفتاح التفعيل غير صحيح / Invalid license key"
            "LICENSE_REVOKED" -> "تم إيقاف هذا المفتاح من الإدارة / License revoked"
            "LICENSE_EXPIRED" -> "انتهت صلاحية الاشتراك / License expired"
            "TAMPER_FLAGGED" -> "تم حظر المفتاح أمنياً / License flagged"
            "COMMISSION_PAYMENT_REQUIRED" -> "يرجى سداد المستحقات لتفعيل الخدمة / Payment required"
            "CLONER_DEVICE_LIMIT_REACHED" -> "تم الوصول للحد الأقصى لأجهزة الأندرويد لهذا المفتاح ($fallback)"
            "RATE_LIMITED" -> "محاولات كثيرة جداً — انتظر قليلاً ثم أعد المحاولة"
            else -> fallback
        }
    }

    private fun postJson(urlStr: String, body: JSONObject): JSONObject? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12_000
                readTimeout = 15_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "EPlusCloner/2.0.0")
            }
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use {
                it.write(body.toString())
                it.flush()
            }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            val text = BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }
            JSONObject(text)
        } catch (_: Throwable) {
            null
        }
    }

    fun verifyExternalRsaSignature(data: String, sigB64: String): Boolean {
        return verifyRsaSignature(data, sigB64)
    }

    private fun verifyRsaSignature(data: String, sigB64: String): Boolean {
        return try {
            if (sigB64.isEmpty()) return false
            val pubBytes = Base64.decode(RSA_PUBLIC_KEY_B64, Base64.DEFAULT)
            val keySpec = X509EncodedKeySpec(pubBytes)
            val pubKey: PublicKey = KeyFactory.getInstance("RSA").generatePublic(keySpec)
            val verifier = Signature.getInstance("SHA256withRSA")
            verifier.initVerify(pubKey)
            verifier.update(data.toByteArray(StandardCharsets.UTF_8))
            verifier.verify(Base64.decode(sigB64, Base64.DEFAULT))
        } catch (_: Throwable) {
            false
        }
    }

    private fun generateNonce(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
