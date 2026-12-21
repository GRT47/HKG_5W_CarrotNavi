package com.hkg.carrotbridge;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import javax.net.ssl.*;

import static com.hkg.carrotbridge.OtaManifest.*;
import static com.hkg.carrotbridge.OtaUpdate.*;

public class OtaTest {
    static Path build;
    static OtaManifest manifest;
    static int checks;

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    static class PowerLoss extends Error {
        private static final long serialVersionUID = 1L;
    }

    static class Fake extends OtaUpdate {
        String fault = "", action = "", panelVersion = "";
        boolean hmg;
        int commands;

        Fake(Path app, String version) {
            super(app.toFile(), app.resolve("restart").toFile(), version);
        }

        @Override byte[] fetch(String url, int limit) throws Exception {
            String name = url.substring(url.lastIndexOf('/') + 1);
            check(url.equals(URL) || url.startsWith(manifest.jarUrl) || url.startsWith(manifest.panelUrl), "wrong channel");
            byte[] data = Files.readAllBytes(build.resolve(name));
            if (fault.equals("bad-" + name)) data[data.length / 2] ^= 1;
            if (fault.equals("cut-" + name)) return Arrays.copyOf(data, data.length / 2);
            if (fault.equals("missing-" + name)) throw new EOFException("mock disconnect");
            return data;
        }

        @Override void checkpoint(String step) throws IOException {
            if (fault.equals("fail-" + step)) throw new IOException("mock write error");
            if (fault.equals("stop-" + step)) throw new PowerLoss();
        }

        @Override boolean hasHmgApi() { return hmg; }
        @Override boolean panelInstalled() { return !panelVersion.isEmpty(); }
        @Override String installedPanel() { return panelVersion; }
        @Override CarrotBridgeMain.CommandResult command(String[] args, long ms) {
            commands++;
            String operation = args.length > 2 ? args[2] : args[1];
            check(!"remove".equals(operation), "must not remove panel");
            if ("install".equals(operation)) panelVersion = manifest.panelVersion;
            return new CarrotBridgeMain.CommandResult(action.equals(operation) ? 1 : 0, "", false);
        }
    }

    static Map<String,String> snapshot(Path app) throws Exception {
        List<String> names = new ArrayList<>(Arrays.asList(FILES));
        names.addAll(Arrays.asList(JAR, "version.json", "config/wifi_auto.conf"));
        Map<String,String> hashes = new TreeMap<>();
        for (String key : names) {
            Path f = app.resolve(key);
            if (Files.exists(f)) hashes.put(key, CarrotBridgeMain.sha256Hex(Files.readAllBytes(f)));
        }
        return hashes;
    }

