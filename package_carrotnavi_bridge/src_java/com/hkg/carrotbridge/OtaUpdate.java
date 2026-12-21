package com.hkg.carrotbridge;

import java.io.*;
import java.nio.channels.FileLock;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static com.hkg.carrotbridge.OtaManifest.*;
import static com.hkg.carrotbridge.CarrotBridgeMain.sha256Hex;

/** One signed JAR carries the entire bridge. The optional HMG panel is a separate operation. */
class OtaUpdate {
    static final int ERROR = 1, INVALID = 2, PANEL_ERROR = 3, BUSY = 4, RESTART = 10, PANEL_OK = 11;
    private static final String META = "version.json";
    private static final String CONFIG = "config/bridge_config.json";
    private static final List<String> TARGETS = new ArrayList<String>(Arrays.asList(FILES));
    static {
        TARGETS.add(JAR);
        TARGETS.add(META); // commit marker is always last
    }

    final File root, restart, active, state;
    final String running;
    OtaManifest remote;
    String previous;

    OtaUpdate(File root, File restart, String running) {
        this.root = root;
        this.restart = restart;
        this.running = running;
        active = new File(root, ".ota-active");
        state = new File(active, "state");
    }

    byte[] fetch(String url, int limit) throws Exception {
        return CarrotBridgeMain.download(url, 5, 10000, 15000, true, limit);
    }

    byte[] asset(String url, Entry expected) throws Exception {
        String name = url.substring(url.lastIndexOf('/') + 1);
        String sidecar = new String(fetch(url + ".sha256", 256), UTF8);
        if (!sidecar.matches(expected.hash + "(?:  " + java.util.regex.Pattern.quote(name) + ")?\\r?\\n?")) {
            throw new IOException("Missing or inconsistent " + name + " checksum");
        }
        byte[] data = fetch(url, expected.size);
        expected.verify(data);
        return data;
    }

    boolean hasHmgApi() { return CarrotBridgeMain.isHmgApiInstalled(); }
    boolean panelInstalled() { return CarrotBridgeMain.isHmgApiPanelModInstalled(); }
    String installedPanel() { return CarrotBridgeMain.readInstalledHmgApiPanelVersion(); }
    CarrotBridgeMain.CommandResult command(String[] args, long ms) {
        return CarrotBridgeMain.execCommandWithStatus(args, ms);
    }

    int panel(boolean force) {
        return CarrotBridgeMain.syncHmgApiPanelIfNeeded(this, force);
    }

