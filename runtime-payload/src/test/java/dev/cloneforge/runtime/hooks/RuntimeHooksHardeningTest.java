package dev.cloneforge.runtime.hooks;

import org.junit.Test;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class RuntimeHooksHardeningTest {

    public static final class SampleTarget {
        public final AtomicInteger calls = new AtomicInteger(0);

        public String alwaysThrows(String tag) {
            calls.incrementAndGet();
            throw new IllegalStateException("real-error:" + tag);
        }

        public String returnsOk(String tag) {
            calls.incrementAndGet();
            return "ok:" + tag;
        }
    }

    @Test
    public void hookerCallback_doesNotDoubleInvokeWhenOriginalMethodThrows() throws Throwable {
        SampleTarget targetObj = new SampleTarget();
        Method targetMethod = SampleTarget.class.getDeclaredMethod("alwaysThrows", String.class);

        Hooker hooker = new Hooker(targetMethod, (h, args) -> h.invokeBackup(args));
        hooker.backup = targetMethod;

        try {
            hooker.callback(new Object[]{targetObj, "check"});
            fail("Expected IllegalStateException from original method");
        } catch (IllegalStateException expected) {
            assertEquals("real-error:check", expected.getMessage());
        }
        assertEquals("Original method must be invoked exactly once", 1, targetObj.calls.get());
    }

    @Test
    public void hookerCallback_fallsBackToOriginalWhenHandlerItselfCrashes() throws Throwable {
        SampleTarget targetObj = new SampleTarget();
        Method targetMethod = SampleTarget.class.getDeclaredMethod("returnsOk", String.class);

        Hooker hooker = new Hooker(targetMethod, (h, args) -> {
            throw new NullPointerException("bug inside handler");
        });
        hooker.backup = targetMethod;

        Object res = hooker.callback(new Object[]{targetObj, "safe"});
        assertEquals("ok:safe", res);
        assertEquals(1, targetObj.calls.get());
    }

    @Test
    public void providerUriHook_translatesMappedPrefixAndIdempotent() {
        Map<String, String> map = new HashMap<>();
        map.put("com.example.fileprovider", "com.example.fileprovider.cf002");
        ProviderUriHook.install("com.example.app", "cf002", map);
        ProviderUriHook hook = ProviderUriHook.getInstance();
        assertNotNull(hook);

        assertEquals("com.example.fileprovider.cf002", hook.translateAuthority("com.example.fileprovider"));
        assertEquals("com.example.fileprovider.cf002", hook.translateAuthority("com.example.fileprovider.cf002"));
        assertEquals("com.example.app.work.cf002", hook.translateAuthority("com.example.app.work"));
        assertEquals("com.other.provider", hook.translateAuthority("com.other.provider"));
        assertEquals("com.example.fileprovider", hook.reverseAuthority("com.example.fileprovider.cf002"));
    }

    @Test
    public void deviceIdentityHook_parsesPrettyPrintedAndNumericJson() {
        String prettyJson = "{\n"
                + "  \"android_id\" : \"a1b2c3d4e5f60708\",\n"
                + "  \"widevine_id\" : \"d2lkZXZpbmV0ZXN0MTIzNDU2Nzg5MDEyMzQ1Njc4OTA=\",\n"
                + "  \"model\" : \"Pixel 9 \\\"Pro\\\"\",\n"
                + "  \"brand\" : \"google\",\n"
                + "  \"ram_gb\" : 12,\n"
                + "  \"cpu_cores\" : 8,\n"
                + "  \"proxy_host\" : \"127.0.0.1\",\n"
                + "  \"proxy_port\" : 8080\n"
                + "}";

        DeviceIdentityHook.VirtualDeviceProfile parsed = DeviceIdentityHook.fromJson(prettyJson);
        assertNotNull(parsed);
        assertEquals("a1b2c3d4e5f60708", parsed.androidId);
        assertEquals("Pixel 9 \"Pro\"", parsed.model);
        assertEquals("12", parsed.ramGb);
        assertEquals("8", parsed.cpuCores);
        assertEquals("127.0.0.1", parsed.proxyHost);
        assertEquals("8080", parsed.proxyPort);

        assertNull(DeviceIdentityHook.fromJson("{\"model\": \"NoIds\"}"));
        assertNull(DeviceIdentityHook.fromJson("not-json"));
    }

    @Test
    public void packageNameRouter_helpersWorkCorrectly() {
        assertTrue(PackageNameRouter.isSystemClassName("android.app.NotificationManager"));
        assertTrue(PackageNameRouter.isSystemClassName("androidx.work.impl.WorkManagerImpl"));
        assertFalse(PackageNameRouter.isSystemClassName("com.microsoft.bing.MainActivity"));

        assertEquals(
                "com.microsoft.bing",
                PackageNameRouter.routeIdentifierPackage("com.microsoft.bing.cf001", "com.microsoft.bing", "com.microsoft.bing.cf001")
        );
        assertEquals(
                "android",
                PackageNameRouter.routeIdentifierPackage("android", "com.microsoft.bing", "com.microsoft.bing.cf001")
        );
    }

    @Test
    public void cloneLeaseGuard_usesCanonicalEbotplusVerifyUrl() throws Exception {
        java.lang.reflect.Field f = dev.cloneforge.runtime.engine.CloneLeaseGuard.class.getDeclaredField("VERIFY_URL");
        f.setAccessible(true);
        String verifyUrl = (String) f.get(null);
        assertEquals("https://api.ebotplus.online/api/license/verify", verifyUrl);
        assertFalse(verifyUrl.toLowerCase().contains("onrender.com"));
    }

    @Test
    public void packageNameRouter_stopsAtImmediateCallerAndProtectsWebView() {
        String orig = "com.microsoft.bing";
        String clone = "com.microsoft.bing.cf001";

        // 1. App caller on main Looper thread MUST receive origPkg (NOT fall through to android.os.Looper!)
        StackTraceElement[] appOnMainThread = new StackTraceElement[]{
                new StackTraceElement("java.lang.Thread", "getStackTrace", "Thread.java", 1),
                new StackTraceElement("dev.cloneforge.runtime.hooks.PackageNameRouter", "decideStackAwarePackageName", "PackageNameRouter.java", 180),
                new StackTraceElement("LSPHooker_getPackageName", "callback", "LSPHooker", 1),
                new StackTraceElement("android.app.ContextImpl", "getPackageName", "ContextImpl.java", 100),
                new StackTraceElement("android.content.ContextWrapper", "getPackageName", "ContextWrapper.java", 100),
                new StackTraceElement("com.microsoft.bing.rewards.RedeemBridge", "getClientAppId", "RedeemBridge.java", 42),
                new StackTraceElement("android.os.Handler", "dispatchMessage", "Handler.java", 106),
                new StackTraceElement("android.os.Looper", "loop", "Looper.java", 230),
                new StackTraceElement("android.app.ActivityThread", "main", "ActivityThread.java", 7000)
        };
        assertEquals(orig, PackageNameRouter.decideForStack(appOnMainThread, orig, clone));

        // 2. Chromium WebView caller MUST receive clonePkg so sandboxed_process never crashes
        StackTraceElement[] chromiumCaller = new StackTraceElement[]{
                new StackTraceElement("android.app.ContextImpl", "getPackageName", "ContextImpl.java", 100),
                new StackTraceElement("org.chromium.base.BuildInfo", "getHostPackageName", "BuildInfo.java", 55),
                new StackTraceElement("com.microsoft.bing.MainActivity", "onCreate", "MainActivity.java", 20)
        };
        assertEquals(clone, PackageNameRouter.decideForStack(chromiumCaller, orig, clone));

        // 3. Framework internal ContextImpl.getFilesDir & GMS callers MUST receive clonePkg
        StackTraceElement[] contextFilesDir = new StackTraceElement[]{
                new StackTraceElement("android.app.ContextImpl", "getPackageName", "ContextImpl.java", 100),
                new StackTraceElement("android.app.ContextImpl", "getFilesDir", "ContextImpl.java", 550),
                new StackTraceElement("com.microsoft.bing.MainActivity", "onCreate", "MainActivity.java", 20)
        };
        assertEquals(clone, PackageNameRouter.decideForStack(contextFilesDir, orig, clone));

        StackTraceElement[] gmsCaller = new StackTraceElement[]{
                new StackTraceElement("android.app.ContextImpl", "getPackageName", "ContextImpl.java", 100),
                new StackTraceElement("com.google.android.gms.common.GoogleApiAvailability", "isPlayServicesAvailable", "Gms.java", 10)
        };
        assertEquals(clone, PackageNameRouter.decideForStack(gmsCaller, orig, clone));
    }

    @Test
    public void deviceIdentityHook_sanitizesWebViewHeadersAndPreservesBingUserAgent() {
        String orig = "com.microsoft.bing";
        String clone = "com.microsoft.bing.cf001";

        assertTrue(DeviceIdentityHook.isHttpOrHttpsUrl("https://rewards.bing.com/redeem"));
        assertTrue(DeviceIdentityHook.isHttpOrHttpsUrl("http://bing.com"));
        assertFalse(DeviceIdentityHook.isHttpOrHttpsUrl("javascript:void(0)"));
        assertFalse(DeviceIdentityHook.isHttpOrHttpsUrl("about:blank"));

        // Injects X-Requested-With: com.microsoft.bing when absent
        Map<String, String> h1 = DeviceIdentityHook.buildSanitizedWebViewHeaders(null, clone, orig);
        assertEquals(orig, h1.get("X-Requested-With"));

        // Rewrites clone package leak in X-Requested-With and custom headers while keeping unrelated headers
        Map<String, String> incoming = new HashMap<>();
        incoming.put("X-Requested-With", clone);
        incoming.put("X-Client-App", "Bing/" + clone);
        incoming.put("Accept-Language", "en-US");
        Map<String, String> h2 = DeviceIdentityHook.buildSanitizedWebViewHeaders(incoming, clone, orig);
        assertEquals(orig, h2.get("X-Requested-With"));
        assertEquals("Bing/" + orig, h2.get("X-Client-App"));
        assertEquals("en-US", h2.get("Accept-Language"));

        // Preserves Sapphire token AND does not inject "; wv" when not originally present
        String nativeBingUa = "Mozilla/5.0 (Linux; Android 13; M2010J19SG Build/TKQ1) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36 Sapphire/28.5.4209";
        String cleanNative = DeviceIdentityHook.sanitizeUserAgentCore(nativeBingUa, "15", "SM-S921B", "AP3A", clone, orig);
        assertTrue(cleanNative.contains("Sapphire/28.5.4209"));
        assertTrue(cleanNative.contains("(Linux; Android 15; SM-S921B Build/AP3A)"));
        assertFalse(cleanNative.contains("; wv)"));

        // Preserves "; wv" when originally present in WebView UA
        String wvBingUa = "Mozilla/5.0 (Linux; Android 13; M2010J19SG Build/TKQ1; wv) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36 BingSapphire/28.5";
        String cleanWv = DeviceIdentityHook.sanitizeUserAgentCore(wvBingUa, "15", "SM-S921B", "AP3A", clone, orig);
        assertTrue(cleanWv.contains("(Linux; Android 15; SM-S921B Build/AP3A; wv)"));
        assertTrue(cleanWv.contains("BingSapphire/28.5"));
    }
}
