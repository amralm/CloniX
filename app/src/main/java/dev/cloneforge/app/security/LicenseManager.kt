package dev.cloneforge.app.security

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.SystemClock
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
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Locale
import java.util.TimeZone

/**
 * Server-Side License Authority & Monotonic Capability Lease Verifier for E-Plus Cloner.
 * Enforces live server verification on every cold start and periodic heartbeat — zero lifetime/offline bypass.
 */
object LicenseManager {

    private const val SERVER_URL = "https://rewards-admin-panel-production.onrender.com"
    private const val PREFS_NAME = "eplus_cloner_license_v1"
    private const val KEY_LICENSE = "license_key"
    private const val KEY_PLAN = "plan"
    private const val KEY_CUSTOMER = "customer_name"
    private const val KEY_SUB_EXPIRY_ISO = "sub_expiry_iso"
    private const val KEY_REMEMBER = "remember_key"

    /** 12-minute monotonic capability lease matching E-Plus Bot. */
    private const val LEASE_TTL_MS = 12 * 60 * 1000L

    @Volatile
    private var sessionActivated: Boolean = false

    @Volatile
    private var sessionLicenseKey: String = ""

    @Volatile
    private var sessionPlan: String = ""

    @Volatile
    private var sessionCustomerName: String = ""

    @Volatile
    private var sessionSubscriptionExpiresAtIso: String = ""

    @Volatile
    private var sessionSubscriptionExpiresAtMs: Long = 0L

    @Volatile
    private var trustedServerNowAtVerifyMs: Long = 0L

    @Volatile
    private var verifiedAtElapsedMs: Long = 0L

    @Volatile
    private var leaseExpiresAtElapsedMs: Long = 0L

    @Volatile
    private var sessionUsedDevices: Int = 1

    @Volatile
    private var sessionMaxDevices: Int = 2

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

    enum class RevalidateStatus { VALID, DENIED, NETWORK_ERROR }

    data class RevalidateResult(
        val status: RevalidateStatus,
        val message: String = ""
    )

    data class SessionSummary(
        val maskedKey: String,
        val planDisplay: String,
        val expiryDisplay: String,
        val lastSyncSecondsAgo: Long
    )

    data class ActivationResult(
        val ok: Boolean,
        val plan: String = "",
        val customerName: String = "",
        val usedDevices: Int = 0,
        val maxDevices: Int = 2,
        val errorMessage: String = "",
        val isNetworkError: Boolean = false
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

    /**
     * Checks whether the current process holds an active, un-expired monotonic capability lease.
     * Cold starts ALWAYS return false so every app launch verifies live with the server.
     */
    fun hasActiveInMemoryLease(): Boolean {
        if (!sessionActivated || sessionLicenseKey.isEmpty()) return false
        val nowElapsed = SystemClock.elapsedRealtime()
        if (verifiedAtElapsedMs <= 0L || nowElapsed >= leaseExpiresAtElapsedMs) {
            invalidateActiveLease()
            return false
        }
        val estimatedServerNowMs = if (trustedServerNowAtVerifyMs > 0L) {
            trustedServerNowAtVerifyMs + (nowElapsed - verifiedAtElapsedMs).coerceAtLeast(0L)
        } else {
            System.currentTimeMillis()
        }
        if (sessionSubscriptionExpiresAtMs > 0L && estimatedServerNowMs >= sessionSubscriptionExpiresAtMs) {
            invalidateActiveLease()
            return false
        }
        return true
    }

    /** Alias kept for compatibility — never trusts stale offline prefs across cold launches. */
    fun hasValidLocalLease(@Suppress("UNUSED_PARAMETER") context: Context): Boolean {
        return hasActiveInMemoryLease()
    }

    fun needsBackgroundRevalidation(minIntervalMs: Long = 60_000L): Boolean {
        if (!sessionActivated || verifiedAtElapsedMs <= 0L) return true
        return (SystemClock.elapsedRealtime() - verifiedAtElapsedMs) >= minIntervalMs
    }

    /** Clears only the active in-memory lease, preserving saved key text if Remember Key is enabled. */
    fun invalidateActiveLease() {
        sessionActivated = false
        verifiedAtElapsedMs = 0L
        leaseExpiresAtElapsedMs = 0L
    }

    /** Full logout: clears active in-memory lease AND removes stored key from SharedPreferences. */
    fun logout(context: Context) {
        invalidateActiveLease()
        sessionLicenseKey = ""
        sessionPlan = ""
        sessionCustomerName = ""
        sessionSubscriptionExpiresAtIso = ""
        sessionSubscriptionExpiresAtMs = 0L
        trustedServerNowAtVerifyMs = 0L
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_LICENSE)
            .remove(KEY_PLAN)
            .remove(KEY_CUSTOMER)
            .remove(KEY_SUB_EXPIRY_ISO)
            .apply()
    }

