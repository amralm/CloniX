package dev.cloneforge.runtime.hooks;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Subsystem 5 — Per-Clone Hardware, GPU, CPU, RAM, Proxy & Telemetry Identity Isolation.
 */
public final class DeviceIdentityHook {

    private static final String TAG = "CloneForgeRuntime";
    private static final String PROFILE_FILE = ".cf_identity.json";

    private static volatile VirtualDeviceProfile sProfile;
    private static volatile boolean sInitialized = false;
    private static volatile String sRealModel = Build.MODEL;
    private static volatile String sRealBuildId = Build.ID;
    private static volatile String sRealManufacturer = Build.MANUFACTURER;
    private static volatile String sRealBrand = Build.BRAND;
    private static volatile String sOrigPkg = "";
    private static volatile String sClonePkg = "";
    private static volatile Method sWebViewLoadUrl2Backup = null;

    private static final Map<Object, String> sBinderDescriptorCache =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<Class<?>> sHookedWebSettingsClasses =
            Collections.synchronizedSet(new HashSet<>());
    private static final Map<Object, Boolean> sSanitizedWebSettings =
            Collections.synchronizedMap(new WeakHashMap<>());

    private DeviceIdentityHook() {
    }

    // ---------------------------------------------------------------------------------------------
    // Realistic 2024-2025 Android Device Presets
    // ---------------------------------------------------------------------------------------------
    private static final class DevicePreset {
        final String brand;
        final String manufacturer;
        final String model;
        final String device;
        final String product;
        final String board;
        final String hardware;
        final String socModel;
        final String socManufacturer;
        final String bootloader;
        final String fingerprint;
        final String buildId;
        final String display;
        final String incremental;
        final String release;
        final String securityPatch;
        final String host;
        final String user;
        final String macOui;
        final String btBaseName;
        final String serialPrefix;
        final String userAgent;
        final String glVendor;
        final String glRenderer;
        final String glVersion;
        final String cpuCores;
        final String ramGb;

        DevicePreset(
                String brand, String manufacturer, String model, String device, String product,
                String board, String hardware, String socModel, String socManufacturer,
                String bootloader, String fingerprint, String buildId, String display,
                String incremental, String release, String securityPatch, String host, String user,
                String macOui, String btBaseName, String serialPrefix, String userAgent,
                String glVendor, String glRenderer, String glVersion, String cpuCores, String ramGb) {
            this.brand = brand;
            this.manufacturer = manufacturer;
            this.model = model;
            this.device = device;
            this.product = product;
            this.board = board;
            this.hardware = hardware;
            this.socModel = socModel;
            this.socManufacturer = socManufacturer;
            this.bootloader = bootloader;
            this.fingerprint = fingerprint;
            this.buildId = buildId;
            this.display = display;
            this.incremental = incremental;
            this.release = release;
            this.securityPatch = securityPatch;
            this.host = host;
            this.user = user;
            this.macOui = macOui;
            this.btBaseName = btBaseName;
            this.serialPrefix = serialPrefix;
            this.userAgent = userAgent;
            this.glVendor = glVendor;
            this.glRenderer = glRenderer;
            this.glVersion = glVersion;
            this.cpuCores = cpuCores;
            this.ramGb = ramGb;
        }
    }

