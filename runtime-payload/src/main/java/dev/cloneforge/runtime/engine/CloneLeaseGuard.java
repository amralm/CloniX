package dev.cloneforge.runtime.engine;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Base64;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runtime subscription guard embedded inside forged clones.
 * Periodically verifies the bound E-Plus Bot license key against the live server on a background thread
 * with zero main-thread latency. If the key is revoked, expired, or offline past grace, closes the clone.
 */
public final class CloneLeaseGuard {

    private static final String VERIFY_URL = "https://rewards-admin-panel-production.onrender.com/api/license/verify";
    private static final String STATE_FILENAME = ".cf_lease_state";
    private static final long CHECK_INTERVAL_VALID_MS = 5 * 60 * 1000L;
    private static final long CHECK_INTERVAL_BLOCKED_MS = 15 * 1000L;
    private static final long OFFLINE_GRACE_MS = 24 * 60 * 60 * 1000L;

    private static final String RSA_PUBLIC_KEY_B64 =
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
            "KHrjnmNKAHBJw/eGsHezvmECAwEAAQ==";

    private static final AtomicBoolean sInstalled = new AtomicBoolean(false);
    private static final AtomicBoolean sInFlight = new AtomicBoolean(false);

    private static volatile String sLicenseKey = "";
    private static volatile String sHostDeviceId = "";
    private static volatile String sFilesDir = "";
    private static volatile long sLastCheckElapsedMs = 0L;
    private static volatile WeakReference<Activity> sForegroundActivity = new WeakReference<>(null);
    private static volatile LeaseState sCachedState = null;

    private CloneLeaseGuard() {
    }

    public static void install(Application app, CfConfig cfg, String filesDir) {
        if (app == null || cfg == null || cfg.leaseBinding == null || cfg.leaseBinding.isEmpty()) {
            return;
        }
        if (!sInstalled.compareAndSet(false, true)) {
            return;
        }
        try {
            String decoded = decryptBinding(cfg.leaseBinding, cfg.origPkg, cfg.cloneSuffix);
            int sep = decoded.indexOf('|');
            if (sep <= 0 || sep >= decoded.length() - 1) {
                return;
            }
            sLicenseKey = decoded.substring(0, sep).trim();
            sHostDeviceId = decoded.substring(sep + 1).trim();
            sFilesDir = filesDir != null ? filesDir : "";
            if (sLicenseKey.isEmpty() || sHostDeviceId.isEmpty()) {
                return;
            }

            // Preload persisted lease state off the main thread so onActivityResumed never does disk I/O.
            Thread preload = new Thread(() -> sCachedState = readStateFromDisk(), "cf-lease-preload");
            preload.setDaemon(true);
            preload.start();

            app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override
                public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                }

                @Override
                public void onActivityStarted(Activity activity) {
                }

                @Override
                public void onActivityResumed(Activity activity) {
                    sForegroundActivity = new WeakReference<>(activity);
                    onForegroundResume(activity);
                }

                @Override
                public void onActivityPaused(Activity activity) {
                }

                @Override
                public void onActivityStopped(Activity activity) {
                }

                @Override
                public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
                }

