package dev.cloneforge.patcher.pipeline

import android.content.Context
import android.os.Build
import android.util.Log
import dev.cloneforge.patcher.CfConstants
import dev.cloneforge.patcher.icon.IconPatcher
import dev.cloneforge.patcher.ingest.ApkIngestor
import dev.cloneforge.patcher.inject.PayloadInjector
import dev.cloneforge.patcher.installer.ClonePackageInstaller
import dev.cloneforge.patcher.manifest.ManifestAndArscMutator
import dev.cloneforge.patcher.sign.ApkAlignAndSignEngine
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Blocking result of a full clone build.
 */
data class CloneResult(
    val mutatedPackage: String?,
    val sessionId: Int,
    val success: Boolean,
    val message: String,
    val apkPath: String? = null,
    val adbStageDir: String? = null
)

/**
 * CloneForge builder pipeline orchestrator (spec 1.2, phases 1-6):
 *
 *  1. ingest        - spec 2 (ingestion, split resolution, signing block)
 *  2. mutate        - spec 3 (manifest + resources.arsc mutation of base & splits)
 *  3. payload       - spec 4/6.2/6.3 (dex, cloneforge assets, native libs)
 *  4. icon          - launcher hue shift (spec 1.2 phase 3)
 *  5. sign          - spec 7.2 (aligned V1/V2/V3 signing)
 *  6. install       - spec 7.3 (atomic multi-APK PackageInstaller session)
 *
 * The blocking API is called from the app layer on a background thread.
 */