    private static final DevicePreset[] PRESETS = new DevicePreset[]{
        new DevicePreset(
            "samsung", "samsung", "SM-S921B", "e1s", "e1sxxx",
            "s5e9945", "s5e9945", "Exynos 2400", "Samsung", "S921BXXU4AYB2",
            "samsung/e1sxxx/e1s:15/AP3A.240905.015.A2/S921BXXU4AYB2:user/release-keys",
            "AP3A.240905.015.A2", "AP3A.240905.015.A2.S921BXXU4AYB2", "S921BXXU4AYB2",
            "15", "2025-02-01", "21DK7720", "dpi", "A4:50:46", "Galaxy S24", "R5CX",
            "Mozilla/5.0 (Linux; Android 15; SM-S921B Build/AP3A.240905.015.A2; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/133.0.6943.89 Mobile Safari/537.36",
            "Samsung Electronics Co., Ltd.", "Samsung Xclipse 940", "OpenGL ES 3.2 v1.r47p0", "10", "8"
        ),
        new DevicePreset(
            "samsung", "samsung", "SM-S928B", "e3q", "e3qxxx",
            "pineapple", "qcom", "SM8650", "Qualcomm", "S928BXXU4AYB1",
            "samsung/e3qxxx/e3q:15/AP3A.240905.015.A2/S928BXXU4AYB1:user/release-keys",
            "AP3A.240905.015.A2", "AP3A.240905.015.A2.S928BXXU4AYB1", "S928BXXU4AYB1",
            "15", "2025-02-01", "SWDK4112", "dpi", "BC:76:5E", "Galaxy S24 Ultra", "R5CX",
            "Mozilla/5.0 (Linux; Android 15; SM-S928B Build/AP3A.240905.015.A2; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/133.0.6943.89 Mobile Safari/537.36",
            "Qualcomm", "Adreno (TM) 750", "OpenGL ES 3.2 V@0762.12", "8", "12"
        ),
        new DevicePreset(
            "samsung", "samsung", "SM-S911B", "dm1q", "dm1qxxx",
            "kalama", "qcom", "SM8550", "Qualcomm", "S911BXXU7CYA4",
            "samsung/dm1qxxx/dm1q:14/UP1A.231005.007/S911BXXU7CYA4:user/release-keys",
            "UP1A.231005.007", "UP1A.231005.007.S911BXXU7CYA4", "S911BXXU7CYA4",
            "14", "2025-01-01", "21DK5518", "dpi", "88:79:7E", "Galaxy S23", "R5CW",
            "Mozilla/5.0 (Linux; Android 14; SM-S911B Build/UP1A.231005.007; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/132.0.6834.163 Mobile Safari/537.36",
            "Qualcomm", "Adreno (TM) 740", "OpenGL ES 3.2 V@0702.0", "8", "8"
        ),
        new DevicePreset(
            "samsung", "samsung", "SM-A556B", "a55x", "a55xnsxx",
            "s5e8845", "s5e8845", "Exynos 1480", "Samsung", "A556BXXU6AYA5",
            "samsung/a55xnsxx/a55x:14/UP1A.231005.007/A556BXXU6AYA5:user/release-keys",
            "UP1A.231005.007", "UP1A.231005.007.A556BXXU6AYA5", "A556BXXU6AYA5",
            "14", "2025-01-01", "SWDJ2109", "dpi", "D0:17:6A", "Galaxy A55 5G", "R58X",
            "Mozilla/5.0 (Linux; Android 14; SM-A556B Build/UP1A.231005.007; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/132.0.6834.163 Mobile Safari/537.36",
            "Samsung Electronics Co., Ltd.", "Samsung Xclipse 530", "OpenGL ES 3.2 v1.r44p0", "8", "8"
        ),
        new DevicePreset(
            "samsung", "samsung", "SM-A546B", "a54x", "a54xnsxx",
            "s5e8835", "s5e8835", "Exynos 1380", "Samsung", "A546BXXUBCYA1",
            "samsung/a54xnsxx/a54x:14/UP1A.231005.007/A546BXXUBCYA1:user/release-keys",
            "UP1A.231005.007", "UP1A.231005.007.A546BXXUBCYA1", "A546BXXUBCYA1",
            "14", "2025-01-01", "21DK3201", "dpi", "E4:58:E7", "Galaxy A54 5G", "R58W",
            "Mozilla/5.0 (Linux; Android 14; SM-A546B Build/UP1A.231005.007; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.200 Mobile Safari/537.36",
            "ARM", "Mali-G68 MP5", "OpenGL ES 3.2 v1.r43p0", "8", "8"
        ),
        new DevicePreset(
            "samsung", "samsung", "SM-A356B", "a35x", "a35xnsxx",
            "s5e8835", "s5e8835", "Exynos 1380", "Samsung", "A356BXXU4AYA2",
            "samsung/a35xnsxx/a35x:14/UP1A.231005.007/A356BXXU4AYA2:user/release-keys",
            "UP1A.231005.007", "UP1A.231005.007.A356BXXU4AYA2", "A356BXXU4AYA2",
            "14", "2025-01-01", "SWDI8810", "dpi", "94:65:2D", "Galaxy A35 5G", "R58X",
            "Mozilla/5.0 (Linux; Android 14; SM-A356B Build/UP1A.231005.007; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.200 Mobile Safari/537.36",
            "ARM", "Mali-G68 MP5", "OpenGL ES 3.2 v1.r43p0", "8", "6"
        ),
        new DevicePreset(
            "google", "Google", "Pixel 9", "tokay", "tokay",
            "zumapro", "tokay", "Tensor G4", "Google", "tokay-15.0-12612801",
            "google/tokay/tokay:15/AP4A.250205.002/12854210:user/release-keys",
            "AP4A.250205.002", "AP4A.250205.002", "12854210",
            "15", "2025-02-05", "abfarm-01420", "android-build", "F4:F5:D8", "Pixel 9", "4812",
            "Mozilla/5.0 (Linux; Android 15; Pixel 9 Build/AP4A.250205.002; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/133.0.6943.89 Mobile Safari/537.36",
            "ARM", "Mali-G715", "OpenGL ES 3.2 v1.r48p0", "8", "12"
        ),
        new DevicePreset(
            "google", "Google", "Pixel 8", "shiba", "shiba",
            "zuma", "shiba", "Tensor G3", "Google", "ripcurrent-15.0-12553011",
            "google/shiba/shiba:15/AP4A.250205.002/12854210:user/release-keys",
            "AP4A.250205.002", "AP4A.250205.002", "12854210",
            "15", "2025-02-05", "abfarm-02311", "android-build", "D8:6C:63", "Pixel 8", "3914",
            "Mozilla/5.0 (Linux; Android 15; Pixel 8 Build/AP4A.250205.002; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/133.0.6943.89 Mobile Safari/537.36",
            "ARM", "Mali-G715", "OpenGL ES 3.2 v1.r47p0", "9", "8"
        ),
        new DevicePreset(
            "google", "Google", "Pixel 8a", "akita", "akita",
            "zuma", "akita", "Tensor G3", "Google", "ripcurrent-15.0-12553011",
            "google/akita/akita:15/AP4A.250205.002/12854210:user/release-keys",
            "AP4A.250205.002", "AP4A.250205.002", "12854210",
            "15", "2025-02-05", "abfarm-01904", "android-build", "3C:5A:B4", "Pixel 8a", "4210",
            "Mozilla/5.0 (Linux; Android 15; Pixel 8a Build/AP4A.250205.002; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/133.0.6943.89 Mobile Safari/537.36",
            "ARM", "Mali-G715", "OpenGL ES 3.2 v1.r47p0", "9", "8"
        ),
        new DevicePreset(
            "google", "Google", "Pixel 7 Pro", "cheetah", "cheetah",
            "gs201", "cheetah", "Tensor G2", "Google", "cloudripper-14.0-12101122",
            "google/cheetah/cheetah:15/AP4A.250205.002/12854210:user/release-keys",
            "AP4A.250205.002", "AP4A.250205.002", "12854210",
            "15", "2025-02-05", "abfarm-00812", "android-build", "54:60:09", "Pixel 7 Pro", "2B14",
            "Mozilla/5.0 (Linux; Android 15; Pixel 7 Pro Build/AP4A.250205.002; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/133.0.6943.89 Mobile Safari/537.36",
            "ARM", "Mali-G710 MP7", "OpenGL ES 3.2 v1.r44p0", "8", "12"
        ),
        new DevicePreset(
            "Xiaomi", "Xiaomi", "23116PN5BC", "houji", "houji_global",
            "pineapple", "qcom", "SM8650", "Qualcomm", "unknown",
            "Xiaomi/houji_global/houji:15/AQ3A.240812.002/OS2.0.6.0.VNCMIXM:user/release-keys",
            "AQ3A.240812.002", "AQ3A.240812.002", "OS2.0.6.0.VNCMIXM",
            "15", "2025-01-01", "pangu-build-component-system-21104", "builder", "64:CC:2E", "Xiaomi 14", "XM14",
            "Mozilla/5.0 (Linux; Android 15; 23116PN5BC Build/AQ3A.240812.002; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/132.0.6834.163 Mobile Safari/537.36",
            "Qualcomm", "Adreno (TM) 750", "OpenGL ES 3.2 V@0762.12", "8", "12"
        ),
        new DevicePreset(
            "Xiaomi", "Xiaomi", "2306EPN60G", "aristotle", "aristotle_global",
            "mt6895", "mt6895", "MT6895", "MediaTek", "unknown",
            "Xiaomi/aristotle_global/aristotle:14/UP1A.231005.007/OS1.0.14.0.UMFMIXM:user/release-keys",
            "UP1A.231005.007", "UP1A.231005.007", "OS1.0.14.0.UMFMIXM",
            "14", "2024-12-01", "pangu-build-component-system-18322", "builder", "50:64:2B", "Xiaomi 13T", "XM13",
            "Mozilla/5.0 (Linux; Android 14; 2306EPN60G Build/UP1A.231005.007; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.200 Mobile Safari/537.36",
            "ARM", "Mali-G610 MC6", "OpenGL ES 3.2 v1.r43p0", "8", "8"
        ),
        new DevicePreset(
            "Redmi", "Xiaomi", "2312DRA50G", "garnet", "garnet_global",
            "garnet", "qcom", "SM7435", "Qualcomm", "unknown",
            "Redmi/garnet_global/garnet:14/UKQ1.231003.002/OS1.0.17.0.UNRMIXM:user/release-keys",
            "UKQ1.231003.002", "UKQ1.231003.002", "OS1.0.17.0.UNRMIXM",
            "14", "2024-12-01", "pangu-build-component-system-19044", "builder", "7C:1D:D9", "Redmi Note 13 Pro 5G", "RD13",
            "Mozilla/5.0 (Linux; Android 14; 2312DRA50G Build/UKQ1.231003.002; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.200 Mobile Safari/537.36",
            "Qualcomm", "Adreno (TM) 710", "OpenGL ES 3.2 V@0676.0", "8", "8"
        ),
        new DevicePreset(
            "POCO", "Xiaomi", "24069PC21G", "peridot", "peridot_global",
            "pineapple", "qcom", "SM8635", "Qualcomm", "unknown",
            "POCO/peridot_global/peridot:14/UKQ1.240116.001/OS1.0.9.0.UNPMIXM:user/release-keys",
            "UKQ1.240116.001", "UKQ1.240116.001", "OS1.0.9.0.UNPMIXM",
            "14", "2025-01-01", "pangu-build-component-system-20411", "builder", "A4:77:33", "POCO F6", "PC24",
            "Mozilla/5.0 (Linux; Android 14; 24069PC21G Build/UKQ1.240116.001; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/132.0.6834.163 Mobile Safari/537.36",
            "Qualcomm", "Adreno (TM) 735", "OpenGL ES 3.2 V@0744.0", "8", "12"
        ),
        new DevicePreset(
            "OnePlus", "OnePlus", "CPH2581", "OP5929L1", "CPH2581EEA",
            "pineapple", "qcom", "SM8650", "Qualcomm", "unknown",
            "OnePlus/CPH2581EEA/OP5929L1:15/AP3A.240617.008/U.1bf50f1-1-2:user/release-keys",
            "AP3A.240617.008", "CPH2581_15.0.0.501(EX01)", "U.1bf50f1-1-2",
            "15", "2025-01-05", "dg02-pool02-kvm88", "jenkins", "94:65:2D", "OnePlus 12", "OP12",
            "Mozilla/5.0 (Linux; Android 15; CPH2581 Build/AP3A.240617.008; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/133.0.6943.89 Mobile Safari/537.36",
            "Qualcomm", "Adreno (TM) 750", "OpenGL ES 3.2 V@0762.12", "8", "16"
        ),
        new DevicePreset(
            "OnePlus", "OnePlus", "CPH2663", "OP5D2BL1", "CPH2663EEA",
            "pineapple", "qcom", "SM7675", "Qualcomm", "unknown",
            "OnePlus/CPH2663EEA/OP5D2BL1:14/UKQ1.230924.001/U.19201a-1:user/release-keys",
            "UKQ1.230924.001", "CPH2663_14.1.0.402(EX01)", "U.19201a-1",
            "14", "2024-12-05", "dg02-pool04-kvm12", "jenkins", "C0:EE:FB", "OnePlus Nord 4", "OPN4",
            "Mozilla/5.0 (Linux; Android 14; CPH2663 Build/UKQ1.230924.001; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.200 Mobile Safari/537.36",
            "Qualcomm", "Adreno (TM) 732", "OpenGL ES 3.2 V@0744.0", "8", "12"
        ),
        new DevicePreset(
            "OPPO", "OPPO", "CPH2599", "OP5AF5L1", "CPH2599",
            "mt6877", "mt6877", "MT6877V", "MediaTek", "unknown",
            "OPPO/CPH2599/OP5AF5L1:14/UP1A.231005.007/T.182c4e1-1:user/release-keys",
            "UP1A.231005.007", "CPH2599_14.0.0.802(EX01)", "T.182c4e1-1",
            "14", "2024-12-05", "dg02-pool01-kvm45", "jenkins", "2C:5B:B8", "OPPO Reno11 5G", "OPR1",
            "Mozilla/5.0 (Linux; Android 14; CPH2599 Build/UP1A.231005.007; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.200 Mobile Safari/537.36",
            "ARM", "Mali-G68 MC4", "OpenGL ES 3.2 v1.r43p0", "8", "8"
        ),
        new DevicePreset(
            "realme", "realme", "RMX3851", "RE5C96L1", "RMX3851",
            "pineapple", "qcom", "SM8635", "Qualcomm", "unknown",
            "realme/RMX3851/RE5C96L1:14/UKQ1.230924.001/T.R4T2.1b8c2a-1:user/release-keys",
            "UKQ1.230924.001", "RMX3851_14.1.0.120(EX01)", "T.R4T2.1b8c2a-1",
            "14", "2024-12-05", "dg02-pool03-kvm19", "jenkins", "58:CB:52", "realme GT 6", "RMX3",
            "Mozilla/5.0 (Linux; Android 14; RMX3851 Build/UKQ1.230924.001; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/132.0.6834.163 Mobile Safari/537.36",
            "Qualcomm", "Adreno (TM) 735", "OpenGL ES 3.2 V@0744.0", "8", "12"
        ),
        new DevicePreset(
            "vivo", "vivo", "V2318", "PD2323F_EX", "PD2323F_EX",
            "crow", "qcom", "SM7550", "Qualcomm", "unknown",
            "vivo/PD2323F_EX/PD2323F_EX:14/UP1A.231005.007/compiler12041521:user/release-keys",
            "UP1A.231005.007", "UP1A.231005.007 release-keys", "compiler12041521",
            "14", "2024-12-01", "build-server-18", "compiler", "8C:B8:4A", "vivo V30", "VV23",
            "Mozilla/5.0 (Linux; Android 14; V2318 Build/UP1A.231005.007; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.200 Mobile Safari/537.36",
            "Qualcomm", "Adreno (TM) 720", "OpenGL ES 3.2 V@0702.0", "8", "12"
        ),
        new DevicePreset(
            "Nothing", "Nothing", "A065", "Pong", "Pong",
            "taro", "qcom", "SM8475", "Qualcomm", "unknown",
            "Nothing/Pong/Pong:15/AP3A.240905.015.A2/2501151822:user/release-keys",
            "AP3A.240905.015.A2", "Pong-V3.0-250115-1822", "2501151822",
            "15", "2025-01-01", "build-eu-04", "nothing", "24:41:8C", "Phone (2)", "NT24",
            "Mozilla/5.0 (Linux; Android 15; A065 Build/AP3A.240905.015.A2; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/133.0.6943.89 Mobile Safari/537.36",
            "Qualcomm", "Adreno (TM) 730", "OpenGL ES 3.2 V@0676.0", "8", "12"
        )
    };