    static Path copy(Path source) throws Exception {
        Path path = Files.createTempDirectory(build, "test-");
        try (java.util.stream.Stream<Path> stream = Files.walk(source)) {
            for (Iterator<Path> it = stream.iterator(); it.hasNext();) {
                Path f = it.next();
                if (!f.equals(source)) Files.copy(f, path.resolve(source.relativize(f)), StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
        Files.write(path.resolve("config/wifi_auto.conf"), "1\n".getBytes(UTF8));
        return path;
    }

    static void simulate(Path source, String version) throws Exception {
        Path app = copy(source);
        Map<String,String> original = snapshot(app);
        Fake u = new Fake(app, version);
        for (String name : new String[]{"version.json", "carrotbridge.jar", "carrotbridge.jar.sha256"}) {
            for (String fault : new String[]{"bad-", "cut-", "missing-"}) {
                u.fault = fault + name;
                int code = u.update(false);
                check((code == ERROR || code == INVALID) && snapshot(app).equals(original)
                        && !u.restart.exists() && !u.state.exists(), u.fault);
            }
        }
        List<String> points = new ArrayList<>(Arrays.asList(FILES));
        points.addAll(Arrays.asList(JAR, "version.json", "signal"));
        for (String file : points) {
            u.fault = "fail-" + file;
            check(u.update(false) == ERROR && snapshot(app).equals(original) && !u.restart.exists(), u.fault);
            u.fault = "stop-" + file;
            try { u.update(false); throw new AssertionError("missing interruption"); }
            catch (PowerLoss expected) {}
            check(new Fake(app, version).prepareBoot() && snapshot(app).equals(original)
                    && !u.restart.exists(), "power loss rollback " + file);
        }
        u.fault = "";
        Files.createDirectory(u.restart.toPath());
        check(u.update(false) == ERROR && snapshot(app).equals(original), "signal failure");
        Files.move(u.restart.toPath(), app.resolve("simulated-block"));
        check(u.update(false) == RESTART && u.matches(manifest) && u.restart.isFile(), "retry");
        check(u.update(true) == BUSY, "pending generation overwritten");
        check(!u.prepareBoot(), "first boot");
        Fake next = new Fake(app, manifest.version);
        check(next.startup() && next.prepareBoot() && snapshot(app).equals(original), "early crash");
        check(u.update(false) == RESTART, "retry after early crash");
        Files.write(app.resolve(JAR), new byte[]{42});
        check(u.prepareBoot() && snapshot(app).equals(original), "damaged pending jar");
        check(u.update(false) == RESTART, "pending metadata damage");
        Files.write(app.resolve(".ota-active/new/version.json"), new byte[]{0});
        check(u.prepareBoot() && snapshot(app).equals(original), "damaged pending metadata");
        check(u.update(false) == RESTART && !u.prepareBoot(), "backup check");
        Path backup = app.resolve(".ota-active/old/" + JAR);
        byte[] before = Files.readAllBytes(backup);
        Files.write(backup, new byte[]{0});
        try { u.prepareBoot(); throw new AssertionError("accepted damaged backup"); }
        catch (IOException expected) { check(u.state.isFile() && u.matches(manifest), "partial rollback"); }
        Files.write(backup, before);
        u.fault = "stop-rollback-" + JAR;
        try { u.prepareBoot(); throw new AssertionError("missing rollback interruption"); }
        catch (PowerLoss expected) {}
        u.fault = "";
        check(u.prepareBoot() && snapshot(app).equals(original), "resume interrupted rollback");
        check(u.update(false) == RESTART && !u.prepareBoot() && next.startup(), "normal upgrade");
        next.confirm();
        check(next.matches(manifest) && !next.state.exists(), "health acknowledgement");
        check(next.update(false) == 0, "same version");
        check(new Fake(app, "1.3.13").update(true) == INVALID, "forced downgrade");
        next.fault = "cut-carrotbridge.jar";
        check(next.update(true) == ERROR && next.matches(manifest), "same version force failure");
        next.fault = "";
        Files.write(app.resolve("bin/launch.sh"), "bad".getBytes(UTF8));
        check(next.update(false) == RESTART && !next.prepareBoot() && next.startup(), "same version repair");
        next.confirm();
        check(next.update(false) == 0 && snapshot(app).get("config/wifi_auto.conf")
                .equals(original.get("config/wifi_auto.conf")), "keep user configuration");
        check(!next.repairConfirmed(), "healthy install repair");
        Files.write(app.resolve(JAR), new byte[]{1, 2, 3});
        check(next.repairConfirmed() && !next.prepareBoot() && next.startup(), "repair confirmed JAR");
        check(next.prepareBoot() && next.matches(manifest), "bad live JAR did not displace healthy backup");
        Files.move(app.resolve(JAR), app.resolve("missing-jar"));
        check(next.repairConfirmed() && !next.prepareBoot() && next.startup(), "missing JAR");
        next.confirm();
        check(next.matches(manifest) && !next.repairConfirmed(), "confirmed repair");
        next.hmg = true;
        next.fault = "bad-carrotbridge-panel.zip";
        check(next.update(false) == PANEL_ERROR && next.commands == 0, "damaged panel");
        next.fault = "";
        for (String action : Arrays.asList("install", "apps")) {
            next.action = action;
            check(next.update(false) == PANEL_ERROR && next.matches(manifest), "panel " + action);
        }
        next.action = "apply";
        check(next.update(false) == PANEL_ERROR && next.matches(manifest), "panel failure");
        next.action = "";
        check(next.update(false) == PANEL_OK && next.update(false) == 0, "panel retry");
        next.panelVersion = "1.3.0";
        check(next.panel(true) == 0, "forced panel downgrade");
        System.out.println("PASS transactions and panel " + source + " (" + version + ")");
    }

    static void legacy(Path original, Path app) throws Exception {
        Path interrupted = copy(app);
        Files.copy(original.resolve("version.json"), interrupted.resolve("version.json"), StandardCopyOption.REPLACE_EXISTING);
        try {
            new Fake(interrupted, manifest.version).startup();
            throw new AssertionError("legacy swap needs restart");
        } catch (IOException expected) {
            check(Arrays.equals(Files.readAllBytes(original.resolve(JAR)), Files.readAllBytes(interrupted.resolve(JAR))),
                    "legacy interrupted between JAR and metadata");
        }
        Fake next = new Fake(app, manifest.version);
        check(next.startup() && next.matches(manifest), "legacy offline activation");
        check(next.prepareBoot(), "legacy rollback");
        check(snapshot(original).equals(snapshot(app)), "restore original legacy files");
        Files.copy(app.resolve(JAR), app.resolve(JAR + ".bak"), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(build.resolve("carrotbridge.jar"), app.resolve(JAR), StandardCopyOption.REPLACE_EXISTING);
        Files.copy(build.resolve("version.json"), app.resolve("version.json"), StandardCopyOption.REPLACE_EXISTING);
        check(next.startup(), "legacy retry");
        next.confirm();
        check(next.update(false) == 0 && next.matches(manifest), "legacy healthy");
        System.out.println("PASS legacy bootstrap, restore, retry and no-op " + original);
    }

    static void http() throws Exception {
        for (String url : Arrays.asList("http://github.com/a", "https://github.com.evil.invalid/",
                "https://github.com@evil.invalid/", "https://github.com:8443/", "https://github.com/\r\n")) {
            try { CarrotBridgeMain.checkedUrl(url, true); throw new AssertionError(url); }
            catch (IOException expected) { checks++; }
        }
        CarrotBridgeMain.checkedUrl(manifest.jarUrl, true);
        CarrotBridgeMain.checkedUrl("http://router.project-osrm.org/route/", false);
        Map<String,String> h = new HashMap<>();
        h.put("transfer-encoding", "chunked");
        for (String body : Arrays.asList("4\r\nabc", "3\r\nabc\r\n", "0\r\n", "ff\r\n", "3\r\nabcXX\r\n0\r\n\r\n")) {
            try {
                CarrotBridgeMain.readHttpBody(new ByteArrayInputStream(body.getBytes(UTF8)), h, 10, true);
                throw new AssertionError("accepted invalid chunk");
            } catch (IOException expected) { checks++; }
        }
        h.put("content-length", "3");
        try {
            CarrotBridgeMain.readHttpBody(new ByteArrayInputStream(new byte[3]), h, 10, true);
            throw new AssertionError("ambiguous framing");
        } catch (IOException expected) { checks++; }
        h.remove("transfer-encoding");
        try {
            CarrotBridgeMain.readHttpBody(new ByteArrayInputStream(new byte[2]), h, 10, true);
            throw new AssertionError("truncated body");
        } catch (IOException expected) { checks++; }
        h.clear();
        h.put("transfer-encoding", "chunked");
        byte[] ok = "3\r\nabc\r\n0\r\n\r\n".getBytes(UTF8);
        check(Arrays.equals(CarrotBridgeMain.readHttpBody(new ByteArrayInputStream(ok), h, 3, true),
                "abc".getBytes(UTF8)), "valid chunked");
        String wire = new String(manifest.bytes, UTF8);
        for (String invalid : Arrays.asList(wire.replace("main", "test"), wire.replace("carrotnavi.bridge", "other"),
                wire.replace(manifest.jar.hash, manifest.panel.hash), wire.replace("scripts/post.sh", "../post.sh"),
                wire.replace(manifest.jarUrl, "https://github.com/other"), wire.replace("signature", "ignored"),
                wire.replace(manifest.version, "2.0.0"))) {
            try { new OtaManifest(invalid.getBytes(UTF8)); throw new AssertionError("accepted modified manifest"); }
            catch (Exception expected) { checks++; }
        }
        System.out.println("PASS signature, URL policy and framing");
    }

    static void tls() throws Exception {
        for (String peer : new String[]{"github.com", "mismatch.invalid"}) {
            try (Socket raw = new Socket()) {
                raw.connect(new InetSocketAddress("github.com", 443), 10000);
                raw.setSoTimeout(10000);
                SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
                try (SSLSocket socket = (SSLSocket) factory.createSocket(raw, peer, 443, true)) {
                    SSLParameters params = socket.getSSLParameters();
                    // With no SNI override JSSE validates the socket peer, like createSocket(..., host, ...).
                    if (!"github.com".equals(peer)) params.setServerNames(Collections.<SNIServerName>emptyList());
                    socket.setSSLParameters(params);
                    try {
                        CarrotBridgeMain.authenticate(socket, peer);
                        check("github.com".equals(peer), "wrong hostname accepted");
                    } catch (SSLHandshakeException rejected) {
                        if (!"mismatch.invalid".equals(peer) ||
                                !(rejected.getCause() instanceof java.security.cert.CertificateException)) throw rejected;
                        checks++;
                    }
                }
            }
        }
        System.out.println("PASS live TLS 1.2 with platform trust and rejected hostname mismatch");
    }

    public static void main(String[] args) throws Exception {
        build = Paths.get(args[0]).toAbsolutePath();
        manifest = new OtaManifest(Files.readAllBytes(build.resolve("version.json")));
        if ("tls".equals(args[1])) tls();
        else if ("legacy".equals(args[1])) legacy(Paths.get(args[2]), Paths.get(args[3]));
        else {
            http();
            simulate(Paths.get(args[1]), args[2]);
        }
        System.out.println("PASS " + checks + " checks");
    }
}
