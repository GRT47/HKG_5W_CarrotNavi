package com.hkg.carrotbridge;

import java.io.IOException;
import java.nio.charset.Charset;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.LinkedHashMap;
import java.util.Map;

/** Signed, fixed-schema wire format shared with build_package.py. No remote path becomes a local path. */
final class OtaManifest {
    static final Charset UTF8 = Charset.forName("UTF-8");
    static final String URL = "https://raw.githubusercontent.com/GRT47/HKG_5W_CarrotNavi/main/version.json";
    static final String REPO = "https://github.com/GRT47/HKG_5W_CarrotNavi";
    static final String JAR = "bin/carrotbridge.jar";
    static final String PANEL = "carrotbridge-panel.zip";
    static final String[] FILES = {"NEMESIS.data", "config/bridge_config.json", "scripts/post.sh",
            "scripts/preun.sh", "scripts/tbt-dump.sh", "bin/launch.sh", "svc/bridge-daemon.sh"};
    // Existing HMG author P-256 SubjectPublicKeyInfo, checked against published panels.
    private static final String PUBLIC_KEY = "3059301306072a8648ce3d020106082a8648ce3d03010703420004eb2fb2d2a0c5c259d3fc39be226612c7eda366792231ece9289675d3ab9d343d3e6fdaa8e117e77dba964457d167f1228162ecb23f50832ecdf80a7311554b83";
    private static final String DOMAIN = "carrotnavi.bridge:main:ota-v1\n";
    private static final String SIGNATURE = ",\"signature\":\"";
    static final int MANIFEST_LIMIT = 65536;
    static final int JAR_LIMIT = 2 * 1024 * 1024;

    final String version, panelVersion, jarUrl, panelUrl;
    final Map<String, Entry> files = new LinkedHashMap<String, Entry>();
    final Entry jar, panel;
    final byte[] bytes;

    static final class Entry {
        final String hash;
        final int size;

        Entry(Cursor c, int limit) throws IOException {
            c.take("{\"size\":");
            int start = c.pos;
            while (c.pos < c.text.length() && Character.isDigit(c.text.charAt(c.pos))) c.pos++;
            String number = c.text.substring(start, c.pos);
            if (!number.matches("[1-9][0-9]{0,7}")) throw new IOException("Invalid size");
            size = Integer.parseInt(number);
            c.take(",\"sha256\":");
            hash = c.string();
            c.take("}");
            if (size > limit || !hash.matches("[0-9a-f]{64}")) throw new IOException("Invalid file descriptor");
        }

        void verify(byte[] data) throws Exception {
            if (data.length != size || !hash.equals(CarrotBridgeMain.sha256Hex(data))) {
                throw new IOException("OTA size or SHA-256 mismatch");
            }
        }
    }

    /** Offline release check, also run from clean CI builds without a signing key. */
    public static void main(String[] args) throws Exception {
        OtaManifest m = new OtaManifest(OtaUpdate.read(new java.io.File(args[0]), MANIFEST_LIMIT));
        if (!CarrotBridgeMain.BRIDGE_VERSION.equals(m.version)) throw new IOException("Version mismatch");
        OtaUpdate.unpack(m, OtaUpdate.read(new java.io.File(args[1]), JAR_LIMIT));
        System.out.println("Verified signed CarrotNavi " + m.version + " bundle");
    }

    private static byte[] decode(String hex) throws IOException {
        if (hex.length() % 2 != 0 || !hex.matches("[0-9a-f]+")) throw new IOException("Bad hex");
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(hex.substring(2*i, 2*i+2), 16);
        return out;
    }

    OtaManifest(byte[] data) throws Exception {
        if (data.length > MANIFEST_LIMIT) throw new IOException("Manifest too large");
        String wire = new String(data, UTF8);
        int at = wire.lastIndexOf(SIGNATURE);
        if (at < 1 || !wire.endsWith("\"}\n") || wire.length() - at > 180
                || !java.util.Arrays.equals(data, wire.getBytes(UTF8))) throw new IOException("Unsigned manifest");
        String payload = wire.substring(0, at) + "}";
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(decode(PUBLIC_KEY))));
        verifier.update((DOMAIN + payload).getBytes(UTF8));
        if (!verifier.verify(decode(wire.substring(at + SIGNATURE.length(), wire.length() - 3)))) {
            throw new IOException("Invalid OTA signature");
        }
        bytes = data;
        Cursor c = new Cursor(payload);
        c.take("{\"version\":");
        version = c.version();
        c.take(",\"package\":\"carrotnavi.bridge\",\"branch\":\"main\",\"repository\":\"" + REPO + ".git\"");
        String release = REPO + "/releases/download/v" + version + "/";
        jarUrl = release + "carrotbridge.jar";
        panelUrl = release + PANEL;
        c.take(",\"release_jar_url\":\"" + jarUrl + "\",\"jar_sha256_url\":\"" + jarUrl + ".sha256\"");
        c.take(",\"release_panel_version\":");
        panelVersion = c.version();
        c.take(",\"release_panel_zip_url\":\"" + panelUrl + "\",\"panel_sha256_url\":\"" + panelUrl + ".sha256\"");
        c.take(",\"jar\":");
        jar = new Entry(c, JAR_LIMIT);
        c.take(",\"panel\":");
        panel = new Entry(c, 4 * 1024 * 1024);
        c.take(",\"bootstrap\":{\"" + JAR + "\":{\"remote\":\"" + jarUrl + "\",\"sha256\":\"" + jar.hash + "\"}}");
        c.take(",\"files\":{");
        for (String name : FILES) {
            c.take((files.isEmpty() ? "" : ",") + "\"" + name + "\":");
            files.put(name, new Entry(c, 256 * 1024));
        }
        c.take("},\"release_notes\":");
        c.string();
        c.take("}");
        if (c.pos != payload.length()) throw new IOException("Extra metadata");
    }

    // Only accept the build's compact JSON spelling, field order and complete allowlist.
    // This also rules out duplicate keys, URL substitutions and unexpected targets.
    private static final class Cursor {
        final String text;
        int pos;
        Cursor(String text) { this.text = text; }

        void take(String literal) throws IOException {
            if (!text.startsWith(literal, pos)) throw new IOException("Invalid manifest at " + pos);
            pos += literal.length();
        }

        String version() throws IOException {
            String v = string();
            if (!v.matches("(0|[1-9][0-9]{0,7})(\\.(0|[1-9][0-9]{0,7})){2}")) throw new IOException("Invalid version");
            return v;
        }

        String string() throws IOException {
            take("\"");
            int start = pos;
            while (pos < text.length()) {
                char ch = text.charAt(pos++);
                if (ch == '"') return text.substring(start, pos - 1);
                if (ch < ' ') break;
                if (ch == '\\') {
                    if (pos >= text.length() || "\"\\/bfnrt".indexOf(text.charAt(pos++)) < 0) break;
                }
            }
            throw new IOException("Invalid manifest string");
        }
    }
}
