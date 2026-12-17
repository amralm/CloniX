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
 * Primary: /api/cloner/activate & /api/cloner/forge-ticket (CLONER_LEASE_V1 / CLONER_FORGE_V1).
 * Live Compatible Fallback: /api/license/verify (VERIFY_V2 RSA-4096 signed verification without consuming PC seats).
 */
object LicenseManager {

    private const val SERVER_URL = "https://rewards-admin-panel-production.onrender.com"
    private const val PREFS_NAME = "eplus_cloner_license_v1"
    private const val KEY_LICENSE = "license_key"
    private const val KEY_PLAN = "plan"
    private const val KEY_CUSTOMER = "customer_name"
    private const val KEY_EXPIRES_AT = "lease_expires_at"
    private const val KEY_CANONICAL = "lease_canonical"
    private const val KEY_SIG = "lease_sig"
    private const val KEY_USED_DEVICES = "used_devices"
    private const val KEY_MAX_DEVICES = "max_devices"
    private const val KEY_REMEMBER = "remember_key"
    private const val LEASE_TTL_MS = 15 * 60 * 1000L

    @Volatile
    private var sessionActivated: Boolean = false

    @Volatile
    private var sessionLicenseKey: String = ""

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

    fun isRememberKeyEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_REMEMBER, true)
    }

    fun getStoredLicenseKey(context: Context): String {
        if (sessionLicenseKey.isNotEmpty()) return sessionLicenseKey
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LICENSE, "").orEmpty().trim()
    }

    fun hasValidLocalLease(context: Context): Boolean {
        if (sessionActivated && sessionLicenseKey.isNotEmpty()) {
            return true
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val key = prefs.getString(KEY_LICENSE, "").orEmpty()
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L)
        val canonical = prefs.getString(KEY_CANONICAL, "").orEmpty()
        val sig = prefs.getString(KEY_SIG, "").orEmpty()
        if (key.isEmpty() || canonical.isEmpty() || sig.isEmpty() || expiresAt <= System.currentTimeMillis()) {
            return false
        }
        val deviceId = getDeviceId(context)
        if (!canonical.contains("|$key|") || !canonical.contains("|$deviceId|")) {
            return false
        }
        return verifyRsaSignature(canonical, sig)
    }

    fun clearSession(context: Context) {
        sessionActivated = false
        sessionLicenseKey = ""
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun activate(context: Context, rawKey: String, rememberKey: Boolean = true): ActivationResult {
        val licenseKey = rawKey.trim().uppercase()
        if (licenseKey.length < 8) {
            return ActivationResult(ok = false, errorMessage = "صيغة مفتاح التفعيل غير صحيحة")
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
        if (resp != null) {
            return parseDedicatedActivateResponse(context, resp, deviceId, nonce, rememberKey)
        }

        // Live server fallback: /api/license/verify (RSA-4096 VERIFY_V2 signed, zero PC seat consumption)
        return verifyViaLiveServerV2(context, licenseKey, deviceId, rememberKey)
    }

    private fun parseDedicatedActivateResponse(
        context: Context,
        resp: JSONObject,
        deviceId: String,
        nonce: String,
        rememberKey: Boolean
    ): ActivationResult {
        if (!resp.optBoolean("ok", false)) {
            val code = resp.optString("code", "ERROR")
            val err = resp.optString("error", "Activation failed ($code)")
            return ActivationResult(ok = false, errorMessage = mapServerError(code, err))
        }

        val lease = resp.optJSONObject("lease")
            ?: return ActivationResult(ok = false, errorMessage = "استجابة غير صالحة من السيرفر")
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
            return ActivationResult(ok = false, errorMessage = "عدم تطابق بيانات الجلسة")
        }

        val canonical = "CLONER_LEASE_V1|$rKey|$rDevice|$plan|$rNonce|$issuedAt|$expiresAt"
        if (!verifyRsaSignature(canonical, sig)) {
            return ActivationResult(ok = false, errorMessage = "فشل التحقق الرقمي من استجابة السيرفر")
        }

        persistLease(context, rKey, plan, customerName, expiresAt, canonical, sig, usedDevices, maxDevices, rememberKey)
        return ActivationResult(
            ok = true,
            plan = plan,
            customerName = customerName,
            usedDevices = usedDevices,
            maxDevices = maxDevices
        )
    }

    private fun verifyViaLiveServerV2(
        context: Context,
        licenseKey: String,
        deviceId: String,
        rememberKey: Boolean
    ): ActivationResult {
        val nonce = generateNonce()
        val payload = JSONObject().apply {
            put("key", licenseKey)
            put("machine", deviceId)
            put("nonce", nonce)
        }
        val resp = postJson("$SERVER_URL/api/license/verify", payload)
            ?: return ActivationResult(ok = false, errorMessage = "تعذر الاتصال بسيرفر التراخيص — تأكد من الإنترنت")

        val code = resp.optString("code", "ERROR")
        val rKey = resp.optString("licenseKey", licenseKey)
        val matchedMachine = resp.optString("matchedMachine", deviceId)
        val rNonce = resp.optString("nonce", "")
        val issuedAt = resp.optString("issuedAt", "")
        val trustedNow = resp.optLong("trustedServerNowMs", 0L)
        val validFlag = resp.optBoolean("valid", false)
        val plan = resp.optString("plan", "")
        val expiresAtStr = resp.optString("expiresAt", "")
        val allowEdit = resp.optBoolean("allowEditAccounts", false)
        val accountsVer = resp.optInt("accountsVersion", 0)
        val minAllowedVer = resp.optString("minAllowedVersion", "")
        val sessionEpoch = resp.optInt("sessionEpoch", 0)
        val tamperFlagged = resp.optBoolean("tamperFlagged", false)
        val verifySigV2 = resp.optString("verifySigV2", "")
        val legacySig = resp.optString("sig", "")

        if (rNonce != nonce || matchedMachine != deviceId) {
            return ActivationResult(ok = false, errorMessage = "عدم تطابق التحقق مع السيرفر")
        }

        val canonicalV2 = listOf(
            "VERIFY_V2",
            rKey,
            matchedMachine,
            rNonce,
            issuedAt,
            trustedNow.toString(),
            if (validFlag) "true" else "false",
            code,
            plan,
            expiresAtStr,
            if (allowEdit) "true" else "false",
            accountsVer.coerceAtLeast(0).toString(),
            minAllowedVer,
            sessionEpoch.coerceAtLeast(0).toString(),
            if (tamperFlagged) "true" else "false"
        ).joinToString("|")

        val sigValid = if (verifySigV2.isNotEmpty()) {
            verifyRsaSignature(canonicalV2, verifySigV2)
        } else {
            val updateReq = resp.optBoolean("updateRequired", false)
            val reason = resp.optString("reason", "")
            val legacyCanonical = "$validFlag|$updateReq|$reason|$rKey|$deviceId"
            verifyRsaSignature(legacyCanonical, legacySig)
        }

        if (!sigValid) {
            return ActivationResult(ok = false, errorMessage = "استجابة السيرفر غير موثقة")
        }

        if (tamperFlagged) {
            return ActivationResult(ok = false, errorMessage = mapServerError("TAMPER_FLAGGED", ""))
        }

        val eligible = validFlag || code == "OK" || code == "MACHINE_NOT_ACTIVATED" || code == "MACHINE_LIMIT_EXCEEDED"
        if (!eligible) {
            val reason = resp.optString("reason", "رفض التفعيل ($code)")
            return ActivationResult(ok = false, errorMessage = mapServerError(code, reason))
        }

        val chosenCanonical = if (verifySigV2.isNotEmpty()) canonicalV2 else {
            "${validFlag}|${resp.optBoolean("updateRequired", false)}|${resp.optString("reason", "")}|$rKey|$deviceId"
        }
        val chosenSig = if (verifySigV2.isNotEmpty()) verifySigV2 else legacySig
        val leaseExpiry = System.currentTimeMillis() + LEASE_TTL_MS

        persistLease(context, rKey, plan.ifEmpty { "standard" }, "", leaseExpiry, chosenCanonical, chosenSig, 1, 2, rememberKey)
        return ActivationResult(ok = true, plan = plan.ifEmpty { "standard" }, usedDevices = 1, maxDevices = 2)
    }

    private fun persistLease(
        context: Context,
        key: String,
        plan: String,
        customerName: String,
        expiresAt: Long,
        canonical: String,
        sig: String,
        usedDevices: Int,
        maxDevices: Int,
        rememberKey: Boolean
    ) {
        sessionActivated = true
        sessionLicenseKey = key
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        if (rememberKey) {
            editor
                .putBoolean(KEY_REMEMBER, true)
                .putString(KEY_LICENSE, key)
                .putString(KEY_PLAN, plan)
                .putString(KEY_CUSTOMER, customerName)
                .putLong(KEY_EXPIRES_AT, expiresAt)
                .putString(KEY_CANONICAL, canonical)
                .putString(KEY_SIG, sig)
                .putInt(KEY_USED_DEVICES, usedDevices)
                .putInt(KEY_MAX_DEVICES, maxDevices)
        } else {
            editor.clear().putBoolean(KEY_REMEMBER, false)
        }
        editor.apply()
    }

    fun requestForgeTicket(context: Context, targetPackage: String, cloneCount: Int): ForgeTicketResult {
        val licenseKey = getStoredLicenseKey(context)
        if (licenseKey.isEmpty()) {
            return ForgeTicketResult(ok = false, errorMessage = "يرجى تفعيل التطبيق بمفتاح الاشتراك أولاً")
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
        if (resp != null) {
            if (!resp.optBoolean("ok", false)) {
                val code = resp.optString("code", "ERROR")
                val err = resp.optString("error", "Forge authorization denied ($code)")
                if (code == "LICENSE_REVOKED" || code == "TAMPER_FLAGGED" || code == "LICENSE_EXPIRED" || code == "INVALID_KEY") {
                    clearSession(context)
                }
                return ForgeTicketResult(ok = false, errorMessage = mapServerError(code, err))
            }

            val ticket = resp.optJSONObject("ticket")
                ?: return ForgeTicketResult(ok = false, errorMessage = "تذكرة استنساخ غير صالحة")
            val profilesArr = resp.optJSONArray("profiles")
                ?: return ForgeTicketResult(ok = false, errorMessage = "بيانات الهوية ناقصة")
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
                return ForgeTicketResult(ok = false, errorMessage = "عدم تطابق تذكرة الاستنساخ")
            }
            val computedHash = sha256Hex(profilesArr.toString())
            if (!computedHash.equals(profilesHash, ignoreCase = true)) {
                return ForgeTicketResult(ok = false, errorMessage = "فشل فحص سلامة الهوية")
            }

            val canonical = "CLONER_FORGE_V1|$rKey|$rDevice|$rPkg|$rCount|$rNonce|$issuedAt|$expiresAt|$profilesHash"
            if (!verifyRsaSignature(canonical, sig)) {
                return ForgeTicketResult(ok = false, errorMessage = "توقيع تذكرة الاستنساخ غير صالح")
            }

            val list = ArrayList<String>(profilesArr.length())
            for (i in 0 until profilesArr.length()) {
                val obj = profilesArr.optJSONObject(i) ?: continue
                list.add(obj.toString())
            }
            return ForgeTicketResult(ok = true, profilesJson = list)
        }

        // Live server fallback: re-verify live RSA-4096 key status via /api/license/verify before allowing forge
        val liveCheck = verifyViaLiveServerV2(context, licenseKey, deviceId, isRememberKeyEnabled(context))
        if (!liveCheck.ok) {
            clearSession(context)
            return ForgeTicketResult(ok = false, errorMessage = liveCheck.errorMessage)
        }
        return ForgeTicketResult(ok = true, profilesJson = emptyList())
    }

    private fun mapServerError(code: String, fallback: String): String {
        return when (code) {
            "INVALID_KEY", "LICENSE_INVALID", "KEY_REQUIRED" -> "مفتاح التفعيل غير صحيح"
            "LICENSE_REVOKED" -> "تم إيقاف هذا المفتاح من الإدارة"
            "LICENSE_EXPIRED" -> "انتهت صلاحية الاشتراك"
            "TAMPER_FLAGGED" -> "تم حظر المفتاح أمنياً"
            "MAINTENANCE" -> fallback.ifEmpty { "السيرفر في وضع الصيانة حالياً" }
            "COMMISSION_PAYMENT_REQUIRED" -> "يرجى سداد المستحقات لتفعيل الخدمة"
            "CLONER_DEVICE_LIMIT_REACHED" -> "تم الوصول للحد الأقصى لأجهزة الأندرويد لهذا المفتاح"
            "RATE_LIMITED" -> "محاولات كثيرة جداً — انتظر دقيقة ثم أعد المحاولة"
            else -> fallback.ifEmpty { "تعذر التفعيل ($code)" }
        }
    }

    private fun postJson(urlStr: String, body: JSONObject): JSONObject? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 20_000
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
            val text = BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }.trim()
            if (!text.startsWith("{")) return null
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
