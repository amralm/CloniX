package dev.cloneforge.runtime.engine;

import android.util.JsonReader;
import android.util.JsonToken;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Parsed form of assets/cloneforge/config.json (written by the CloneForge builder pipeline):
 * <pre>
 * {"engine_version":"2.0.0",
 *  "orig_pkg":"com.target.app",
 *  "clone_pkg":"com.target.app.cf001",
 *  "clone_suffix":"cf001",
 *  "authority_map":{...},
 *  "permission_map":{...}}
 * </pre>
 */
public final class CfConfig {

    public String engineVersion = "";
    public String origPkg = "";
    public String clonePkg = "";
    public String cloneSuffix = "";
    public String origApplication = "";
    public String origFactory = "";
    public String leaseBinding = "";
    public Map<String, String> authorityMap = new HashMap<>();
    public Map<String, String> permissionMap = new HashMap<>();
    public Map<String, String> accountTypeMap = new HashMap<>();

    public CfConfig() {
    }

    /** Parses config.json from a stream using android.util.JsonReader. Never throws. */
    public static CfConfig parse(InputStream in) {
        CfConfig cfg = new CfConfig();
        if (in == null) {
            return cfg;
        }
        JsonReader reader = new JsonReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        try {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                return cfg;
            }
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if ("engine_version".equals(name)) {
                    cfg.engineVersion = readStringOrEmpty(reader);
                } else if ("orig_pkg".equals(name)) {
                    cfg.origPkg = readStringOrEmpty(reader);
                } else if ("clone_pkg".equals(name)) {
                    cfg.clonePkg = readStringOrEmpty(reader);
                } else if ("clone_suffix".equals(name)) {
                    cfg.cloneSuffix = readStringOrEmpty(reader);
                } else if ("orig_application".equals(name)) {
                    cfg.origApplication = readStringOrEmpty(reader);
                } else if ("orig_factory".equals(name)) {
                    cfg.origFactory = readStringOrEmpty(reader);
                } else if ("lease_binding".equals(name)) {
                    cfg.leaseBinding = readStringOrEmpty(reader);
                } else if ("authority_map".equals(name)) {
                    cfg.authorityMap = readStringMap(reader);
                } else if ("permission_map".equals(name)) {
                    cfg.permissionMap = readStringMap(reader);
                } else if ("account_type_map".equals(name)) {
                    cfg.accountTypeMap = readStringMap(reader);
                } else {
                    reader.skipValue();
                }
            }
            reader.endObject();
        } catch (Exception e) {
            // Malformed config: keep defaults; hooks degrade accordingly.
        } finally {
            try {
                reader.close();
            } catch (Throwable ignored) {
            }
        }
        return cfg;
    }

    private static String readStringOrEmpty(JsonReader reader) throws IOException {
        JsonToken token = reader.peek();
        if (token == JsonToken.NULL) {
            reader.nextNull();
            return "";
        }
        if (token == JsonToken.STRING || token == JsonToken.NUMBER) {
            return reader.nextString();
        }
        if (token == JsonToken.BOOLEAN) {
            return String.valueOf(reader.nextBoolean());
        }
        reader.skipValue();
        return "";
    }

    private static Map<String, String> readStringMap(JsonReader reader) throws IOException {
        Map<String, String> map = new HashMap<>();
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull();
            return map;
        }
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue();
            return map;
        }
        reader.beginObject();
        while (reader.hasNext()) {
            String key = reader.nextName();
            String value = readStringOrEmpty(reader);
            if (!value.isEmpty()) {
                map.put(key, value);
            }
        }
        reader.endObject();
        return map;
    }
}