    // ---------------------------------------------------------------------------------------------
    // Init / persistence
    // ---------------------------------------------------------------------------------------------

    /** Bootstraps (or loads) the per-clone identity profile. Never throws. */
    public static void init(String filesDir, String clonePkg, String origPkg) {
        if (sInitialized) {
            return;
        }
        sInitialized = true;
        sClonePkg = clonePkg != null ? clonePkg : "";
        sOrigPkg = origPkg != null ? origPkg : "";
        try {
            File f = new File(filesDir, PROFILE_FILE);
            VirtualDeviceProfile loaded = readProfile(f);
            if (loaded == null || loaded.model == null || loaded.model.isEmpty()
                    || loaded.fingerprint == null || loaded.fingerprint.isEmpty()
                    || loaded.glRenderer == null || loaded.glRenderer.isEmpty()) {
                String oldProxyHost = loaded != null ? loaded.proxyHost : "";
                String oldProxyPort = loaded != null ? loaded.proxyPort : "";
                VirtualDeviceProfile serverLoaded = null;
                try {
                    byte[] spBytes = dev.cloneforge.runtime.engine.ApkAssets.readAsset(
                            dev.cloneforge.runtime.CloneRuntimeEngine.getApkPath(),
                            "assets/cloneforge/server_profile.json");
                    if (spBytes != null && spBytes.length > 0) {
                        serverLoaded = fromJson(new String(spBytes, StandardCharsets.UTF_8));
                    }
                } catch (Throwable ignored) {
                }
                loaded = (serverLoaded != null && serverLoaded.model != null && !serverLoaded.model.isEmpty())
                        ? serverLoaded
                        : generateProfile(clonePkg);
                loaded.proxyHost = oldProxyHost;
                loaded.proxyPort = oldProxyPort;
                writeProfile(f, loaded);
                Log.i(TAG, "VirtualDeviceProfile generated (" + loaded.model + ") for "
                        + clonePkg + " -> " + f.getAbsolutePath());
            } else {
                Log.i(TAG, "VirtualDeviceProfile loaded (" + loaded.model + ") for " + clonePkg);
            }
            sProfile = loaded;
        } catch (Throwable t) {
            Log.e(TAG, "DeviceIdentityHook init failed; identity spoofing inactive", t);
        }

        if (sProfile != null) {
            sRealModel = Build.MODEL;
            sRealBuildId = Build.ID;
            sRealManufacturer = Build.MANUFACTURER;
            sRealBrand = Build.BRAND;
            applyProxyProperties(sProfile);
            patchBuildFields(sProfile);
            pushProfileToNative(sProfile);
        }

        installLsplantHooks();
    }

    private static void pushProfileToNative(VirtualDeviceProfile p) {
        try {
            Map<String, String> propMap = buildPropMap(p);
            String[] keys = new String[propMap.size()];
            String[] values = new String[propMap.size()];
            int idx = 0;
            for (Map.Entry<String, String> entry : propMap.entrySet()) {
                keys[idx] = entry.getKey();
                values[idx] = entry.getValue() != null ? entry.getValue() : "";
                idx++;
            }
            int ramGb = 0;
            try {
                if (p.ramGb != null && !p.ramGb.isEmpty()) {
                    ramGb = Integer.parseInt(p.ramGb);
                }
            } catch (Throwable ignored) {
            }
            dev.cloneforge.runtime.CloneRuntimeEngine.setNativeDeviceProfile(keys, values, ramGb);
        } catch (Throwable t) {
            Log.w(TAG, "pushProfileToNative failed (non-fatal)", t);
        }
    }

