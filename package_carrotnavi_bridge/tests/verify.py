#!/usr/bin/env python3
"""Host verification. Never run a downloaded JAR, a service script or a vehicle command."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

PKG = Path(__file__).resolve().parents[1]
ROOT = PKG.parent
BUILD = PKG / "build"
HISTORY = [
    ("87ac8f186233f303496dfc327eaef4809b49b01c", "old-nav", "1.3.10"),
    ("c55c259bd29bd530e237655fb73096dd3dbacb95", "tag-nav", "1.3.11"),
    ("9c0aa0e3ffcb28051e00e01998203f8172e548ba", "commit-nav", "1.3.11"),
]
JAR = "bin/carrotbridge.jar"
USB = "HKG_5W_CarrotNavi_USB.zip"
NAME = "com.hkg.carrotbridge."
JAVAC = ["javac", "--release", "8", "-encoding", "UTF-8"]
JAVA = ["java", "-Xmx256m", "-Dfile.encoding=UTF-8"]


def sha(data):
    return hashlib.sha256(data).hexdigest()


def check(ok, detail):
    if not ok:
        raise RuntimeError(detail)


def run(args, cwd, expected=0):
    result = subprocess.run(args, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            encoding="utf-8", errors="replace", timeout=180)
    check(result.returncode == expected, f"{args[0]} rc={result.returncode}\n{result.stdout[-2400:]}")
    for line in result.stdout.splitlines():
        if line.startswith(("PASS", "SELF-TEST")):
            print(line[:130], flush=True)
    return result.stdout


def verify_usb():
    wire = (ROOT / "version.json").read_bytes()
    meta = json.loads(wire)
    check(wire == (BUILD / "version.json").read_bytes(), "manifest drift")
    with zipfile.ZipFile(ROOT / USB) as usb:
        check(usb.testzip() is None and len(usb.namelist()) == 2, "USB integrity")
        inner = "packages/carrotnavi.bridge.zip"
        check(("path=" + inner + "\n").encode() in usb.read("NEMESIS.data"), "USB path")
        with zipfile.ZipFile(io.BytesIO(usb.read(inner))) as pkg:
            check(pkg.testzip() is None and sorted(pkg.namelist()) == sorted([*meta["files"], JAR, "version.json"]), "USB file set")
            check(pkg.read("version.json") == wire and pkg.read(JAR) == (BUILD / "carrotbridge.jar").read_bytes(), "USB release drift")
            for path, desc in meta["files"].items():
                data = pkg.read(path)
                check(data == (PKG / path).read_bytes() and desc == {"size": len(data), "sha256": sha(data)}, path)
                if path.endswith(".sh"):
                    check(pkg.getinfo(path).external_attr >> 16 & 0o111, path)
            check(("package-version=" + meta["version"] + "\n").encode() in pkg.read("NEMESIS.data"), "package version")
    for key, filename in (("jar", "carrotbridge.jar"), ("panel", "carrotbridge-panel.zip")):
        data = (BUILD / filename).read_bytes()
        check(meta[key] == {"size": len(data), "sha256": sha(data)}, filename)
        check((BUILD / (filename + ".sha256")).read_bytes() == f"{sha(data)}  {filename}\n".encode(), filename)
    print("PASS USB, scripts, release assets and signed descriptors")


def test_shell(scratch):
    sh = "bash" if os.name != "nt" else Path(shutil.which("git")).resolve().parents[1] / "bin/bash.exe"
    for script in ("svc/bridge-daemon.sh", "scripts/post.sh", "scripts/preun.sh", "scripts/tbt-dump.sh", "bin/launch.sh"):
        run([sh, "-n", script], PKG)
    text = (PKG / "svc/bridge-daemon.sh").read_text(encoding="utf-8")
    recovery = text[text.index("recover_ota() {"):text.index("check_bridge_java_watchdog() {")]
    recovery = recovery.replace("/system/bin/busybox", "mock_hash").replace("/system/bin/app_process", "mock_java")
    recovery = recovery.replace("rm -f ", "echo clear ").replace("exec /system/bin/sh", "echo restart")
    script = 'OTA_DIR=.\nmock_hash() { return "$hash_rc"; }\n'
    script += 'mock_java() { return "$java_rc"; }\n' + recovery + '\nhash_rc=$1; java_rc=$2; recover_ota || :\n'
    (scratch / "recover.sh").write_text(script, encoding="utf-8", newline="\n")
    for h, j, restart in [(0, 0, True), (0, 12, True), (0, 1, False), (1, 0, False)]:
        out = run([sh, "recover.sh", str(h), str(j)], scratch)
        check(("--ota-resume" in out) == restart and ("clear" in out) == restart, "watchdog")
    print("PASS shell syntax (5), recovery branches (4)")


def test_hook(scratch):
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / "AppData/Local/Android/Sdk"
    android = Path(sdk) / "platforms/android-36/android.jar"
    hook = ROOT / "package_hmgapi_panel"
    cp = str(android)
    for group in ("hook_stub", "hook_src"):
        target = scratch / group
        run([*JAVAC, "-cp", cp, "-d", target, *sorted((hook / group).rglob("*.java"))], scratch)
        cp = str(target) + os.pathsep + cp
    run([*JAVA, "-cp", cp, NAME + "hook.CarrotWifiLteHook"], scratch)
    print("PASS panel hook self-test")


def stub(source, name, body):
    match = re.search(r"^    (?:public |private )?static (?:synchronized )?\S+ " + name + r"\(", source, re.M)
    start = source.index("{", match.end()) + 1
    end = source.index("\n    }", start)
    return source[:start] + "\n        " + body + source[end:]


def legacy_client(old, scratch):
    # Run the historical update logic from source. Only stub I/O boundaries.
    src = old / "src_java/com/hkg/carrotbridge/CarrotBridgeMain.java"
    s = src.read_text(encoding="utf-8")
    s = stub(s, "httpsDownloadWithTls12", """
        String filename = urlStr.substring(urlStr.lastIndexOf('/') + 1);
        if (!filename.equals("version.json") && !filename.equals("carrotbridge.jar"))
            throw new AssertionError("unexpected legacy request " + urlStr);
        System.out.println("GET " + filename);
        byte[] data = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(System.getProperty("fixture"), filename));
        if (filename.equals("carrotbridge.jar")) {
            String failure = System.getProperty("fault");
            if ("missing".equals(failure)) throw new java.io.EOFException();
            if ("cut".equals(failure)) return java.util.Arrays.copyOf(data, data.length / 2);
            if ("bad".equals(failure)) data[0] ^= 1;
        }
        return data;""")
    for method in ("writePendingUpdatePopup", "healStaleServicePidFile", "ensureRamTmpDir"):
        s = stub(s, method, "")
    s = stub(s, "isHmgApiInstalled", "return true;")
    s = stub(s, "execCommandWithStatus", 'throw new AssertionError("external command");')
    s = s.replace('"/dev/hkg_tmp', '"ram').replace('"/data/local/tmp', '"legacy')
    if os.name == "nt":
        # Android can rename an open file. Windows cannot.
        idx = s.index("return out.toByteArray();", s.index("private static byte[] readAllBytes(InputStream in)"))
        s = s[:idx] + "if (in instanceof FileInputStream) in.close();\n        " + s[idx:]
    shim = scratch / src.name
    shim.write_text(s, encoding="utf-8")
    classes = scratch / "client"
    cp = os.pathsep.join(str(old / "build" / part) for part in ("classes", "stub_classes"))
    run([*JAVAC, "-cp", cp, "-d", classes, shim], scratch)
    return [*JAVA, "-cp", str(classes) + os.pathsep + cp, "-Dfixture=" + str(BUILD)]


def historical(args, work, test, ref, label, version):
    tmp = work / label
    tmp.mkdir()
    archive = subprocess.check_output(["git", "-C", args.repo, "archive", "--format=zip", ref])
    with zipfile.ZipFile(io.BytesIO(archive)) as z:
        z.extractall(tmp)
    original = (tmp / "version.json").read_bytes()
    check(original == (PKG / "legacy" / (ref[:7] + ".json")).read_bytes(), "wrong historical manifest")
    old = tmp / PKG.name
    run([sys.executable, "-B", old / "build_package.py"], tmp)
    src = old / "build/pkg_stage"
    check((src / "version.json").read_bytes() == original, "historical metadata mismatch")
    if args.published_jar and label == "commit-nav":
        jar = args.published_jar.read_bytes()
        check(sha(jar) == "700fdd370084644b1c7d30467639292da6ef7b58503181f13ca127896efc21bd", "wrong published JAR")
        (src / JAR).write_bytes(jar)
        print("Using the verified published 1.3.11 JAR as data")
    for script in src.rglob("*.sh"):
        script.chmod(0o755)
    run([*test, src, version], tmp)
    client = legacy_client(old, tmp)
    app = tmp / "app"
    shutil.copytree(src, app)
    for fault in ("missing", "cut", "bad", "normal"):
        out = run([*client, "-Dfault=" + fault, NAME + "CarrotBridgeMain", "update",
                   "GRT47", "HKG_5W_CarrotNavi", "main", app], tmp, 10 if fault == "normal" else 1)
        check(re.findall(r"^GET (.*)$", out, re.M) == ["version.json", "carrotbridge.jar"], out)
        if fault != "normal":
            for f in src.rglob("*"):
                if f.is_file():
                    check(f.read_bytes() == (app / f.relative_to(src)).read_bytes(), f)
    check((app / JAR).read_bytes() == (BUILD / "carrotbridge.jar").read_bytes(), "wrong JAR")
    check((app / (JAR + ".bak")).read_bytes() == (src / JAR).read_bytes(), "wrong legacy backup")
    check((app / "version.json").read_bytes() == (BUILD / "version.json").read_bytes(), "wrong legacy metadata")
    print(f"PASS {ref[:7]} legacy client disconnect, truncation, bad SHA, ordinary retry rc=10", flush=True)
    run([*test, "legacy", src, app], tmp)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--repo", type=Path, default=ROOT, help="Git repository with historical source objects")
    parser.add_argument("--published-jar", type=Path, help="Use the actual 9c0aa0e public JAR as rollback data")
    parser.add_argument("--scratch", type=Path, default=BUILD)
    parser.add_argument("--tls", action="store_true", help="Also check live GitHub TLS with the system trust store")
    args = parser.parse_args()
    work = Path(tempfile.mkdtemp(prefix="ota-", dir=args.scratch.resolve()))
    print("Test files", work, flush=True)
    verify_usb()
    test_shell(work)
    test_hook(work)
    cp = os.pathsep.join(str(BUILD / part) for part in ("classes", "stub_classes"))
    run([*JAVAC, "-cp", cp, "-d", work, PKG / "tests/OtaTest.java"], work)
    test = [*JAVA, "-cp", str(work) + os.pathsep + cp, NAME + "OtaTest", BUILD]
    if args.tls:
        run([*test, "tls"], work)
    for entry in HISTORY:
        historical(args, work, test, *entry)
    print("PASS all CarrotNavi OTA cases")


if __name__ == "__main__":
    main()
