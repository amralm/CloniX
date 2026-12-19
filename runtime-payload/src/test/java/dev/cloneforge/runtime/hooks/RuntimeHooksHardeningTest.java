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
}