    fun clearSession(context: Context) {
        logout(context)
    }

    fun getSessionSummary(context: Context): SessionSummary {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawKey = getStoredLicenseKey(context)
        val masked = maskKey(rawKey)
        val rawPlan = sessionPlan.ifEmpty { prefs.getString(KEY_PLAN, "standard").orEmpty() }
            .ifEmpty { "standard" }
        val planDisplay = rawPlan.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
        }
        val iso = sessionSubscriptionExpiresAtIso.ifEmpty {
            prefs.getString(KEY_SUB_EXPIRY_ISO, "").orEmpty()
        }
        val expiryDisplay = formatExpiryArabic(iso)
        val lastSyncSec = if (verifiedAtElapsedMs > 0L) {
            ((SystemClock.elapsedRealtime() - verifiedAtElapsedMs) / 1000L).coerceAtLeast(0L)
        } else 0L
        return SessionSummary(
            maskedKey = masked,
            planDisplay = planDisplay,
            expiryDisplay = expiryDisplay,
            lastSyncSecondsAgo = lastSyncSec
        )
    }

    fun activate(context: Context, rawKey: String, rememberKey: Boolean = true): ActivationResult {
        val licenseKey = rawKey.trim().uppercase(Locale.US)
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

        // Live server fallback: /api/license/verify (VERIFY_V2 signed verification without consuming PC seats)
        return verifyViaLiveServerV2(context, licenseKey, deviceId, rememberKey)
    }

    fun revalidateLive(context: Context): RevalidateResult {
        val key = getStoredLicenseKey(context)
        if (key.isEmpty()) {
            invalidateActiveLease()
            return RevalidateResult(RevalidateStatus.DENIED, "يرجى إدخال مفتاح التفعيل")
        }
        val res = activate(context, key, isRememberKeyEnabled(context))
        return when {
            res.ok -> RevalidateResult(RevalidateStatus.VALID)
            res.isNetworkError -> RevalidateResult(RevalidateStatus.NETWORK_ERROR, res.errorMessage)
            else -> {
                invalidateActiveLease()
                RevalidateResult(RevalidateStatus.DENIED, res.errorMessage)
            }
        }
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
        val subExpiryIso = lease.optString("licenseExpiresAt", "")
            .let { if (it.equals("null", ignoreCase = true)) "" else it }
        val usedDevices = lease.optInt("usedDevices", 1)
        val maxDevices = lease.optInt("maxDevices", 2)

        if (rNonce != nonce || rDevice != deviceId) {
            return ActivationResult(ok = false, errorMessage = "عدم تطابق بيانات الجلسة")
        }

        val canonical = "CLONER_LEASE_V1|$rKey|$rDevice|$plan|$rNonce|$issuedAt|$expiresAt"
        if (!verifyRsaSignature(canonical, sig)) {
            return ActivationResult(ok = false, errorMessage = "فشل التحقق الرقمي من استجابة السيرفر")
        }

        val subExpiryMs = parseExpiryMs(subExpiryIso)
        val nowRef = if (issuedAt > 0L) issuedAt else System.currentTimeMillis()
        if (subExpiryMs > 0L && nowRef >= subExpiryMs) {
            return ActivationResult(ok = false, errorMessage = mapServerError("LICENSE_EXPIRED", ""))
        }

        persistActiveSession(
            context = context,
            key = rKey,
            plan = plan,
            customerName = customerName,
            subExpiryIso = subExpiryIso,
            subExpiryMs = subExpiryMs,
            trustedServerNowMs = issuedAt,
            usedDevices = usedDevices,
            maxDevices = maxDevices,
            rememberKey = rememberKey
        )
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
            ?: return ActivationResult(
                ok = false,
                errorMessage = "تعذر الاتصال بسيرفر التراخيص — تأكد من الإنترنت",
                isNetworkError = true
            )

        val code = resp.optString("code", "ERROR")
        val rKey = resp.optString("licenseKey", licenseKey)
        val matchedMachine = resp.optString("matchedMachine", deviceId)
        val rNonce = resp.optString("nonce", "")
        val issuedAt = resp.optString("issuedAt", "")
        val trustedNow = resp.optLong("trustedServerNowMs", 0L)
        val validFlag = resp.optBoolean("valid", false)
        val plan = resp.optString("plan", "")
        val expiresAtStr = resp.optString("expiresAt", "")
            .let { if (it.equals("null", ignoreCase = true)) "" else it }
        val expiryFallbackStr = resp.optString("expiry", "")
            .let { if (it.equals("null", ignoreCase = true)) "" else it }
        val effectiveSubExpiryIso = expiresAtStr.ifEmpty { expiryFallbackStr }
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

        val subExpiryMs = parseExpiryMs(effectiveSubExpiryIso)
        val nowRef = if (trustedNow > 0L) trustedNow else System.currentTimeMillis()
        if (subExpiryMs > 0L && nowRef >= subExpiryMs) {
            return ActivationResult(ok = false, errorMessage = mapServerError("LICENSE_EXPIRED", ""))
        }

        persistActiveSession(
            context = context,
            key = rKey,
            plan = plan.ifEmpty { "standard" },
            customerName = "",
            subExpiryIso = effectiveSubExpiryIso,
            subExpiryMs = subExpiryMs,
            trustedServerNowMs = trustedNow,
            usedDevices = 1,
            maxDevices = 2,
            rememberKey = rememberKey
        )
        return ActivationResult(
            ok = true,
            plan = plan.ifEmpty { "standard" },
            usedDevices = 1,
            maxDevices = 2
        )
    }

    private fun persistActiveSession(
        context: Context,
        key: String,
        plan: String,
        customerName: String,
        subExpiryIso: String,
        subExpiryMs: Long,
        trustedServerNowMs: Long,
        usedDevices: Int,
        maxDevices: Int,
        rememberKey: Boolean
    ) {
        val nowElapsed = SystemClock.elapsedRealtime()
        sessionActivated = true
        sessionLicenseKey = key
        sessionPlan = plan
        sessionCustomerName = customerName
        sessionSubscriptionExpiresAtIso = subExpiryIso
        sessionSubscriptionExpiresAtMs = subExpiryMs
        trustedServerNowAtVerifyMs = trustedServerNowMs
        verifiedAtElapsedMs = nowElapsed
        leaseExpiresAtElapsedMs = nowElapsed + LEASE_TTL_MS
        sessionUsedDevices = usedDevices
        sessionMaxDevices = maxDevices

        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        if (rememberKey) {
            editor
                .putBoolean(KEY_REMEMBER, true)
                .putString(KEY_LICENSE, key)
                .putString(KEY_PLAN, plan)
                .putString(KEY_CUSTOMER, customerName)
                .putString(KEY_SUB_EXPIRY_ISO, subExpiryIso)
        } else {
            editor
                .putBoolean(KEY_REMEMBER, false)
                .remove(KEY_LICENSE)
                .remove(KEY_PLAN)
                .remove(KEY_CUSTOMER)
                .remove(KEY_SUB_EXPIRY_ISO)
        }
        editor.apply()
    }

    fun requestForgeTicket(context: Context, targetPackage: String, cloneCount: Int): ForgeTicketResult {
        val licenseKey = getStoredLicenseKey(context)
        if (licenseKey.isEmpty() || !hasActiveInMemoryLease()) {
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
                if (code == "LICENSE_REVOKED" || code == "TAMPER_FLAGGED" || code == "LICENSE_EXPIRED" || code == "INVALID_KEY" || code == "COMMISSION_PAYMENT_REQUIRED") {
                    invalidateActiveLease()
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

        // Live server fallback: re-verify live key status via /api/license/verify before allowing forge
        val liveCheck = verifyViaLiveServerV2(context, licenseKey, deviceId, isRememberKeyEnabled(context))
        if (!liveCheck.ok) {
            if (!liveCheck.isNetworkError) {
                invalidateActiveLease()
            }
            return ForgeTicketResult(ok = false, errorMessage = liveCheck.errorMessage)
        }
        return ForgeTicketResult(ok = true, profilesJson = emptyList())
    }

    /**
     * Builds an obfuscated binding token embedded inside cloned APKs so each clone
     * stays tied to the active E-Plus Bot subscription without exposing the raw key in plaintext.
     */
    fun buildCloneBindingToken(context: Context, origPkg: String, cloneSuffix: String): String {
        val key = getStoredLicenseKey(context)
        if (key.isEmpty()) return ""
        val hostDeviceId = getDeviceId(context)
        val plain = "$key|$hostDeviceId".toByteArray(StandardCharsets.UTF_8)
        val seed = "EPlusBindV1|$origPkg|$cloneSuffix"
        val out = ByteArray(plain.size)
        var counter = 0
        var offset = 0
        while (offset < plain.size) {
            val block = MessageDigest.getInstance("SHA-256")
                .digest("$seed|$counter".toByteArray(StandardCharsets.UTF_8))
            val take = minOf(block.size, plain.size - offset)
            for (i in 0 until take) {
                out[offset + i] = (plain[offset + i].toInt() xor block[i].toInt()).toByte()
            }
            offset += take
            counter++
        }
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun maskKey(raw: String): String {
        val clean = raw.trim()
        if (clean.length <= 8) return clean.ifEmpty { "غير مفعل" }
        val head = clean.take(5)
        val tail = clean.takeLast(5)
        return "$head-•••••-$tail"
    }

    private fun formatExpiryArabic(iso: String): String {
        val clean = iso.trim()
        if (clean.isEmpty()) return "مرتبط باشتراك E-Plus Bot"
        val datePart = if (clean.length >= 10 && clean[4] == '-' && clean[7] == '-') {
            clean.substring(0, 10)
        } else {
            clean
        }
        return "صالح حتى $datePart"
    }

    private fun parseExpiryMs(raw: String): Long {
        val s = raw.trim()
        if (s.isEmpty() || s.equals("null", ignoreCase = true)) return 0L
        s.toLongOrNull()?.let { num ->
            return if (num in 1..9_999_999_999L) num * 1000L else num
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { return Instant.parse(s).toEpochMilli() }
        }
        val patterns = arrayOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd"
        )
        for (pat in patterns) {
            val parsed = runCatching {
                val sdf = SimpleDateFormat(pat, Locale.US)
                sdf.timeZone = TimeZone.getTimeZone("UTC")
                val dt = sdf.parse(s) ?: return@runCatching 0L
                if (pat == "yyyy-MM-dd") dt.time + 86_399_000L else dt.time
            }.getOrDefault(0L)
            if (parsed > 0L) return parsed
        }
        return 0L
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
        val payloadStr = body.toString()
        for (attempt in 0..1) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "EPlusCloner/2.3.1")
                }
                OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use {
                    it.write(payloadStr)
                    it.flush()
                }
                val code = conn.responseCode
                if (code in listOf(502, 503, 504) && attempt == 0) {
                    runCatching { Thread.sleep(1_200L) }
                    continue
                }
                val stream = (if (code in 200..299) conn.inputStream else conn.errorStream) ?: return null
                val text = BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }.trim()
                if (!text.startsWith("{")) return null
                return JSONObject(text)
            } catch (_: Throwable) {
                if (attempt == 0) {
                    runCatching { Thread.sleep(800L) }
                }
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
        return null
    }

    fun verifyExternalRsaSignature(data: String, sigB64: String): Boolean {
        return verifyRsaSignature(data, sigB64)
    }

    data class CloudAccountsResponse(
        val ok: Boolean,
        val accountsVersion: Int = 0,
        val accountsJson: String = "[]",
        val bindingsJson: String = "[]",
        val errorMessage: String = ""
    )

    fun fetchCloudAccounts(context: Context): CloudAccountsResponse {
        val licenseKey = getStoredLicenseKey(context)
        if (licenseKey.isEmpty() || !hasActiveInMemoryLease()) {
            return CloudAccountsResponse(ok = false, errorMessage = "يرجى تفعيل التطبيق أولاً")
        }
        val deviceId = getDeviceId(context)
        val nonce = generateNonce()
        val payload = JSONObject().apply {
            put("licenseKey", licenseKey)
            put("deviceId", deviceId)
            put("nonce", nonce)
        }
        val resp = postJson("$SERVER_URL/api/cloner/accounts", payload)
            ?: return CloudAccountsResponse(ok = false, errorMessage = "UNAVAILABLE")

        if (!resp.optBoolean("ok", false)) {
            val code = resp.optString("code", "ERROR")
            return CloudAccountsResponse(ok = false, errorMessage = mapServerError(code, resp.optString("error", "")))
        }

        val rKey = resp.optString("licenseKey", "")
        val rDevice = resp.optString("deviceId", "")
        val rNonce = resp.optString("nonce", "")
        val ver = resp.optInt("accountsVersion", 0)
        val issuedAt = resp.optLong("issuedAt", 0L)
        val accountsHash = resp.optString("accountsHash", "")
        val sig = resp.optString("signature", "")
        val arr = resp.optJSONArray("accounts") ?: org.json.JSONArray()
        val bindingsArr = resp.optJSONArray("bindings") ?: org.json.JSONArray()

        if (rNonce != nonce || rDevice != deviceId) {
            return CloudAccountsResponse(ok = false, errorMessage = "عدم تطابق بيانات المزامنة")
        }
        val computedHash = sha256Hex(arr.toString())
        if (!computedHash.equals(accountsHash, ignoreCase = true)) {
            return CloudAccountsResponse(ok = false, errorMessage = "فشل فحص سلامة قائمة الحسابات")
        }
        val canonical = "CLONER_ACCOUNTS_V1|$rKey|$rDevice|$ver|$rNonce|$issuedAt|$accountsHash"
        if (!verifyRsaSignature(canonical, sig)) {
            return CloudAccountsResponse(ok = false, errorMessage = "توقيع قائمة الحسابات غير موثق")
        }
        return CloudAccountsResponse(
            ok = true,
            accountsVersion = ver,
            accountsJson = arr.toString(),
            bindingsJson = bindingsArr.toString()
        )
    }

    fun pushCloudBindings(context: Context, bindingsArr: org.json.JSONArray): Boolean {
        val licenseKey = getStoredLicenseKey(context)
        if (licenseKey.isEmpty() || !hasActiveInMemoryLease()) return false
        val deviceId = getDeviceId(context)
        val nonce = generateNonce()
        val payload = JSONObject().apply {
            put("licenseKey", licenseKey)
            put("deviceId", deviceId)
            put("nonce", nonce)
            put("bindings", bindingsArr)
        }
        val resp = postJson("$SERVER_URL/api/cloner/bindings", payload) ?: return false
        if (!resp.optBoolean("ok", false)) return false
        val rKey = resp.optString("licenseKey", "")
        val rDevice = resp.optString("deviceId", "")
        val rNonce = resp.optString("nonce", "")
        val issuedAt = resp.optLong("issuedAt", 0L)
        val bindingsHash = resp.optString("bindingsHash", "")
        val sig = resp.optString("signature", "")
        if (rNonce != nonce || rDevice != deviceId) return false
        val canonical = "CLONER_BINDINGS_V1|$rKey|$rDevice|$rNonce|$issuedAt|$bindingsHash"
        return verifyRsaSignature(canonical, sig)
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