class CloneForgePipeline(
    private val context: Context,
    private val onProgress: (percent: Int, message: String) -> Unit
) {

    companion object {
        private const val TAG = "CloneForgePipeline"

        private val ABI_PREFERENCE = CfConstants.PREFERRED_ABIS

        private const val PROGRESS_INGEST = 10
        private const val PROGRESS_MUTATE = 26
        private const val PROGRESS_ICON = 54
        private const val PROGRESS_PAYLOAD = 66
        private const val PROGRESS_SIGN = 82
        private const val PROGRESS_INSTALL = 94
        private const val PROGRESS_DONE = 100
    }

    /** Builds and installs a clone of [targetPackage]. Blocking call. */
    fun buildAndInstall(
        targetPackage: String,
        cloneIndex: Int,
        appLabel: String,
        hueShiftDeg: Float,
        silent: Boolean,
        badgeEnabled: Boolean = true,
        useRoot: Boolean = false,
        useShizuku: Boolean = false,
        compactStorage: Boolean = true,
        serverProfileJson: String? = null,
        leaseBindingToken: String? = null,
        adbStageOnly: Boolean = false
    ): CloneResult {
        val cloneSuffix = CfConstants.cloneSuffix(cloneIndex)
        val mutatedPackage = "$targetPackage.$cloneSuffix"
        var stagingDir: File? = null
        try {
            // ------------------------------------------------------------
            // Phase 1: Ingestion (spec 2)
            // ------------------------------------------------------------
            progress(PROGRESS_INGEST, "1/6 قراءة حزم التطبيق الأصلي وفحص ملفات التقسيم…")
            val bundle = ApkIngestor(context).ingestInstalledPackage(targetPackage, cloneIndex)
            stagingDir = bundle.stagingDir

            // Always include pristine original base.apk for com.microsoft.bing (or when compactStorage=false)
            // so native C++ integrity checks (libOneAuth / Bing) see the untampered V2/V3 signing block.
            val requiresOriginApk = !compactStorage || targetPackage.equals("com.microsoft.bing", ignoreCase = true)
            val originApkBin = File(stagingDir, "origin_apk.bin")
            if (requiresOriginApk) {
                bundle.baseApk.copyTo(originApkBin, overwrite = true)
            }

            // ------------------------------------------------------------
            // Phase 2: Manifest + resources.arsc mutation (spec 3)
            // ------------------------------------------------------------
            progress(PROGRESS_MUTATE, "2/6 عزل اسم الحزمة ومسارات البيانات والصلاحيات…")
            val mutator = ManifestAndArscMutator()
            val mutation = mutator.mutateBaseApk(
                baseApkFile = bundle.baseApk,
                origPkg = bundle.originalPackageName,
                clonePkg = mutatedPackage,
                cloneSuffix = cloneSuffix,
                customAppLabel = appLabel
            )
            val authorityMap = mutation.authorityMap.toMutableMap()
            val permissionMap = mutation.permissionMap.toMutableMap()
            val accountTypeMap = mutation.accountTypeMap.toMutableMap()

            // Splits are only touched at the manifest level; their ZIP entries
            // otherwise stay untouched.
            for (split in bundle.splitApks) {
                mutator.mutateSplitApk(
                    splitApkFile = split,
                    origPkg = bundle.originalPackageName,
                    clonePkg = mutatedPackage,
                    cloneSuffix = cloneSuffix,
                    authorityMap = authorityMap,
                    permissionMap = permissionMap,
                    accountTypeMap = accountTypeMap
                )
            }

            // ------------------------------------------------------------
            // Phase 3: Assemble payload directory (spec 4, 6.2)
            // ------------------------------------------------------------
            progress(40, "3/6 تجهيز محرك العزل وبصمة الجهاز المستقلة…")
            val payloadDir = File(stagingDir, "payload")
            val payloadDex = writeRuntimePayloadDex(payloadDir)
            val configJson = buildConfigJson(
                bundle.originalPackageName, mutatedPackage, cloneSuffix,
                mutation.originalApplicationClass, mutation.originalAppComponentFactory,
                authorityMap, permissionMap, accountTypeMap, payloadDir,
                leaseBindingToken
            )
            val originCert = File(payloadDir, "origin_cert.der")
            originCert.outputStream().use { output -> output.write(bundle.originalCertDer) }

            val allTargetApks = listOf(bundle.baseApk) + bundle.splitApks
            val nativeLibs = collectNativeLibs(payloadDir, allTargetApks)

            // ------------------------------------------------------------
            // Phase 4: Icon hue shift + payload injection (spec 4.1 / 6.2 / 7.1)
            // ------------------------------------------------------------
            progress(PROGRESS_ICON, "4/6 تخصيص لون ورقم الأيقونة المستقلة…")
            val effectiveHue = if (hueShiftDeg < 0f) {
                // Auto mode: rotate 120 degrees per clone instance.
                (cloneIndex.coerceAtLeast(0) % 30) * CfConstants.DEFAULT_HUE_DEG
            } else {
                hueShiftDeg
            }
            val badgeText = if (badgeEnabled) "#$cloneIndex" else null
            if (effectiveHue != 0f || badgeText != null) {
                IconPatcher.applyIconHueShift(bundle.baseApk, emptyList(), effectiveHue, badgeText)
                for (split in bundle.splitApks) {
                    IconPatcher.applyIconHueShift(split, emptyList(), effectiveHue, badgeText)
                }
            }

            progress(PROGRESS_PAYLOAD, "5/6 حقن طبقات الحماية ودمج ملفات التشغيل…")
            val injectedBase = File(stagingDir, "base.injected.apk")
            val extraAssets = LinkedHashMap<String, File>().apply {
                put(CfConstants.APK_ASSET_CONFIG, configJson)
                put(CfConstants.APK_ASSET_CERT, originCert)
                if (!serverProfileJson.isNullOrBlank()) {
                    val serverProfileFile = File(payloadDir, "server_profile.json")
                    serverProfileFile.writeText(serverProfileJson, Charsets.UTF_8)
                    put("assets/cloneforge/server_profile.json", serverProfileFile)
                }
                if (requiresOriginApk && originApkBin.isFile) {
                    put(CfConstants.APK_ASSET_ORIGIN_APK, originApkBin)
                }
            }
            val stripX86 = nativeLibs.containsKey("arm64-v8a") || nativeLibs.containsKey("armeabi-v7a")
            PayloadInjector.inject(
                targetApk = bundle.baseApk,
                outApk = injectedBase,
                payloadDex = payloadDex,
                extraAssets = extraAssets,
                nativeLibs = nativeLibs,
                stripX86Abis = stripX86
            )
            val injectedSplits = bundle.splitApks.map { it } // splits zip-untouched

            // ------------------------------------------------------------
            // Phase 5: V1/V2/V3 signing with persistent per-target key (spec 7.2)
            // ------------------------------------------------------------
            progress(PROGRESS_SIGN, "6/6 محاذاة وتوقيع حزمة النسخة رقمياً (V2/V3)…")
            val engine = ApkAlignAndSignEngine(File(context.filesDir, "cloneforge/keystore"))
            val aliasKey = aliasForPkg(bundle.originalPackageName)
            val signerConfig = engine.getOrCreateSignerConfig(aliasKey)

            val signedDir = File(stagingDir, "signed").apply { mkdirs() }
            val signedBase = File(signedDir, "base.apk")
            engine.alignAndSignApk(injectedBase, signedBase, signerConfig, minSdkVersion = 28)
            val signedSplits = ArrayList<File>(injectedSplits.size)
            for (split in injectedSplits) {
                val signedSplit = File(signedDir, split.name)
                engine.alignAndSignApk(split, signedSplit, signerConfig, minSdkVersion = 28)
                signedSplits.add(signedSplit)
            }

            // Persist the created clone APK so the user has the APK ready to install or export
            val persistentDir = File(context.filesDir, "clones/$mutatedPackage").apply { mkdirs() }
            val savedBaseApk = File(persistentDir, "$mutatedPackage.apk")
            signedBase.copyTo(savedBaseApk, overwrite = true)
            val savedSplits = ArrayList<File>(signedSplits.size)
            for (split in signedSplits) {
                val savedSplit = File(persistentDir, split.name)
                split.copyTo(savedSplit, overwrite = true)
                savedSplits.add(savedSplit)
            }

            // ------------------------------------------------------------
            // Phase 6: Atomic multi-APK install session, Root, or Shizuku (spec 7.3)
            // ------------------------------------------------------------
            progress(PROGRESS_INSTALL, "جاري تثبيت النسخة على الهاتف…")
            val rootSuccess = if (useRoot) {
                dev.cloneforge.patcher.installer.RootHelper.installApk(savedBaseApk, savedSplits)
            } else false

            val shizukuSuccess = if (!rootSuccess && useShizuku) {
                dev.cloneforge.patcher.installer.ShizukuInstaller.installApk(savedBaseApk, savedSplits)
            } else false

            var adbStageDirPath: String? = null
            val sessionId = when {
                rootSuccess -> {
                    progress(PROGRESS_DONE, "اكتمل تثبيت النسخة صامتاً عبر الروت")
                    -100
                }
                shizukuSuccess -> {
                    progress(PROGRESS_DONE, "اكتمل تثبيت النسخة صامتاً عبر شيزوكو")
                    -200
                }
                adbStageOnly -> {
                    val extBase = context.externalCacheDir ?: context.cacheDir
                    val adbDir = File(extBase, "adb_stage/$mutatedPackage").apply {
                        deleteRecursively()
                        mkdirs()
                    }
                    savedBaseApk.copyTo(File(adbDir, "base.apk"), overwrite = true)
                    for ((sIdx, sp) in savedSplits.withIndex()) {
                        sp.copyTo(File(adbDir, "split_$sIdx.apk"), overwrite = true)
                    }
                    adbStageDirPath = adbDir.absolutePath
                    progress(PROGRESS_DONE, "تم تجهيز النسخة للتثبيت التلقائي عبر USB")
                    -300
                }
                else -> {
                    val commit = ClonePackageInstaller(context).installCloneBundle(
                        mutatedPackageName = mutatedPackage,
                        signedBaseApk = savedBaseApk,
                        signedSplitApks = savedSplits,
                        silent = silent,
                        appLabel = appLabel,
                        origPackageName = targetPackage
                    )
                    progress(96, "جاري فتح نافذة التثبيت — وافِق على التثبيت لإتمام العملية…")
                    commit.sessionId
                }
            }

            val installMsg = when {
                rootSuccess -> "تم إنشاء وتثبيت $appLabel بنجاح (روت)"
                shizukuSuccess -> "تم إنشاء وتثبيت $appLabel بنجاح (شيزوكو)"
                adbStageOnly -> "تم تجهيز $appLabel للتثبيت عبر البوت"
                else -> "النسخة جاهزة — وافِق على نافذة التثبيت من أندرويد"
            }

            return CloneResult(
                mutatedPackage = mutatedPackage,
                sessionId = sessionId,
                success = true,
                message = installMsg,
                apkPath = savedBaseApk.absolutePath,
                adbStageDir = adbStageDirPath
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Clone build failed: ${t.message}", t)
            return CloneResult(mutatedPackage, -1, false, t.message ?: "Clone build failed")
        } finally {
            // Staging (including the signed APK bytes already streamed into the
            // session) can be discarded whether the build succeeded or not.
            stagingDir?.deleteRecursively()
        }
    }

    /** Forwards progress to the caller; never throws. */
    private fun progress(percent: Int, message: String) {
        runCatching { onProgress(percent.coerceIn(0, 100), message) }
    }

    // --------------------------------------------------------------
    // Payload assembly
    // --------------------------------------------------------------

    /**
     * Loads cloneforge/runtime-payload.dex from the host app's assets
     * (packed by CI) into the staging payload directory.
     */
    private fun writeRuntimePayloadDex(payloadDir: File): File {
        val outFile = File(payloadDir, "runtime-payload.dex")
        val assets = context.assets
        val assetList = try {
            assets.list(CfConstants.ASSET_ROOT)?.toList() ?: emptyList()
        } catch (ignored: IOException) {
            emptyList()
        }
        if (!assetList.contains("runtime-payload.dex")) {
            throw IllegalStateException(
                "Missing asset cloneforge/runtime-payload.dex - the CI pipeline packs " +
                    "the precompiled compatibility runtime into the host APK; rebuild the app."
            )
        }
        outFile.parentFile?.mkdirs()
        assets.open(CfConstants.ASSET_RUNTIME_DEX).use { input ->
            outFile.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
        }
        return outFile
    }

    private fun buildConfigJson(
        origPkg: String,
        clonePkg: String,
        cloneSuffix: String,
        origApplication: String?,
        origFactory: String?,
        authorityMap: Map<String, String>,
        permissionMap: Map<String, String>,
        accountTypeMap: Map<String, String>,
        payloadDir: File,
        leaseBindingToken: String? = null,
    ): File {
        val authorityJson = JSONObject()
        for ((k, v) in authorityMap) authorityJson.put(k, v)
        val permissionJson = JSONObject()
        for ((k, v) in permissionMap) permissionJson.put(k, v)
        val accountTypeJson = JSONObject()
        for ((k, v) in accountTypeMap) accountTypeJson.put(k, v)
        val config = JSONObject()
            .put("engine_version", CfConstants.ENGINE_VERSION)
            .put("orig_pkg", origPkg)
            .put("clone_pkg", clonePkg)
            .put("clone_suffix", cloneSuffix)
            .put("orig_application", origApplication.orEmpty())
            .put("orig_factory", origFactory.orEmpty())
            .put("lease_binding", leaseBindingToken.orEmpty())
            .put("authority_map", authorityJson)
            .put("permission_map", permissionJson)
            .put("account_type_map", accountTypeJson)
        val outFile = File(payloadDir, "config.json")
        outFile.parentFile?.mkdirs()
        outFile.writeText(config.toString(), Charsets.UTF_8)
        return outFile
    }

    /**
     * Picks native libraries for the current device ABI. Preference order is
     * arm64-v8a > armeabi-v7a > x86_64, intersected with Build.SUPPORTED_ABIS.
     * Libraries come from host assets at cloneforge/native/<abi>/lib*.so.
     */
    /**
     * Determines which ABIs to inject into the clone based on:
     * 1. ABIs present in the target APK (base + splits).
     * 2. ABIs supported by the current device.
     * 3. ABIs available in CloneForge assets.
     *
     * Crucial: If target APK only has 32-bit (armeabi-v7a), we NEVER inject arm64-v8a,
     * which would force Android to launch the app in 64-bit mode and crash on dlopen.
     */
    private fun collectNativeLibs(payloadDir: File, allTargetApks: List<File>): Map<String, List<File>> {
        val result = LinkedHashMap<String, List<File>>()
        val supported = Build.SUPPORTED_ABIS?.toList() ?: emptyList()
        val assets = context.assets

        // Inspect target APKs for existing native libraries (lib/<abi>/...)
        val targetAbis = LinkedHashSet<String>()
        for (apk in allTargetApks) {
            try {
                val entries = dev.cloneforge.patcher.zip.ApkZipMapper.listEntries(apk)
                for (entry in entries) {
                    if (entry.name.startsWith("lib/")) {
                        val parts = entry.name.split("/")
                        if (parts.size >= 3 && parts[1].isNotBlank()) {
                            targetAbis.add(parts[1])
                        }
                    }
                }
            } catch (ignored: Exception) {
            }
        }

        // Determine candidate ABIs to inject (prefer ARM64/ARM32 even on x86_64 emulators):
        val abisToInject = ArrayList<String>()
        if (targetAbis.isNotEmpty()) {
            for (abi in ABI_PREFERENCE) {
                if (abi in targetAbis && abi in supported) {
                    abisToInject.add(abi)
                }
            }
            if (abisToInject.isEmpty()) {
                for (abi in ABI_PREFERENCE) {
                    if (abi in targetAbis) {
                        abisToInject.add(abi)
                        break
                    }
                }
            }
            if (abisToInject.isEmpty()) {
                for (abi in targetAbis) {
                    if (abi in supported) {
                        abisToInject.add(abi)
                        break
                    }
                }
            }
        } else {
            // Pure Java/Kotlin app with no native libs in target APK:
            for (abi in ABI_PREFERENCE) {
                if (abi in supported) {
                    abisToInject.add(abi)
                    break
                }
            }
        }

        for (abi in abisToInject) {
            val assetDir = "${CfConstants.ASSET_NATIVE_ROOT}/$abi"
            val libs = try {
                (assets.list(assetDir)?.toList() ?: emptyList()).filter { it.endsWith(".so") }
            } catch (ignored: IOException) {
                emptyList()
            }
            if (libs.isEmpty()) continue
            val dir = File(payloadDir, "native/$abi").apply { mkdirs() }
            val files = ArrayList<File>(libs.size)
            for (lib in libs) {
                val file = File(dir, lib)
                assets.open("$assetDir/$lib").use { input ->
                    file.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                }
                files.add(file)
            }
            result[abi] = files
        }
        return result
    }

    /** Keystore alias derived from the original package name (keystore-legal chars only). */
    private fun aliasForPkg(pkg: String): String =
        pkg.map { c -> if (c == '.' || c == '-') '_' else c }.joinToString("")
}