    private static void applyProxyProperties(VirtualDeviceProfile p) {
        if (p.proxyHost != null && !p.proxyHost.isEmpty()
                && p.proxyPort != null && !p.proxyPort.isEmpty()) {
            try {
                System.setProperty("http.proxyHost", p.proxyHost);
                System.setProperty("http.proxyPort", p.proxyPort);
                System.setProperty("https.proxyHost", p.proxyHost);
                System.setProperty("https.proxyPort", p.proxyPort);
                System.setProperty("socksProxyHost", p.proxyHost);
                System.setProperty("socksProxyPort", p.proxyPort);
                Log.i(TAG, "Per-clone proxy applied: " + p.proxyHost + ":" + p.proxyPort);
            } catch (Throwable t) {
                Log.w(TAG, "Failed to apply proxy properties", t);
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Public accessors
    // ---------------------------------------------------------------------------------------------
    public static String getAndroidId() {
        VirtualDeviceProfile p = sProfile;
        return p == null ? null : p.androidId;
    }

    public static byte[] getWidevineId() {
        VirtualDeviceProfile p = sProfile;
        if (p == null || p.widevineIdB64 == null) {
            return null;
        }
        try {
            return Base64.decode(p.widevineIdB64, Base64.NO_WRAP);
        } catch (Throwable t) {
            return null;
        }
    }

    public static String getAdvertisingId() {
        VirtualDeviceProfile p = sProfile;
        return p == null ? null : p.advertisingId;
    }

    public static String getImei() {
        VirtualDeviceProfile p = sProfile;
        return p == null ? null : p.imei;
    }

    public static String getIccid() {
        VirtualDeviceProfile p = sProfile;
        return p == null ? null : p.iccid;
    }

    public static String getWifiMac() {
        VirtualDeviceProfile p = sProfile;
        return p == null ? null : p.macAddress;
    }

    public static String getBluetoothName() {
        VirtualDeviceProfile p = sProfile;
        return p == null ? null : p.bluetoothName;
    }

    public static String getSerialNumber() {
        VirtualDeviceProfile p = sProfile;
        return p == null ? null : p.serialNumber;
    }

    public static int getRamGb() {
        VirtualDeviceProfile p = sProfile;
        if (p == null || p.ramGb == null || p.ramGb.isEmpty()) {
            return 0;
        }
        try {
            return Integer.parseInt(p.ramGb);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Profile generation
    // ---------------------------------------------------------------------------------------------
    private static VirtualDeviceProfile generateProfile(String clonePkg) {
        VirtualDeviceProfile p = new VirtualDeviceProfile();
        byte[] seed = new byte[32];
        new SecureRandom().nextBytes(seed);
        String seedB64 = Base64.encodeToString(seed, Base64.NO_WRAP);
        String pkg = clonePkg == null ? "" : clonePkg;

        byte[] presetBytes = hmac(seed, pkg + ":preset");
        int presetIdx = ((presetBytes[0] & 0xFF) << 8 | (presetBytes[1] & 0xFF)) % PRESETS.length;
        DevicePreset dp = PRESETS[presetIdx];

        p.brand = dp.brand;
        p.manufacturer = dp.manufacturer;
        p.model = dp.model;
        p.device = dp.device;
        p.product = dp.product;
        p.board = dp.board;
        p.hardware = dp.hardware;
        p.socModel = dp.socModel;
        p.socManufacturer = dp.socManufacturer;
        p.bootloader = dp.bootloader;
        p.fingerprint = dp.fingerprint;
        p.buildId = dp.buildId;
        p.display = dp.display;
        p.incremental = dp.incremental;
        p.release = dp.release;
        p.securityPatch = dp.securityPatch;
        p.host = dp.host;
        p.user = dp.user;
        p.userAgent = dp.userAgent;
        p.glVendor = dp.glVendor;
        p.glRenderer = dp.glRenderer;
        p.glVersion = dp.glVersion;
        p.cpuCores = dp.cpuCores;
        p.ramGb = dp.ramGb;
        p.proxyHost = "";
        p.proxyPort = "";

        byte[] aid = hmac(seed, pkg + ":android_id");
        p.androidId = toHex(aid, 16);

        p.widevineIdB64 = Base64.encodeToString(
                hmacChain(seed, pkg, "widevine", 32), Base64.NO_WRAP);

        p.advertisingId = uuidFrom(hmac(seed, pkg + ":advertising_id")).toString();

        p.imei = buildImei(hmac(seed, pkg + ":imei"));
        p.iccid = buildIccid(hmac(seed, pkg + ":iccid"));
        p.macAddress = buildMacWithOui(dp.macOui, hmac(seed, pkg + ":mac"));
        p.bluetoothName = dp.btBaseName;
        p.serialNumber = dp.serialPrefix + toAlnumUpper(hmac(seed, pkg + ":serial"), 8);

        p.deviceSeedB64 = seedB64;
        return p;
    }

    private static final String HEX = "0123456789abcdef";
    private static final String ALNUM = "0123456789ABCDEFGHJKLMNPQRSTUVWXYZ";

    private static byte[] hmac(byte[] seed, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(seed, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            byte[] fallback = new byte[32];
            new SecureRandom().nextBytes(fallback);
            return fallback;
        }
    }

    private static byte[] hmacChain(byte[] seed, String clonePkg, String purpose, int n) {
        byte[] out = new byte[n];
        int filled = 0;
        int block = 0;
        while (filled < n) {
            byte[] chunk = hmac(seed, clonePkg + ":" + purpose + ":" + block++);
            int len = Math.min(chunk.length, n - filled);
            System.arraycopy(chunk, 0, out, filled, len);
            filled += len;
        }
        return out;
    }

    private static String toHex(byte[] bytes, int maxHexChars) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            int v = b & 0xFF;
            sb.append(HEX.charAt(v >>> 4)).append(HEX.charAt(v & 0x0F));
            if (sb.length() >= maxHexChars) {
                break;
            }
        }
        return sb.substring(0, Math.min(sb.length(), maxHexChars));
    }

    private static String toAlnumUpper(byte[] bytes, int len) {
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            int v = bytes[i % bytes.length] & 0xFF;
            sb.append(ALNUM.charAt(v % ALNUM.length()));
        }
        return sb.toString();
    }

    private static UUID uuidFrom(byte[] bytes) {
        if (bytes.length < 16) {
            byte[] grown = new byte[16];
            System.arraycopy(bytes, 0, grown, 0, bytes.length);
            bytes = grown;
        }
        byte[] bb = new byte[16];
        System.arraycopy(bytes, 0, bb, 0, 16);
        bb[6] = (byte) ((bb[6] & 0x0F) | 0x40);
        bb[8] = (byte) ((bb[8] & 0x3F) | 0x80);
        long msb = 0L;
        long lsb = 0L;
        for (int i = 0; i < 8; i++) {
            msb = (msb << 8) | (bb[i] & 0xFFL);
        }
        for (int i = 8; i < 16; i++) {
            lsb = (lsb << 8) | (bb[i] & 0xFFL);
        }
        return new UUID(msb, lsb);
    }

    private static String buildImei(byte[] stream) {
        StringBuilder sb = new StringBuilder("35");
        int idx = 0;
        while (sb.length() < 14) {
            int d = (stream[idx++ % stream.length] & 0xFF) % 10;
            sb.append(d);
        }
        sb.append(luhnCheckDigit(sb.toString()));
        return sb.toString();
    }

    private static String buildIccid(byte[] stream) {
        StringBuilder sb = new StringBuilder("89");
        int idx = 0;
        while (sb.length() < 19) {
            int d = (stream[idx++ % stream.length] & 0xFF) % 10;
            sb.append(d);
        }
        return sb.toString();
    }

    private static String buildMacWithOui(String oui, byte[] stream) {
        StringBuilder sb = new StringBuilder(oui);
        for (int i = 0; i < 3; i++) {
            int v = stream[i + 1] & 0xFF;
            sb.append(':');
            sb.append(HEX.charAt(v >>> 4)).append(HEX.charAt(v & 0x0F));
        }
        return sb.toString().toLowerCase();
    }

    private static int luhnCheckDigit(String base) {
        int sum = 0;
        boolean doubleIt = true;
        for (int i = base.length() - 1; i >= 0; i--) {
            int d = base.charAt(i) - '0';
            if (doubleIt) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            doubleIt = !doubleIt;
        }
        return (10 - (sum % 10)) % 10;
    }

    // ---------------------------------------------------------------------------------------------
    // (De)serialization
    // ---------------------------------------------------------------------------------------------
    static final class VirtualDeviceProfile {
        String androidId;
        String widevineIdB64;
        String advertisingId;
        String imei;
        String iccid;
        String macAddress;
        String bluetoothName;
        String serialNumber;
        String deviceSeedB64;
        String brand;
        String manufacturer;
        String model;
        String device;
        String product;
        String board;
        String hardware;
        String socModel;
        String socManufacturer;
        String bootloader;
        String fingerprint;
        String buildId;
        String display;
        String incremental;
        String release;
        String securityPatch;
        String host;
        String user;
        String userAgent;
        String glVendor;
        String glRenderer;
        String glVersion;
        String cpuCores;
        String ramGb;
        String proxyHost;
        String proxyPort;
    }

    private static String toJson(VirtualDeviceProfile p) {
        JSONObject obj = new JSONObject();
        try {
            putOptString(obj, "android_id", p.androidId);
            putOptString(obj, "widevine_id", p.widevineIdB64);
            putOptString(obj, "advertising_id", p.advertisingId);
            putOptString(obj, "imei", p.imei);
            putOptString(obj, "iccid", p.iccid);
            putOptString(obj, "mac_address", p.macAddress);
            putOptString(obj, "bt_name", p.bluetoothName);
            putOptString(obj, "serial_number", p.serialNumber);
            putOptString(obj, "device_seed", p.deviceSeedB64);
            putOptString(obj, "brand", p.brand);
            putOptString(obj, "manufacturer", p.manufacturer);
            putOptString(obj, "model", p.model);
            putOptString(obj, "device", p.device);
            putOptString(obj, "product", p.product);
            putOptString(obj, "board", p.board);
            putOptString(obj, "hardware", p.hardware);
            putOptString(obj, "soc_model", p.socModel);
            putOptString(obj, "soc_manufacturer", p.socManufacturer);
            putOptString(obj, "bootloader", p.bootloader);
            putOptString(obj, "fingerprint", p.fingerprint);
            putOptString(obj, "build_id", p.buildId);
            putOptString(obj, "display", p.display);
            putOptString(obj, "incremental", p.incremental);
            putOptString(obj, "release", p.release);
            putOptString(obj, "security_patch", p.securityPatch);
            putOptString(obj, "host", p.host);
            putOptString(obj, "user", p.user);
            putOptString(obj, "user_agent", p.userAgent);
            putOptString(obj, "gl_vendor", p.glVendor);
            putOptString(obj, "gl_renderer", p.glRenderer);
            putOptString(obj, "gl_version", p.glVersion);
            putOptString(obj, "cpu_cores", p.cpuCores);
            putOptString(obj, "ram_gb", p.ramGb);
            putOptString(obj, "proxy_host", p.proxyHost);
            putOptString(obj, "proxy_port", p.proxyPort);
        } catch (Throwable ignored) {
        }
        return obj.toString();
    }

    private static void putOptString(JSONObject obj, String key, String value) {
        try {
            obj.put(key, value != null ? value : "");
        } catch (Throwable ignored) {
        }
    }

    private static String optNullableString(JSONObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) {
            return null;
        }
        Object raw = obj.opt(key);
        if (raw == null || raw == JSONObject.NULL) {
            return null;
        }
        return String.valueOf(raw);
    }

    private static VirtualDeviceProfile readProfile(File f) {
        if (!f.exists() || f.length() == 0) {
            return null;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return fromJson(bos.toString("UTF-8"));
        } catch (Throwable t) {
            Log.w(TAG, "Could not read identity profile; regenerating", t);
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static VirtualDeviceProfile fromJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            JSONObject obj = new JSONObject(json);
            VirtualDeviceProfile p = new VirtualDeviceProfile();
            p.androidId = optNullableString(obj, "android_id");
            p.widevineIdB64 = optNullableString(obj, "widevine_id");
            p.advertisingId = optNullableString(obj, "advertising_id");
            p.imei = optNullableString(obj, "imei");
            p.iccid = optNullableString(obj, "iccid");
            p.macAddress = optNullableString(obj, "mac_address");
            p.bluetoothName = optNullableString(obj, "bt_name");
            p.serialNumber = optNullableString(obj, "serial_number");
            p.deviceSeedB64 = optNullableString(obj, "device_seed");
            p.brand = optNullableString(obj, "brand");
            p.manufacturer = optNullableString(obj, "manufacturer");
            p.model = optNullableString(obj, "model");
            p.device = optNullableString(obj, "device");
            p.product = optNullableString(obj, "product");
            p.board = optNullableString(obj, "board");
            p.hardware = optNullableString(obj, "hardware");
            p.socModel = optNullableString(obj, "soc_model");
            p.socManufacturer = optNullableString(obj, "soc_manufacturer");
            p.bootloader = optNullableString(obj, "bootloader");
            p.fingerprint = optNullableString(obj, "fingerprint");
            p.buildId = optNullableString(obj, "build_id");
            p.display = optNullableString(obj, "display");
            p.incremental = optNullableString(obj, "incremental");
            p.release = optNullableString(obj, "release");
            p.securityPatch = optNullableString(obj, "security_patch");
            p.host = optNullableString(obj, "host");
            p.user = optNullableString(obj, "user");
            p.userAgent = optNullableString(obj, "user_agent");
            p.glVendor = optNullableString(obj, "gl_vendor");
            p.glRenderer = optNullableString(obj, "gl_renderer");
            p.glVersion = optNullableString(obj, "gl_version");
            p.cpuCores = optNullableString(obj, "cpu_cores");
            p.ramGb = optNullableString(obj, "ram_gb");
            p.proxyHost = optNullableString(obj, "proxy_host");
            p.proxyPort = optNullableString(obj, "proxy_port");
            if (p.androidId == null || p.androidId.isEmpty()
                    || p.widevineIdB64 == null || p.widevineIdB64.isEmpty()) {
                return null;
            }
            return p;
        } catch (Throwable t) {
            Log.w(TAG, "Failed to parse identity JSON", t);
            return null;
        }
    }

    private static void writeProfile(File f, VirtualDeviceProfile p) {
        FileOutputStream out = null;
        File tmp = null;
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            tmp = new File(parent, f.getName() + ".tmp_" + System.nanoTime());
            out = new FileOutputStream(tmp, false);
            out.write(toJson(p).getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.close();
            out = null;

            tmp.setReadable(false, false);
            tmp.setWritable(false, false);
            tmp.setExecutable(false, false);
            tmp.setReadable(true, true);
            tmp.setWritable(true, true);

            if (!tmp.renameTo(f)) {
                try (FileOutputStream fallback = new FileOutputStream(f, false)) {
                    fallback.write(toJson(p).getBytes(StandardCharsets.UTF_8));
                    fallback.flush();
                }
                f.setReadable(false, false);
                f.setWritable(false, false);
                f.setExecutable(false, false);
                f.setReadable(true, true);
                f.setWritable(true, true);
            } else {
                tmp = null;
            }
        } catch (Throwable t) {
            Log.e(TAG, "Failed to persist identity profile", t);
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
            if (tmp != null && tmp.exists()) {
                tmp.delete();
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Static Build / Build.VERSION field patching
    // ---------------------------------------------------------------------------------------------
    private static void patchBuildFields(VirtualDeviceProfile p) {
        setStaticField(Build.class, "BRAND", p.brand);
        setStaticField(Build.class, "MANUFACTURER", p.manufacturer);
        setStaticField(Build.class, "MODEL", p.model);
        setStaticField(Build.class, "DEVICE", p.device);
        setStaticField(Build.class, "PRODUCT", p.product);
        setStaticField(Build.class, "BOARD", p.board);
        setStaticField(Build.class, "HARDWARE", p.hardware);
        setStaticField(Build.class, "BOOTLOADER", p.bootloader);
        setStaticField(Build.class, "FINGERPRINT", p.fingerprint);
        setStaticField(Build.class, "ID", p.buildId);
        setStaticField(Build.class, "DISPLAY", p.display);
        setStaticField(Build.class, "HOST", p.host);
        setStaticField(Build.class, "USER", p.user);
        setStaticField(Build.class, "SERIAL", p.serialNumber);
        setStaticField(Build.class, "TAGS", "release-keys");
        setStaticField(Build.class, "TYPE", "user");
        setStaticField(Build.class, "SOC_MODEL", p.socModel);
        setStaticField(Build.class, "SOC_MANUFACTURER", p.socManufacturer);
        setStaticField(Build.class, "CPU_ABI", "arm64-v8a");
        setStaticField(Build.class, "CPU_ABI2", "armeabi-v7a");
        setStaticStringArrayField(Build.class, "SUPPORTED_ABIS", new String[]{"arm64-v8a", "armeabi-v7a", "armeabi"});
        setStaticStringArrayField(Build.class, "SUPPORTED_64_BIT_ABIS", new String[]{"arm64-v8a"});
        setStaticStringArrayField(Build.class, "SUPPORTED_32_BIT_ABIS", new String[]{"armeabi-v7a", "armeabi"});
        try {
            System.setProperty("os.arch", "aarch64");
        } catch (Throwable ignored) {
        }

        setStaticField(Build.VERSION.class, "RELEASE", p.release);
        setStaticField(Build.VERSION.class, "RELEASE_OR_CODENAME", p.release);
        setStaticField(Build.VERSION.class, "INCREMENTAL", p.incremental);
        setStaticField(Build.VERSION.class, "SECURITY_PATCH", p.securityPatch);
        setStaticField(Build.VERSION.class, "CODENAME", "REL");
    }

    private static void setStaticField(Class<?> cls, String name, String value) {
        if (value == null) {
            return;
        }
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            try {
                Field mod = Field.class.getDeclaredField("accessFlags");
                mod.setAccessible(true);
                mod.setInt(f, f.getModifiers() & ~Modifier.FINAL);
            } catch (Throwable ignored) {
            }
            f.set(null, value);
        } catch (Throwable ignored) {
        }
    }

    private static void setStaticStringArrayField(Class<?> cls, String name, String[] value) {
        if (value == null) {
            return;
        }
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            try {
                Field mod = Field.class.getDeclaredField("accessFlags");
                mod.setAccessible(true);
                mod.setInt(f, f.getModifiers() & ~Modifier.FINAL);
            } catch (Throwable ignored) {
            }
            f.set(null, value);
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------------------------------------
    // SystemProperties map builder
    // ---------------------------------------------------------------------------------------------
    private static Map<String, String> buildPropMap(VirtualDeviceProfile p) {
        Map<String, String> map = new HashMap<>();
        map.put("ro.product.brand", p.brand);
        map.put("ro.product.system.brand", p.brand);
        map.put("ro.product.vendor.brand", p.brand);
        map.put("ro.product.odm.brand", p.brand);
        map.put("ro.product.manufacturer", p.manufacturer);
        map.put("ro.product.system.manufacturer", p.manufacturer);
        map.put("ro.product.vendor.manufacturer", p.manufacturer);
        map.put("ro.product.odm.manufacturer", p.manufacturer);
        map.put("ro.product.model", p.model);
        map.put("ro.product.system.model", p.model);
        map.put("ro.product.vendor.model", p.model);
        map.put("ro.product.odm.model", p.model);
        map.put("ro.product.device", p.device);
        map.put("ro.product.system.device", p.device);
        map.put("ro.product.vendor.device", p.device);
        map.put("ro.product.odm.device", p.device);
        map.put("ro.product.name", p.product);
        map.put("ro.product.system.name", p.product);
        map.put("ro.product.vendor.name", p.product);
        map.put("ro.product.odm.name", p.product);
        map.put("ro.product.board", p.board);
        map.put("ro.board.platform", p.board);
        map.put("ro.hardware", p.hardware);
        map.put("ro.soc.model", p.socModel);
        map.put("ro.soc.manufacturer", p.socManufacturer);
        map.put("ro.bootloader", p.bootloader);
        map.put("ro.build.fingerprint", p.fingerprint);
        map.put("ro.system.build.fingerprint", p.fingerprint);
        map.put("ro.vendor.build.fingerprint", p.fingerprint);
        map.put("ro.build.id", p.buildId);
        map.put("ro.build.display.id", p.display);
        map.put("ro.build.version.incremental", p.incremental);
        map.put("ro.build.version.release", p.release);
        map.put("ro.build.version.security_patch", p.securityPatch);
        map.put("ro.build.version.codename", "REL");
        map.put("ro.build.tags", "release-keys");
        map.put("ro.build.type", "user");
        map.put("ro.build.host", p.host);
        map.put("ro.build.user", p.user);
        map.put("ro.serialno", p.serialNumber);
        map.put("ro.boot.serialno", p.serialNumber);

        // Anti-emulator SystemProperties & native profile sync
        boolean isQualcomm = p.glVendor != null && p.glVendor.contains("Qualcomm");
        String eglDriver = isQualcomm ? "adreno" : "mali";
        map.put("ro.kernel.qemu", "0");
        map.put("ro.kernel.qemu.gles", "0");
        map.put("ro.boot.qemu", "0");
        map.put("ro.boot.qemu.avd_name", "");
        map.put("ro.boot.hardware", p.hardware);
        map.put("ro.hardware.egl", eglDriver);
        map.put("ro.hardware.vulkan", eglDriver);
        map.put("ro.build.characteristics", "default");
        map.put("ro.product.cpu.abi", "arm64-v8a");
        map.put("ro.product.cpu.abi2", "armeabi-v7a");
        map.put("ro.product.cpu.abilist", "arm64-v8a,armeabi-v7a,armeabi");
        map.put("ro.product.cpu.abilist64", "arm64-v8a");
        map.put("ro.product.cpu.abilist32", "armeabi-v7a,armeabi");
        map.put("ro.enable.native.bridge.exec", "0");
        map.put("ro.dalvik.vm.native.bridge", "0");
        map.put("gsm.version.baseband", "MPSS.DE.3.1.1-00248-GEN_PACK-1");
        map.put("gsm.operator.alpha", "Vodafone EG");
        map.put("gsm.sim.operator.alpha", "Vodafone EG");
        map.put("gsm.operator.numeric", "60202");
        map.put("gsm.sim.operator.numeric", "60202");
        map.put("gsm.sim.state", "READY");
        map.put("cf.gl.vendor", p.glVendor);
        map.put("cf.gl.renderer", p.glRenderer);
        map.put("cf.gl.version", p.glVersion);
        map.put("cf.cpu.cores", p.cpuCores);
        map.put("cf.soc.model", p.socModel);
        map.put("cf.soc.manufacturer", p.socManufacturer);
        return map;
    }

    // ---------------------------------------------------------------------------------------------
    // LSPlant hooks
    // ---------------------------------------------------------------------------------------------
    private static void installLsplantHooks() {
        VirtualDeviceProfile p = sProfile;
        if (!dev.cloneforge.runtime.CloneRuntimeEngine.HAS_LSPLANT) {
            Log.i(TAG, "DeviceIdentityHook: profile persisted; ART identity hooks deferred (LSPlant unavailable)");
            return;
        }
        if (p == null) {
            Log.w(TAG, "DeviceIdentityHook: no profile; ART identity hooks skipped");
            return;
        }

        int installedCount = 0;

        // 1. Settings$NameValueCache.getStringForUser
        try {
            Class<?> nameValueCache = Class.forName("android.provider.Settings$NameValueCache");
            for (Method m : nameValueCache.getDeclaredMethods()) {
                if (!"getStringForUser".equals(m.getName())) {
                    continue;
                }
                HookerHandler and = (hooker, args) -> {
                    if (args != null) {
                        for (Object arg : args) {
                            if ("android_id".equals(arg)) {
                                return p.androidId;
                            }
                            if ("bluetooth_name".equals(arg) || "device_name".equals(arg)) {
                                return p.bluetoothName;
                            }
                        }
                    }
                    return hooker.invokeBackup(args);
                };
                if (Hooker.hook(m, and) != null) {
                    installedCount++;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook Settings$NameValueCache failed (skipped)", t);
        }

        // 1b. Settings$Secure.getString / getStringForUser
        try {
            Class<?> secureCls = Class.forName("android.provider.Settings$Secure");
            for (Method m : secureCls.getDeclaredMethods()) {
                String mn = m.getName();
                if ((!"getString".equals(mn) && !"getStringForUser".equals(mn))
                        || m.getReturnType() != String.class) {
                    continue;
                }
                HookerHandler sec = (hooker, args) -> {
                    if (args != null) {
                        for (Object arg : args) {
                            if ("android_id".equals(arg)) {
                                return p.androidId;
                            }
                            if ("bluetooth_name".equals(arg) || "device_name".equals(arg)) {
                                return p.bluetoothName;
                            }
                        }
                    }
                    return hooker.invokeBackup(args);
                };
                if (Hooker.hook(m, sec) != null) {
                    installedCount++;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook Settings$Secure failed (skipped)", t);
        }

        // 2. SystemProperties.get(String) & get(String, String)
        try {
            final Map<String, String> propMap = buildPropMap(p);
            Class<?> sysProps = Class.forName("android.os.SystemProperties");
            for (Method m : sysProps.getDeclaredMethods()) {
                if (!"get".equals(m.getName()) || m.getReturnType() != String.class) {
                    continue;
                }
                Class<?>[] pt = m.getParameterTypes();
                if ((pt.length == 1 && pt[0] == String.class)
                        || (pt.length == 2 && pt[0] == String.class && pt[1] == String.class)) {
                    HookerHandler sp = (hooker, args) -> {
                        if (args != null && args.length >= 1 && args[0] instanceof String) {
                            String mapped = propMap.get((String) args[0]);
                            if (mapped != null) {
                                return mapped;
                            }
                        }
                        return hooker.invokeBackup(args);
                    };
                    if (Hooker.hook(m, sp) != null) {
                        installedCount++;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook SystemProperties failed (skipped)", t);
        }

        // 3. TelephonyManager identity getters
        installedCount += installTelephonyIdentityHooks(p);

        // 4. MediaDrm.getPropertyByteArray
        try {
            for (Method m : android.media.MediaDrm.class.getDeclaredMethods()) {
                if (!"getPropertyByteArray".equals(m.getName())) {
                    continue;
                }
                HookerHandler wv = (hooker, args) -> {
                    if (args != null) {
                        for (Object arg : args) {
                            if (arg instanceof String && "deviceUniqueId".equals(arg)) {
                                byte[] widevine = getWidevineId();
                                if (widevine != null) {
                                    return widevine;
                                }
                            }
                        }
                    }
                    return hooker.invokeBackup(args);
                };
                if (Hooker.hook(m, wv) != null) {
                    installedCount++;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook MediaDrm failed (skipped)", t);
        }

        // 5. NetworkInterface.getHardwareAddress
        try {
            Method m = java.net.NetworkInterface.class.getDeclaredMethod("getHardwareAddress");
            HookerHandler macBytes = (hooker, args) -> macFromProfile();
            if (Hooker.hook(m, macBytes) != null) {
                installedCount++;
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook NetworkInterface failed (skipped)", t);
        }

        // 6. WifiInfo.getMacAddress
        try {
            Method m = android.net.wifi.WifiInfo.class.getDeclaredMethod("getMacAddress");
            HookerHandler macStr = (hooker, args) -> p.macAddress;
            if (Hooker.hook(m, macStr) != null) {
                installedCount++;
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook WifiInfo failed (skipped)", t);
        }

        // 7. GMS advertising id
        try {
            Class<?> adInfo = Class.forName("com.google.android.gms.ads.identifier.AdvertisingIdClient$Info");
            for (Method m : adInfo.getDeclaredMethods()) {
                if ("getId".equals(m.getName()) && m.getReturnType() == String.class
                        && m.getParameterCount() == 0) {
                    HookerHandler adv = (hooker, args) -> p.advertisingId;
                    if (Hooker.hook(m, adv) != null) {
                        installedCount++;
                    }
                }
            }
        } catch (ClassNotFoundException ignored) {
        } catch (Throwable t) {
            Log.w(TAG, "identity hook GMS Ads failed (skipped)", t);
        }

        // 8. BluetoothAdapter.getName
        try {
            Class<?> btAdapter = Class.forName("android.bluetooth.BluetoothAdapter");
            for (Method m : btAdapter.getDeclaredMethods()) {
                if ("getName".equals(m.getName()) && m.getReturnType() == String.class
                        && m.getParameterCount() == 0) {
                    HookerHandler btName = (hooker, args) -> p.bluetoothName;
                    if (Hooker.hook(m, btName) != null) {
                        installedCount++;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook BluetoothAdapter failed (skipped)", t);
        }

        // 9. Build.getSerial
        try {
            for (Method m : Build.class.getDeclaredMethods()) {
                if ("getSerial".equals(m.getName()) && m.getReturnType() == String.class
                        && m.getParameterCount() == 0) {
                    HookerHandler serial = (hooker, args) -> p.serialNumber;
                    if (Hooker.hook(m, serial) != null) {
                        installedCount++;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook Build.getSerial failed (skipped)", t);
        }

        // 10. WebSettings.getDefaultUserAgent / WebView.getSettings() & System.getProperty("http.agent")
        try {
            Class<?> ws = Class.forName("android.webkit.WebSettings");
            Method m = ws.getDeclaredMethod("getDefaultUserAgent", Context.class);
            HookerHandler ua = (hooker, args) -> {
                Object ret = hooker.invokeBackup(args);
                return sanitizeUserAgent(ret instanceof String ? (String) ret : null, p);
            };
            if (Hooker.hook(m, ua) != null) {
                installedCount++;
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook WebSettings.getDefaultUserAgent failed (skipped)", t);
        }

        try {
            Class<?> ws = Class.forName("android.webkit.WebSettings");
            for (Method m : ws.getDeclaredMethods()) {
                if (Modifier.isAbstract(m.getModifiers())) {
                    continue;
                }
                if ("getUserAgentString".equals(m.getName())
                        && m.getReturnType() == String.class
                        && m.getParameterCount() == 0) {
                    HookerHandler uas = (hooker, args) -> {
                        Object ret = hooker.invokeBackup(args);
                        return sanitizeUserAgent(ret instanceof String ? (String) ret : null, p);
                    };
                    if (Hooker.hook(m, uas) != null) {
                        installedCount++;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook WebSettings.getUserAgentString failed (skipped)", t);
        }

        try {
            Class<?> wv = Class.forName("android.webkit.WebView");
            Method getSettings = wv.getDeclaredMethod("getSettings");
            HookerHandler settingsHook = (hooker, args) -> {
                Object ret = hooker.invokeBackup(args);
                if (ret instanceof android.webkit.WebSettings) {
                    android.webkit.WebSettings settings = (android.webkit.WebSettings) ret;
                    hookConcreteWebSettingsClass(settings.getClass(), p);
                    if (sSanitizedWebSettings.put(settings, Boolean.TRUE) == null) {
                        try {
                            String cur = settings.getUserAgentString();
                            String sanitized = sanitizeUserAgent(cur, p);
                            if (sanitized != null && !sanitized.equals(cur)) {
                                settings.setUserAgentString(sanitized);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
                return ret;
            };
            if (Hooker.hook(getSettings, settingsHook) != null) {
                installedCount++;
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook WebView.getSettings failed (skipped)", t);
        }

        try {
            for (Method m : System.class.getDeclaredMethods()) {
                if ("getProperty".equals(m.getName()) && m.getReturnType() == String.class) {
                    HookerHandler httpAgent = (hooker, args) -> {
                        if (args != null && args.length >= 1 && "http.agent".equals(args[0])) {
                            return p.userAgent;
                        }
                        return hooker.invokeBackup(args);
                    };
                    if (Hooker.hook(m, httpAgent) != null) {
                        installedCount++;
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook System.getProperty failed (skipped)", t);
        }

        // 10a. WebView.loadUrl X-Requested-With header & URLConnection clone-package sanitization
        // Prevents rewards.bing.com / login.live.com from observing X-Requested-With: <orig>.cfNNN
        if (sOrigPkg != null && !sOrigPkg.isEmpty()
                && sClonePkg != null && !sClonePkg.isEmpty()
                && !sOrigPkg.equals(sClonePkg)) {
            try {
                Class<?> wv = Class.forName("android.webkit.WebView");
                Method loadUrl2 = wv.getDeclaredMethod("loadUrl", String.class, Map.class);
                Hooker loadUrl2Hooker = Hooker.hook(loadUrl2, (hooker, args) -> {
                    if (args != null && args.length >= 3 && args[1] instanceof String
                            && isHttpOrHttpsUrl((String) args[1])) {
                        Object[] copy = args.clone();
                        Map<?, ?> existing = (args[2] instanceof Map) ? (Map<?, ?>) args[2] : null;
                        copy[2] = buildSanitizedWebViewHeaders(existing, sClonePkg, sOrigPkg);
                        return hooker.invokeBackup(copy);
                    }
                    return hooker.invokeBackup(args);
                });
                if (loadUrl2Hooker != null) {
                    sWebViewLoadUrl2Backup = loadUrl2Hooker.backup;
                    installedCount++;
                }

                Method loadUrl1 = wv.getDeclaredMethod("loadUrl", String.class);
                if (Hooker.hook(loadUrl1, (hooker, args) -> {
                    Method backup2 = sWebViewLoadUrl2Backup;
                    if (backup2 != null && args != null && args.length >= 2
                            && args[0] != null && args[1] instanceof String
                            && isHttpOrHttpsUrl((String) args[1])) {
                        Map<String, String> hdrs = buildSanitizedWebViewHeaders(null, sClonePkg, sOrigPkg);
                        try {
                            return backup2.invoke(args[0], args[1], hdrs);
                        } catch (java.lang.reflect.InvocationTargetException ite) {
                            Throwable cause = ite.getCause();
                            if (cause != null) throw cause;
                            throw ite;
                        }
                    }
                    return hooker.invokeBackup(args);
                }) != null) {
                    installedCount++;
                }
            } catch (Throwable t) {
                Log.w(TAG, "identity hook WebView.loadUrl failed (skipped)", t);
            }

            try {
                Class<?> urlConnCls = Class.forName("java.net.URLConnection");
                for (String propMethod : new String[]{"setRequestProperty", "addRequestProperty"}) {
                    Method m = urlConnCls.getDeclaredMethod(propMethod, String.class, String.class);
                    if (Hooker.hook(m, (hooker, args) -> {
                        if (args != null && args.length >= 3 && args[2] instanceof String) {
                            String origVal = (String) args[2];
                            String cleanVal = sanitizeHttpHeaderValue(origVal, sClonePkg, sOrigPkg);
                            if (cleanVal != null && !cleanVal.equals(origVal)) {
                                Object[] copy = args.clone();
                                copy[2] = cleanVal;
                                return hooker.invokeBackup(copy);
                            }
                        }
                        return hooker.invokeBackup(args);
                    }) != null) {
                        installedCount++;
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "identity hook URLConnection requestProperty failed (skipped)", t);
            }
        }

        // 10b. BinderProxy.transact: intercept GMS AdvertisingId & Play InstallReferrer IPC
        try {
            Class<?> bpCls = Class.forName("android.os.BinderProxy");
            Method transact = bpCls.getDeclaredMethod(
                    "transact", int.class, android.os.Parcel.class, android.os.Parcel.class, int.class);
            HookerHandler binderHandler = (hooker, args) -> {
                if (args != null && args.length >= 5
                        && args[0] instanceof android.os.IBinder
                        && args[1] instanceof Integer
                        && (Integer) args[1] == 1
                        && args[3] instanceof android.os.Parcel
                        && args[4] instanceof Integer
                        && (((Integer) args[4]) & android.os.IBinder.FLAG_ONEWAY) == 0) {
                    android.os.IBinder binder = (android.os.IBinder) args[0];
                    String descriptor = sBinderDescriptorCache.get(binder);
                    if (descriptor == null) {
                        try {
                            descriptor = binder.getInterfaceDescriptor();
                        } catch (Throwable ignored) {
                        }
                        if (descriptor == null) {
                            descriptor = "";
                        }
                        sBinderDescriptorCache.put(binder, descriptor);
                    }
                    if ("com.google.android.gms.ads.identifier.internal.IAdvertisingIdService".equals(descriptor)) {
                        try {
                            hooker.invokeBackup(args);
                        } catch (Throwable ignored) {
                        }
                        android.os.Parcel reply = (android.os.Parcel) args[3];
                        reply.setDataSize(0);
                        reply.setDataPosition(0);
                        reply.writeNoException();
                        reply.writeString(p.advertisingId);
                        reply.setDataPosition(0);
                        return Boolean.TRUE;
                    }
                    if ("com.google.android.finsky.externalreferrer.IGetInstallReferrerService".equals(descriptor)) {
                        android.os.Bundle bundle = new android.os.Bundle();
                        bundle.putString("install_referrer", "utm_source=google-play&utm_medium=organic");
                        bundle.putLong("referrer_click_timestamp_seconds", 0L);
                        bundle.putLong("install_begin_timestamp_seconds",
                                (System.currentTimeMillis() / 1000L) - 180L);
                        bundle.putBoolean("google_play_instant", false);
                        android.os.Parcel reply = (android.os.Parcel) args[3];
                        reply.setDataSize(0);
                        reply.setDataPosition(0);
                        reply.writeNoException();
                        reply.writeInt(1);
                        bundle.writeToParcel(reply, 0);
                        reply.setDataPosition(0);
                        return Boolean.TRUE;
                    }
                }
                return hooker.invokeBackup(args);
            };
            if (Hooker.hook(transact, binderHandler) != null) {
                installedCount++;
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook BinderProxy.transact failed (skipped)", t);
        }

        // 11. GPU GLES10 / GLES20 / GLES30 / GLES31 / GLES32 glGetString(int)
        final String[] glesClasses = {
            "android.opengl.GLES10",
            "android.opengl.GLES20",
            "android.opengl.GLES30",
            "android.opengl.GLES31",
            "android.opengl.GLES32"
        };
        for (String clsName : glesClasses) {
            try {
                Class<?> glCls = Class.forName(clsName);
                Method m = glCls.getDeclaredMethod("glGetString", int.class);
                HookerHandler glHandler = (hooker, args) -> {
                    if (args != null && args.length >= 1 && args[0] instanceof Integer) {
                        int pname = (Integer) args[0];
                        if (pname == 0x1F00 && p.glVendor != null) {
                            return p.glVendor;
                        }
                        if (pname == 0x1F01 && p.glRenderer != null) {
                            return p.glRenderer;
                        }
                        if (pname == 0x1F02 && p.glVersion != null) {
                            return p.glVersion;
                        }
                    }
                    return hooker.invokeBackup(args);
                };
                if (Hooker.hook(m, glHandler) != null) {
                    installedCount++;
                }
            } catch (Throwable ignored) {
            }
        }

        // 12. CPU cores: Runtime.availableProcessors()
        try {
            int parsedCores = 8;
            try {
                if (p.cpuCores != null && !p.cpuCores.isEmpty()) {
                    parsedCores = Integer.parseInt(p.cpuCores);
                }
            } catch (Throwable ignored) {
            }
            final int fakeCores = parsedCores;
            Method m = Runtime.class.getDeclaredMethod("availableProcessors");
            HookerHandler cpuHandler = (hooker, args) -> fakeCores;
            if (Hooker.hook(m, cpuHandler) != null) {
                installedCount++;
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook Runtime.availableProcessors failed (skipped)", t);
        }

        // 13. RAM: ActivityManager.getMemoryInfo(ActivityManager.MemoryInfo)
        try {
            long parsedGb = 8L;
            try {
                if (p.ramGb != null && !p.ramGb.isEmpty()) {
                    parsedGb = Long.parseLong(p.ramGb);
                }
            } catch (Throwable ignored) {
            }
            final long fakeTotalMem = parsedGb * 1024L * 1024L * 1024L;
            final long fakeAvailMem = (long) (fakeTotalMem * 0.58);
            Method m = ActivityManager.class.getDeclaredMethod(
                    "getMemoryInfo", ActivityManager.MemoryInfo.class);
            HookerHandler ramHandler = (hooker, args) -> {
                Object ret = hooker.invokeBackup(args);
                if (args != null && args.length >= 2 && args[1] instanceof ActivityManager.MemoryInfo) {
                    ActivityManager.MemoryInfo info = (ActivityManager.MemoryInfo) args[1];
                    info.totalMem = fakeTotalMem;
                    info.availMem = fakeAvailMem;
                } else if (args != null && args.length >= 1 && args[0] instanceof ActivityManager.MemoryInfo) {
                    ActivityManager.MemoryInfo info = (ActivityManager.MemoryInfo) args[0];
                    info.totalMem = fakeTotalMem;
                    info.availMem = fakeAvailMem;
                }
                return ret;
            };
            if (Hooker.hook(m, ramHandler) != null) {
                installedCount++;
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook ActivityManager.getMemoryInfo failed (skipped)", t);
        }

        Log.i(TAG, "DeviceIdentityHook active: model=" + p.model
                + " gpu=" + p.glRenderer
                + " android_id=" + p.androidId
                + " hooks=" + installedCount);
    }

    private static void hookConcreteWebSettingsClass(Class<?> cls, VirtualDeviceProfile p) {
        if (cls == null || !sHookedWebSettingsClasses.add(cls)) {
            return;
        }
        try {
            Method getUa = cls.getDeclaredMethod("getUserAgentString");
            if (!Modifier.isAbstract(getUa.getModifiers())) {
                Hooker.hook(getUa, (hooker, args) -> {
                    Object ret = hooker.invokeBackup(args);
                    return sanitizeUserAgent(ret instanceof String ? (String) ret : null, p);
                });
            }
        } catch (Throwable ignored) {
        }
        try {
            Method setUa = cls.getDeclaredMethod("setUserAgentString", String.class);
            if (!Modifier.isAbstract(setUa.getModifiers())) {
                Hooker.hook(setUa, (hooker, args) -> {
                    if (args != null && args.length >= 2 && args[1] instanceof String) {
                        Object[] copy = args.clone();
                        copy[1] = sanitizeUserAgent((String) args[1], p);
                        return hooker.invokeBackup(copy);
                    }
                    return hooker.invokeBackup(args);
                });
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isHttpOrHttpsUrl(String url) {
        if (url == null) return false;
        return url.regionMatches(true, 0, "https://", 0, 8)
                || url.regionMatches(true, 0, "http://", 0, 7);
    }

    public static String sanitizeHttpHeaderValue(String value, String clonePkg, String origPkg) {
        if (value == null || clonePkg == null || clonePkg.isEmpty()
                || origPkg == null || origPkg.isEmpty() || clonePkg.equals(origPkg)) {
            return value;
        }
        return value.contains(clonePkg) ? value.replace(clonePkg, origPkg) : value;
    }

    public static Map<String, String> buildSanitizedWebViewHeaders(
            Map<?, ?> existing, String clonePkg, String origPkg) {
        Map<String, String> out = new HashMap<>();
        boolean hasXRequestedWith = false;
        if (existing != null) {
            for (Map.Entry<?, ?> entry : existing.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                String k = String.valueOf(entry.getKey());
                String v = sanitizeHttpHeaderValue(String.valueOf(entry.getValue()), clonePkg, origPkg);
                if ("x-requested-with".equalsIgnoreCase(k)) {
                    hasXRequestedWith = true;
                    if (v == null || v.isEmpty() || (clonePkg != null && v.equals(clonePkg))) {
                        v = origPkg;
                    }
                }
                out.put(k, v);
            }
        }
        if (!hasXRequestedWith && origPkg != null && !origPkg.isEmpty()) {
            out.put("X-Requested-With", origPkg);
        }
        return out;
    }

    public static String sanitizeUserAgentCore(
            String ua, String release, String model, String buildId,
            String clonePkg, String origPkg) {
        if (ua == null || ua.isEmpty()) {
            return ua;
        }
        String out = ua;
        int start = out.indexOf("(Linux; Android ");
        if (start >= 0 && release != null && model != null && buildId != null) {
            int end = out.indexOf(')', start);
            if (end > start) {
                // Preserve "; wv" ONLY when the original UA actually carried it (keep native OkHttp/Sapphire UAs intact)
                String origSeg = out.substring(start, end + 1);
                boolean hadWv = origSeg.contains("; wv") || origSeg.contains(";wv");
                String replacement = "(Linux; Android " + release + "; " + model
                        + " Build/" + buildId + (hadWv ? "; wv)" : ")");
                out = out.substring(0, start) + replacement + out.substring(end + 1);
            }
        }
        out = sanitizeHttpHeaderValue(out, clonePkg, origPkg);
        return out;
    }

    private static String sanitizeUserAgent(String ua, VirtualDeviceProfile p) {
        if (p == null) {
            return ua;
        }
        if (ua == null || ua.isEmpty()) {
            return p.userAgent;
        }
        String out = sanitizeUserAgentCore(ua, p.release, p.model, p.buildId, sClonePkg, sOrigPkg);
        if (sRealModel != null && sRealModel.length() >= 3 && p.model != null) {
            out = out.replace(sRealModel, p.model);
        }
        if (sRealBuildId != null && sRealBuildId.length() >= 3 && p.buildId != null) {
            out = out.replace(sRealBuildId, p.buildId);
        }
        if (sRealManufacturer != null && sRealManufacturer.length() >= 3 && p.manufacturer != null) {
            out = out.replace(sRealManufacturer, p.manufacturer);
        }
        if (sRealBrand != null && sRealBrand.length() >= 3 && p.brand != null) {
            out = out.replace(sRealBrand, p.brand);
        }
        return out;
    }

    private static int installTelephonyIdentityHooks(VirtualDeviceProfile p) {
        final String[] names = {"getImei", "getDeviceId", "getSubscriberId", "getSimSerialNumber"};
        int count = 0;
        try {
            for (Method m : android.telephony.TelephonyManager.class.getDeclaredMethods()) {
                String name = m.getName();
                boolean matched = false;
                for (String candidate : names) {
                    if (candidate.equals(name)) {
                        matched = true;
                        break;
                    }
                }
                if (!matched || m.getReturnType() != String.class) {
                    continue;
                }
                final boolean simSerial = "getSimSerialNumber".equals(name);
                HookerHandler tel = (hooker, args) -> simSerial ? p.iccid : p.imei;
                if (Hooker.hook(m, tel) != null) {
                    count++;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "identity hook TelephonyManager failed (skipped)", t);
        }
        return count;
    }

    private static byte[] macFromProfile() {
        VirtualDeviceProfile p = sProfile;
        if (p == null || p.macAddress == null) {
            return null;
        }
        try {
            String[] parts = p.macAddress.split(":");
            byte[] out = new byte[6];
            for (int i = 0; i < 6 && i < parts.length; i++) {
                out[i] = (byte) Integer.parseInt(parts[i], 16);
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }
}
