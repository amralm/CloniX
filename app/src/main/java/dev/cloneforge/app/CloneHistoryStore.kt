package dev.cloneforge.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistent SSOT record of produced clones:
 *  - originalPackage, clonePackage, cloneLabel, apkPath
 *  - boundEmail (1-to-1 bound E-Plus Bot subscriber account email)
 *  - batchNumber (batch index matching E-Plus Bot)
 *  - deviceModelSummary (spoofed device identity summary, e.g. "Google Pixel 8a · Android 15")
 *  - isQuarantined (true when background execution is locked / frozen)
 */
class CloneHistoryStore(context: Context) {

    data class CloneEntry(
        val originalPackage: String,
        val clonePackage: String,
        val cloneLabel: String,
        val apkPath: String = "",
        val boundEmail: String = "",
        val batchNumber: Int = 0,
        val deviceModelSummary: String = "",
        val isQuarantined: Boolean = false
    )

    private val prefs = context.applicationContext.getSharedPreferences(
        context.packageName + "-prefs",
        Context.MODE_PRIVATE
    )

    /**
     * Adds or updates a clone in history while preserving existing metadata unless overridden.
     * Enforces strict 1-to-1 email uniqueness across clones of the same original package.
     */
    fun addClone(
        originalPackage: String,
        clonePackage: String,
        cloneLabel: String,
        apkPath: String = "",
        boundEmail: String? = null,
        batchNumber: Int? = null,
        deviceModelSummary: String? = null,
        isQuarantined: Boolean? = null
    ) = synchronized(storeLock) {
        if (originalPackage.isBlank() || clonePackage.isBlank()) return
        val currentAll = decode(prefs.getString(KEY_CLONES, null))
        val prev = currentAll.firstOrNull { it.clonePackage == clonePackage }
        val normalizedEmail = (boundEmail ?: prev?.boundEmail.orEmpty()).trim().lowercase()

        val remaining = currentAll
            .filterNot { it.clonePackage == clonePackage }
            .map { other ->
                if (normalizedEmail.isNotEmpty() &&
                    other.originalPackage == originalPackage &&
                    other.boundEmail.equals(normalizedEmail, ignoreCase = true)
                ) {
                    other.copy(boundEmail = "", batchNumber = 0)
                } else {
                    other
                }
            }

        val updated = CloneEntry(
            originalPackage = originalPackage,
            clonePackage = clonePackage,
            cloneLabel = cloneLabel,
            apkPath = apkPath.ifBlank { prev?.apkPath.orEmpty() },
            boundEmail = normalizedEmail,
            batchNumber = batchNumber ?: (prev?.batchNumber ?: 0),
            deviceModelSummary = deviceModelSummary ?: prev?.deviceModelSummary.orEmpty(),
            isQuarantined = isQuarantined ?: (prev?.isQuarantined ?: false)
        )
        val list = ArrayList<CloneEntry>(remaining.size + 1)
        list.add(updated)
        list.addAll(remaining)
        persist(list.take(MAX_ENTRIES))
    }

    fun updateCloneMetadata(
        clonePackage: String,
        boundEmail: String? = null,
        batchNumber: Int? = null,
        deviceModelSummary: String? = null,
        isQuarantined: Boolean? = null
    ) = synchronized(storeLock) {
        if (clonePackage.isBlank()) return
        val all = decode(prefs.getString(KEY_CLONES, null))
        val target = all.firstOrNull { it.clonePackage == clonePackage } ?: return
        val nextEmail = (boundEmail ?: target.boundEmail).trim().lowercase()
        val nextList = all.map { entry ->
            when {
                entry.clonePackage == clonePackage -> entry.copy(
                    boundEmail = nextEmail,
                    batchNumber = if (boundEmail != null && nextEmail.isEmpty()) 0 else (batchNumber ?: entry.batchNumber),
                    deviceModelSummary = deviceModelSummary ?: entry.deviceModelSummary,
                    isQuarantined = isQuarantined ?: entry.isQuarantined
                )
                nextEmail.isNotEmpty() &&
                    entry.originalPackage == target.originalPackage &&
                    entry.boundEmail.equals(nextEmail, ignoreCase = true) -> entry.copy(
                    boundEmail = "",
                    batchNumber = 0
                )
                else -> entry
            }
        }
        persist(nextList)
    }

    fun removeClone(clonePackage: String) = synchronized(storeLock) {
        if (clonePackage.isBlank()) return
        val existing = decode(prefs.getString(KEY_CLONES, null)).filterNot { it.clonePackage == clonePackage }
        persist(existing)
    }

    fun clones(): List<CloneEntry> = synchronized(storeLock) {
        decode(prefs.getString(KEY_CLONES, null))
    }

    fun clonesOf(originalPackage: String): List<CloneEntry> =
        clones().filter { it.originalPackage == originalPackage }

    fun findByClonePackage(clonePackage: String): CloneEntry? =
        clones().firstOrNull { it.clonePackage == clonePackage }

    fun findByEmail(email: String, originalPackage: String? = null): CloneEntry? {
        val norm = email.trim().lowercase()
        if (norm.isEmpty()) return null
        return clones().firstOrNull {
            it.boundEmail.equals(norm, ignoreCase = true) &&
                (originalPackage == null || it.originalPackage == originalPackage)
        }
    }

    private fun persist(entries: List<CloneEntry>) {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(
                JSONObject()
                    .put(KEY_ORIG, e.originalPackage)
                    .put(KEY_PKG, e.clonePackage)
                    .put(KEY_LABEL, e.cloneLabel)
                    .put(KEY_APK_PATH, e.apkPath)
                    .put(KEY_EMAIL, e.boundEmail)
                    .put(KEY_BATCH, e.batchNumber)
                    .put(KEY_DEVICE_SUMMARY, e.deviceModelSummary)
                    .put(KEY_QUARANTINED, e.isQuarantined)
            )
        }
        prefs.edit().putString(KEY_CLONES, arr.toString()).apply()
    }

    private fun decode(raw: String?): List<CloneEntry> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<CloneEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val orig = obj.optString(KEY_ORIG)
                val pkg = obj.optString(KEY_PKG)
                if (orig.isBlank() || pkg.isBlank()) continue
                out += CloneEntry(
                    originalPackage = orig,
                    clonePackage = pkg,
                    cloneLabel = obj.optString(KEY_LABEL),
                    apkPath = obj.optString(KEY_APK_PATH, ""),
                    boundEmail = obj.optString(KEY_EMAIL, "").trim().lowercase(),
                    batchNumber = obj.optInt(KEY_BATCH, 0),
                    deviceModelSummary = obj.optString(KEY_DEVICE_SUMMARY, ""),
                    isQuarantined = obj.optBoolean(KEY_QUARANTINED, false)
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private companion object {
        val storeLock = Any()
        const val KEY_CLONES = "clones"
        const val KEY_ORIG = "orig"
        const val KEY_PKG = "pkg"
        const val KEY_LABEL = "label"
        const val KEY_APK_PATH = "apk_path"
        const val KEY_EMAIL = "bound_email"
        const val KEY_BATCH = "batch_num"
        const val KEY_DEVICE_SUMMARY = "device_summary"
        const val KEY_QUARANTINED = "quarantined"
        const val MAX_ENTRIES = 1024
    }
}