    static byte[] readBounded(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = input.read(buf)) != -1) {
            if (n > limit - out.size()) throw new IOException("File exceeds expected size");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static byte[] read(File file, int limit) throws IOException {
        try (InputStream in = new FileInputStream(file)) { return readBounded(in, limit); }
    }

    private static File child(File dir, String name) throws IOException {
        File base = dir.getCanonicalFile();
        File target = new File(base, name);
        if (!target.equals(target.getCanonicalFile())) throw new IOException("Unexpected link: " + name);
        return target;
    }

    private static void write(File dst, byte[] data) throws Exception {
        CarrotBridgeMain.writeBytesAtomic(dst, data);
        if (!Arrays.equals(data, read(dst, data.length))) throw new IOException("Write verification failed: " + dst);
    }

    private static void install(File file, byte[] data) throws Exception {
        write(file, data);
        if (file.getName().endsWith(".sh") && !file.canExecute()) {
            throw new IOException("Cannot set executable bit: " + file);
        }
    }

    void checkpoint(String step) throws IOException {} // host fault injection

    int update(boolean force) {
        try (RandomAccessFile lock = new RandomAccessFile(child(root, ".ota-lock"), "rw");
             FileLock held = lock.getChannel().tryLock()) {
            if (held == null || state.exists()) return BUSY;
            byte[] bytes = fetch(URL, MANIFEST_LIMIT);
            try { remote = new OtaManifest(bytes); }
            catch (Exception invalid) { return INVALID; }
            File local = child(root, META);
            previous = running;
            if (local.isFile()) {
                String installed = CarrotBridgeMain.extractJsonStringUnescaped(new String(read(local, MANIFEST_LIMIT), UTF8), "version");
                if (installed.matches("[0-9]{1,8}(\\.[0-9]{1,8}){2}")
                        && CarrotBridgeMain.compareSemver(installed, running) > 0) previous = installed;
            }
            if (CarrotBridgeMain.compareSemver(remote.version, previous) < 0) return INVALID;
            if (!force && matches(remote) && remote.version.equals(running)) {
                int result = panel(false);
                return result < 0 ? PANEL_ERROR : result > 0 ? PANEL_OK : 0;
            }
            byte[] jar = asset(remote.jarUrl, remote.jar);
            Map<String, byte[]> staged = unpack(remote, jar);
            // Do not mutate HMG-API during a bridge transaction. Retry after healthy startup.
            activate(staged, false);
            return RESTART;
        } catch (Exception e) {
            System.out.println("[AutoUpdate] " + e);
            return ERROR;
        }
    }

    static Map<String, byte[]> unpack(OtaManifest m, byte[] jar) throws Exception {
        m.jar.verify(jar);
        Map<String, byte[]> result = new HashMap<String, byte[]>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(jar))) {
            ZipEntry e;
            boolean dex = false;
            while ((e = zip.getNextEntry()) != null) {
                if ("classes.dex".equals(e.getName()) && !dex) {
                    byte[] data = readBounded(zip, 4 * JAR_LIMIT);
                    if (data.length < 112 || !"dex\n035\0".equals(new String(data, 0, 8, UTF8))) throw new IOException("Invalid DEX");
                    dex = true;
                    continue;
                }
                if (e.getName().matches("legacy/(87ac8f1|c55c259|9c0aa0e)\\.json")) {
                    readBounded(zip, MANIFEST_LIMIT);
                    continue;
                }
                if (!e.getName().startsWith("ota/")) throw new IOException("Invalid JAR entry");
                String name = e.getName().substring(4);
                Entry desc = m.files.get(name);
                if (desc == null || result.containsKey(name)) throw new IOException("Unexpected file: " + name);
                byte[] data = readBounded(zip, desc.size);
                desc.verify(data);
                result.put(name, data);
            }
            if (!dex || !result.keySet().equals(m.files.keySet())) throw new IOException("Incomplete JAR");
        }
        result.put(JAR, jar);
        result.put(META, m.bytes);
        return result;
    }

    boolean matches(OtaManifest m) {
        try {
            if (!Arrays.equals(m.bytes, read(child(root, META), MANIFEST_LIMIT))) return false;
            m.jar.verify(read(child(root, JAR), m.jar.size));
            for (String name : FILES) {
                Entry e = m.files.get(name);
                File f = child(root, name);
                e.verify(read(f, e.size));
                if (name.endsWith(".sh") && !f.canExecute()) return false;
            }
            return true;
        } catch (Exception e) { return false; }
    }

    private void mark(String value) throws Exception { write(state, (value + "\n").getBytes(UTF8)); }
    String phase() throws Exception { return new String(read(state, 32), UTF8).trim(); }

    // Legacy clients save only the previous JAR. Match its embedded version and the
    // still-installed daemon to the exact historical metadata supplied in the signed JAR.
    private Map<String, byte[]> legacyBackup(byte[] bundle) throws Exception {
        Map<String, byte[]> old = new HashMap<String, byte[]>();
        File bak = child(root, JAR + ".bak");
        if (!bak.isFile() || !child(root, "svc/bridge-daemon.sh").isFile()) return old;
        byte[] jar = read(bak, JAR_LIMIT);
        String version;
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(jar))) {
            ZipEntry first = z.getNextEntry();
            if (first == null || !"classes.dex".equals(first.getName())) return old;
            String dex = new String(readBounded(z, 4 * JAR_LIMIT), "ISO-8859-1");
            if (!dex.startsWith("dex\n035\0")) return old;
            if (dex.contains("\0061.3.11\0")) version = "1.3.11";
            else if (dex.contains("\0061.3.10\0")) version = "1.3.10";
            else return old;
        }
        String hash = sha256Hex(read(child(root, "svc/bridge-daemon.sh"), JAR_LIMIT));
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(bundle))) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                if (!e.getName().startsWith("legacy/")) continue;
                byte[] data = readBounded(z, MANIFEST_LIMIT);
                String text = new String(data, UTF8);
                if (version.equals(CarrotBridgeMain.extractJsonStringUnescaped(text, "version")) && text.contains(hash)) {
                    old.put(META, data);
                    old.put(JAR, jar);
                    break;
                }
            }
        }
        return old;
    }

    // A same-version repair must not promote a damaged live JAR to known-good backup.
    private Map<String, byte[]> confirmed() throws Exception {
        File saved = child(root, ".ota-confirmed/new/" + META);
        if (!saved.isFile()) {
            // USB installations have no journal yet. Only trust a local signed generation.
            try {
                OtaManifest local = new OtaManifest(read(child(root, META), MANIFEST_LIMIT));
                if (local.version.equals(running) && matches(local)) {
                    return unpack(local, read(child(root, JAR), JAR_LIMIT));
                }
            } catch (Exception legacy) {
                // Unsigned old releases use the legacy bootstrap backup.
            }
            return Collections.emptyMap();
        }
        OtaManifest prior = new OtaManifest(read(saved, MANIFEST_LIMIT));
        if (!prior.version.equals(running) && !prior.version.equals(remote.version)) return Collections.emptyMap();
        return unpack(prior, read(child(root, ".ota-confirmed/new/" + JAR), JAR_LIMIT));
    }

    // Only used by the watchdog after an early process failure outside an update.
    // Restore a damaged installation from the most recent healthy signed generation.
    boolean repairConfirmed() throws Exception {
        try (RandomAccessFile lock = new RandomAccessFile(child(root, ".ota-lock"), "rw");
             FileLock held = lock.getChannel().tryLock()) {
            if (held == null || state.exists()) throw new IOException("Updater still running");
            File saved = child(root, ".ota-confirmed/new/" + META);
            remote = new OtaManifest(read(saved, MANIFEST_LIMIT));
            if (matches(remote)) return false;
            File live = child(root, META);
            if (live.isFile()) {
                String v = CarrotBridgeMain.extractJsonStringUnescaped(new String(read(live, MANIFEST_LIMIT), UTF8), "version");
                if (CarrotBridgeMain.compareSemver(v, remote.version) > 0) throw new IOException("Stale recovery");
            }
            Map<String, byte[]> good = confirmed();
            if (good.isEmpty()) throw new IOException("No verified backup");
            activate(good, false);
            return true;
        }
    }

    private void activate(Map<String, byte[]> staged, boolean bootstrap) throws Exception {
        if (state.exists()) throw new IOException("Unconfirmed update");
        File work = child(root, ".ota-active");
        if (!work.isDirectory() && !work.mkdir()) throw new IOException("Cannot stage OTA");
        Map<String, byte[]> legacy = bootstrap ? legacyBackup(staged.get(JAR)) : null;
        Map<String, byte[]> prior = confirmed();
        StringBuilder sums = new StringBuilder();
        for (String name : TARGETS) {
            File live = child(root, name);
            if (live.exists() && !live.isFile()) throw new IOException("Not a file: " + name);
            byte[] old = !CONFIG.equals(name) && prior.containsKey(name)
                    ? prior.get(name) : live.isFile() ? read(live, JAR_LIMIT) : null;
            if (legacy != null && legacy.containsKey(name)) old = legacy.get(name);
            if (old != null) {
                write(child(work, "old/" + name), old);
                if (CONFIG.equals(name) && !Arrays.equals(old, staged.get(name))) {
                    File saved = child(root, "config/bridge_config.user-" + sha256Hex(old) + ".json");
                    if (!saved.exists()) write(saved, old);
                }
            }
            sums.append(old == null ? "-" : sha256Hex(old)).append('\n');
            write(child(work, "new/" + name), staged.get(name));
        }
        // The watchdog must be able to recover even if the new JAR cannot load.
        byte[] recovery = prior.containsKey(JAR) ? prior.get(JAR) : staged.get(JAR);
        write(child(work, "recovery.jar"), recovery);
        write(child(work, "recovery.sha256"), (sha256Hex(recovery) + "  recovery.jar\n").getBytes(UTF8));
        write(child(work, "backup.sha256"), sums.toString().getBytes(UTF8));
        mark("WRITING");
        try {
            // The already-running legacy shell only knows how to restore a JAR.
            // Keep its backup inside the transaction so it cannot undo just one file.
            if (legacy != null && legacy.containsKey(JAR)
                    && !child(root, JAR + ".bak").renameTo(child(work, "legacy.bak"))) {
                throw new IOException("Cannot take ownership of legacy backup");
            }
            for (String name : TARGETS) {
                byte[] data = read(child(work, "new/" + name), JAR_LIMIT);
                if (!Arrays.equals(data, staged.get(name))) throw new IOException("Staging mismatch");
                File live = child(root, name);
                if (!live.exists() || live.length() != data.length || !Arrays.equals(data, read(live, JAR_LIMIT))
                        || (name.endsWith(".sh") && !live.canExecute())) install(live, data);
                checkpoint(name);
            }
            if (!matches(remote)) throw new IOException("Installed bundle mismatch");
            if (!bootstrap) {
                write(restart, "1\n".getBytes(UTF8));
                checkpoint("signal");
            }
            mark(bootstrap ? "RUNNING" : "READY");
        } catch (Exception failure) {
            rollback();
            throw failure;
        }
    }

    private void rollback() throws Exception {
        String[] sums = new String(read(child(active, "backup.sha256"), 2048), UTF8).split("\n");
        if (sums.length != TARGETS.size()) throw new IOException("Invalid backup index");
        Map<String, byte[]> old = new LinkedHashMap<String, byte[]>();
        for (int i = 0; i < sums.length; i++) {
            String name = TARGETS.get(i);
            if ("-".equals(sums[i])) continue;
            byte[] data = read(child(active, "old/" + name), JAR_LIMIT);
            if (!sums[i].equals(sha256Hex(data))) throw new IOException("Damaged backup: " + name);
            old.put(name, data);
        }
        mark("WRITING");
        for (String name : TARGETS) {
            File live = child(root, name);
            if (old.containsKey(name)) {
                byte[] data = old.get(name);
                if (!live.isFile() || live.length() != data.length || !Arrays.equals(data, read(live, JAR_LIMIT))
                        || (name.endsWith(".sh") && !live.canExecute())) install(live, data);
            } else if (live.exists() && !live.delete()) throw new IOException("Cannot undo " + name);
            checkpoint("rollback-" + name);
        }
        if (restart.isFile() && !restart.delete()) throw new IOException("Cannot clear restart flag");
        finish("rollback");
    }

    private void finish(String outcome) throws Exception {
        File done = child(root, ".ota-" + outcome);
        File previous = child(root, ".ota-retired");
        boolean rotate = done.exists();
        if (rotate) {
            if (!child(done, "state").isFile()) throw new IOException("Unknown prior journal");
            if (previous.exists()) retire(previous);
            if (!done.renameTo(previous)) throw new IOException("Cannot rotate OTA journal");
        }
        if (!active.renameTo(done)) {
            if (rotate) previous.renameTo(done);
            throw new IOException("Cannot close OTA journal");
        }
    }

    // Only retire our known files, with the marker last. Never recurse over user paths.
    private static void retire(File done) throws IOException {
        if (!done.isDirectory()) throw new IOException("Unknown journal");
        if (child(done, "state").isFile()) {
            for (String bucket : new String[]{"new/", "old/"}) {
                for (String name : TARGETS) retireFile(child(done, bucket + name));
                for (String dir : new String[]{"bin", "config", "scripts", "svc", ""}) {
                    File folder = child(done, bucket + dir);
                    retireTemps(folder);
                    if (folder.exists() && (!folder.isDirectory() || !folder.delete())) {
                        throw new IOException("Unexpected journal contents");
                    }
                }
            }
            retireTemps(done);
            for (String name : new String[]{"backup.sha256", "recovery.jar", "recovery.sha256", "legacy.bak", "state"}) {
                retireFile(child(done, name));
            }
        }
        if (!done.delete()) throw new IOException("Cannot retire previous journal");
    }

    private static void retireTemps(File folder) throws IOException {
        File[] entries = folder.listFiles();
        if (entries == null) return;
        for (File f : entries) {
            if (f.getName().matches("[.]carrot-[0-9-]+[.]tmp")) retireFile(child(folder, f.getName()));
        }
    }

    private static void retireFile(File f) throws IOException {
        if (f.exists() && (!f.isFile() || !f.delete())) throw new IOException("Unexpected journal entry");
    }

    private OtaManifest pending() {
        try {
            OtaManifest next = new OtaManifest(read(child(active, "new/" + META), MANIFEST_LIMIT));
            if (matches(next)) return next;
        } catch (Exception invalid) {
            System.out.println("[AutoUpdate] Damaged pending generation");
        }
        return null;
    }

    // Called from the watchdog using the saved recovery JAR, before starting the candidate.
    boolean prepareBoot() throws Exception {
        try (RandomAccessFile lock = new RandomAccessFile(child(root, ".ota-lock"), "rw");
             FileLock held = lock.getChannel().tryLock()) {
            if (held == null) throw new IOException("Updater still running");
            if (!state.isFile()) return false;
            if ("READY".equals(phase())) {
                if (pending() != null) {
                    mark("BOOTING");
                    return false;
                }
            }
            rollback(); // WRITING, previous BOOTING without confirmation, or damaged installation
            return true;
        }
    }

    // 1.3.10/11 install the signed bundle via their legacy JAR URL. Finish offline.
    boolean startup() throws Exception {
        try (RandomAccessFile lock = new RandomAccessFile(child(root, ".ota-lock"), "rw");
             FileLock held = lock.getChannel().tryLock()) {
            if (held == null) throw new IOException("Updater still running");
            return startupLocked();
        }
    }

    private boolean startupLocked() throws Exception {
        if (state.isFile()) {
            String current = phase();
            OtaManifest next = pending();
            if (!("READY".equals(current) || "BOOTING".equals(current))
                    || next == null || !running.equals(next.version)) {
                rollback();
                throw new IOException("Restart after rollback");
            }
            mark("RUNNING");
            return true;
        }
        File meta = child(root, META);
        if (!meta.isFile()) return false;
        try { remote = new OtaManifest(read(meta, MANIFEST_LIMIT)); }
        catch (Exception legacy) {
            // Power loss between a legacy JAR swap and its metadata write.
            if (child(root, JAR + ".bak").isFile() && !child(root, ".ota-confirmed").exists()) {
                Map<String, byte[]> old = legacyBackup(read(child(root, JAR), JAR_LIMIT));
                if (old.containsKey(META) && Arrays.equals(read(meta, MANIFEST_LIMIT), old.get(META))) {
                    install(child(root, JAR), old.get(JAR));
                    throw new IOException("Restart after interrupted legacy transfer");
                }
            }
            return false; // allow an authenticated repair on next check
        }
        if (!running.equals(remote.version) || matches(remote)) return false;
        byte[] jar = read(child(root, JAR), JAR_LIMIT);
        if (!remote.jar.hash.equals(sha256Hex(jar))) return false; // repair from the signed remote
        activate(unpack(remote, jar), true);
        return true;
    }

    void confirm() throws Exception {
        OtaManifest next = new OtaManifest(read(child(active, "new/" + META), MANIFEST_LIMIT));
        if (!"RUNNING".equals(phase()) || !running.equals(next.version) || !matches(next)) {
            throw new IOException("OTA startup not healthy");
        }
        finish("confirmed");
    }
}