                @Override
                public void onActivityDestroyed(Activity activity) {
                    if (sForegroundActivity.get() == activity) {
                        sForegroundActivity = new WeakReference<>(null);
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void onForegroundResume(Activity activity) {
        LeaseState state = sCachedState;
        long nowWall = System.currentTimeMillis();
        boolean currentlyBlocked = state != null && (state.blocked
                || (state.serverExpiryMs > 0L && nowWall >= state.serverExpiryMs)
                || (state.lastVerifiedWallMs > 0L && (nowWall - state.lastVerifiedWallMs) > OFFLINE_GRACE_MS));

        long throttleMs = currentlyBlocked ? CHECK_INTERVAL_BLOCKED_MS : CHECK_INTERVAL_VALID_MS;
        long nowElapsed = SystemClock.elapsedRealtime();
        if (sLastCheckElapsedMs > 0L && (nowElapsed - sLastCheckElapsedMs) < throttleMs) {
            if (currentlyBlocked) {
                enforceBlock(activity, state.reason.isEmpty()
                        ? "انتهى تفعيل مفتاح E-Plus Bot — يرجى التجديد"
                        : state.reason);
            }
            return;
        }

        if (!sInFlight.compareAndSet(false, true)) {
            return;
        }
        sLastCheckElapsedMs = nowElapsed;

        Thread t = new Thread(() -> {
            try {
                if (sCachedState == null) {
                    sCachedState = readStateFromDisk();
                }
                verifyLiveInBackground();
            } finally {
                sInFlight.set(false);
            }
        }, "cf-lease-guard");
        t.setDaemon(true);
        t.start();
    }

    private static void verifyLiveInBackground() {
        try {
            String nonce = generateNonce();
            JSONObject body = new JSONObject();
            body.put("key", sLicenseKey);
            body.put("machine", sHostDeviceId);
            body.put("nonce", nonce);

            JSONObject resp = postJson(VERIFY_URL, body);
            if (resp == null) {
                LeaseState state = readState();
                long nowWall = System.currentTimeMillis();
                if (state.blocked) {
                    enforceBlock(sForegroundActivity.get(), state.reason.isEmpty()
                            ? "انتهى تفعيل مفتاح E-Plus Bot"
                            : state.reason);
                } else if (state.serverExpiryMs > 0L && nowWall >= state.serverExpiryMs) {
                    enforceBlock(sForegroundActivity.get(), "انتهت صلاحية اشتراك E-Plus Bot");
                } else if (state.lastVerifiedWallMs > 0L && (nowWall - state.lastVerifiedWallMs) > OFFLINE_GRACE_MS) {
                    enforceBlock(sForegroundActivity.get(), "يلزم الاتصال بالإنترنت للتحقق من اشتراك E-Plus Bot");
                }
                return;
            }

            String code = resp.optString("code", "ERROR");
            String rKey = resp.optString("licenseKey", sLicenseKey);
            String matchedMachine = resp.optString("matchedMachine", sHostDeviceId);
            String rNonce = resp.optString("nonce", "");
            String issuedAt = resp.optString("issuedAt", "");
            long trustedNow = resp.optLong("trustedServerNowMs", 0L);
            boolean validFlag = resp.optBoolean("valid", false);
            String plan = resp.optString("plan", "");
            String expiresAtStr = resp.optString("expiresAt", "");
            if ("null".equalsIgnoreCase(expiresAtStr)) expiresAtStr = "";
            String expiryFallbackStr = resp.optString("expiry", "");
            if ("null".equalsIgnoreCase(expiryFallbackStr)) expiryFallbackStr = "";
            String effectiveExpiryIso = !expiresAtStr.isEmpty() ? expiresAtStr : expiryFallbackStr;

            boolean allowEdit = resp.optBoolean("allowEditAccounts", false);
            int accountsVer = Math.max(0, resp.optInt("accountsVersion", 0));
            String minAllowedVer = resp.optString("minAllowedVersion", "");
            int sessionEpoch = Math.max(0, resp.optInt("sessionEpoch", 0));
            boolean tamperFlagged = resp.optBoolean("tamperFlagged", false);
            String verifySigV2 = resp.optString("verifySigV2", "");
            String legacySig = resp.optString("sig", "");

            if (!rNonce.equals(nonce) || !matchedMachine.equals(sHostDeviceId)) {
                return;
            }

            String canonicalV2 = "VERIFY_V2|" + rKey + "|" + matchedMachine + "|" + rNonce + "|"
                    + issuedAt + "|" + trustedNow + "|" + validFlag + "|" + code + "|" + plan + "|"
                    + expiresAtStr + "|" + allowEdit + "|" + accountsVer + "|" + minAllowedVer + "|"
                    + sessionEpoch + "|" + tamperFlagged;

            boolean sigValid;
            if (!verifySigV2.isEmpty()) {
                sigValid = verifyRsaSignature(canonicalV2, verifySigV2);
            } else {
                boolean updateReq = resp.optBoolean("updateRequired", false);
                String reason = resp.optString("reason", "");
                sigValid = verifyRsaSignature(validFlag + "|" + updateReq + "|" + reason + "|" + rKey + "|" + sHostDeviceId, legacySig);
            }
            if (!sigValid) {
                return;
            }

            long subExpiryMs = parseExpiryMs(effectiveExpiryIso);
            long nowRef = trustedNow > 0L ? trustedNow : System.currentTimeMillis();
            boolean expiredByDate = subExpiryMs > 0L && nowRef >= subExpiryMs;
            boolean eligible = !tamperFlagged && !expiredByDate && (validFlag
                    || "OK".equals(code)
                    || "MACHINE_NOT_ACTIVATED".equals(code)
                    || "MACHINE_LIMIT_EXCEEDED".equals(code));

            if (!eligible) {
                String arabicReason = mapError(tamperFlagged ? "TAMPER_FLAGGED" : (expiredByDate ? "LICENSE_EXPIRED" : code));
                writeState(true, System.currentTimeMillis(), subExpiryMs, arabicReason);
                enforceBlock(sForegroundActivity.get(), arabicReason);
            } else {
                writeState(false, System.currentTimeMillis(), subExpiryMs, "");
            }
        } catch (Throwable ignored) {
        }
    }

    private static void enforceBlock(Activity activity, String message) {
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                Activity target = activity != null ? activity : sForegroundActivity.get();
                if (target != null && !target.isFinishing()) {
                    Toast.makeText(target.getApplicationContext(), message, Toast.LENGTH_LONG).show();
                    target.finishAffinity();
                }
                new Handler(Looper.getMainLooper()).postDelayed(() -> {
                    Process.killProcess(Process.myPid());
                }, 1200L);
            } catch (Throwable ignored) {
            }
        });
    }

    private static String mapError(String code) {
        if ("LICENSE_REVOKED".equals(code)) return "تم إيقاف مفتاح E-Plus Bot من الإدارة";
        if ("LICENSE_EXPIRED".equals(code)) return "انتهت صلاحية اشتراك E-Plus Bot";
        if ("TAMPER_FLAGGED".equals(code)) return "تم حظر مفتاح E-Plus Bot أمنياً";
        if ("COMMISSION_PAYMENT_REQUIRED".equals(code)) return "يرجى سداد المستحقات لتشغيل الخدمة";
        return "انتهى تفعيل مفتاح E-Plus Bot — يرجى التجديد";
    }

    private static String decryptBinding(String tokenB64, String origPkg, String cloneSuffix) {
        try {
            byte[] cipher = Base64.decode(tokenB64, Base64.NO_WRAP);
            String seed = "EPlusBindV1|" + (origPkg != null ? origPkg : "") + "|" + (cloneSuffix != null ? cloneSuffix : "");
            byte[] out = new byte[cipher.length];
            int counter = 0;
            int offset = 0;
            while (offset < cipher.length) {
                byte[] block = MessageDigest.getInstance("SHA-256")
                        .digest((seed + "|" + counter).getBytes(StandardCharsets.UTF_8));
                int take = Math.min(block.length, cipher.length - offset);
                for (int i = 0; i < take; i++) {
                    out[offset + i] = (byte) (cipher[offset + i] ^ block[i]);
                }
                offset += take;
                counter++;
            }
            return new String(out, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }

    private static final class LeaseState {
        boolean blocked;
        long lastVerifiedWallMs;
        long serverExpiryMs;
        String reason = "";
    }

    private static LeaseState readState() {
        LeaseState cached = sCachedState;
        if (cached != null) return cached;
        LeaseState loaded = readStateFromDisk();
        sCachedState = loaded;
        return loaded;
    }

    private static LeaseState readStateFromDisk() {
        LeaseState st = new LeaseState();
        if (sFilesDir == null || sFilesDir.isEmpty()) return st;
        File f = new File(sFilesDir, STATE_FILENAME);
        if (!f.isFile()) return st;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 4096)];
            int n = fis.read(buf);
            if (n <= 0) return st;
            JSONObject obj = new JSONObject(new String(buf, 0, n, StandardCharsets.UTF_8));
            st.blocked = obj.optBoolean("blocked", false);
            st.lastVerifiedWallMs = obj.optLong("lastVerifiedWallMs", 0L);
            st.serverExpiryMs = obj.optLong("serverExpiryMs", 0L);
            st.reason = obj.optString("reason", "");
        } catch (Throwable ignored) {
        }
        return st;
    }

    private static void writeState(boolean blocked, long lastVerifiedWallMs, long serverExpiryMs, String reason) {
        LeaseState updated = new LeaseState();
        updated.blocked = blocked;
        updated.lastVerifiedWallMs = lastVerifiedWallMs;
        updated.serverExpiryMs = serverExpiryMs;
        updated.reason = reason != null ? reason : "";
        sCachedState = updated;

        if (sFilesDir == null || sFilesDir.isEmpty()) return;
        File tmp = new File(sFilesDir, STATE_FILENAME + ".tmp_" + System.nanoTime());
        try {
            JSONObject obj = new JSONObject();
            obj.put("blocked", blocked);
            obj.put("lastVerifiedWallMs", lastVerifiedWallMs);
            obj.put("serverExpiryMs", serverExpiryMs);
            obj.put("reason", updated.reason);
            File f = new File(sFilesDir, STATE_FILENAME);
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(obj.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(f)) {
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(obj.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (tmp.exists()) tmp.delete();
        }
    }

    private static long parseExpiryMs(String raw) {
        if (raw == null) return 0L;
        String s = raw.trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return 0L;
        try {
            long num = Long.parseLong(s);
            return (num > 0L && num <= 9999999999L) ? num * 1000L : num;
        } catch (NumberFormatException ignored) {
        }
        String[] patterns = new String[]{
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                "yyyy-MM-dd'T'HH:mm:ss'Z'",
                "yyyy-MM-dd HH:mm:ss",
                "yyyy-MM-dd"
        };
        for (String pat : patterns) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat(pat, Locale.US);
                sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
                Date dt = sdf.parse(s);
                if (dt != null) {
                    return "yyyy-MM-dd".equals(pat) ? dt.getTime() + 86_399_000L : dt.getTime();
                }
            } catch (Throwable ignored) {
            }
        }
        return 0L;
    }

    private static JSONObject postJson(String urlStr, JSONObject body) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(12_000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "EPlusClonerRuntime/2.3.0");
            try (OutputStreamWriter w = new OutputStreamWriter(conn.getOutputStream(), StandardCharsets.UTF_8)) {
                w.write(body.toString());
                w.flush();
            }
            int code = conn.getResponseCode();
            InputStream stream = (code >= 200 && code < 300)
                    ? conn.getInputStream() : conn.getErrorStream();
            if (stream == null) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
            }
            String text = sb.toString().trim();
            if (!text.startsWith("{")) return null;
            return new JSONObject(text);
        } catch (Throwable t) {
            return null;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean verifyRsaSignature(String data, String sigB64) {
        try {
            if (sigB64 == null || sigB64.isEmpty()) return false;
            byte[] pubBytes = Base64.decode(RSA_PUBLIC_KEY_B64, Base64.DEFAULT);
            X509EncodedKeySpec keySpec = new X509EncodedKeySpec(pubBytes);
            PublicKey pubKey = KeyFactory.getInstance("RSA").generatePublic(keySpec);
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(pubKey);
            verifier.update(data.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.decode(sigB64, Base64.DEFAULT));
        } catch (Throwable t) {
            return false;
        }
    }

    private static String generateNonce() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        }
        return sb.toString();
    }
}
