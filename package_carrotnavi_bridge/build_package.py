#!/usr/bin/env python3
"""Build NEMESIS install package, DEX jar, version.json, and USB bundle for HKG_5W_CarrotNavi."""
from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import zipfile
from pathlib import Path

BASE_DIR = Path(__file__).resolve().parent
REPO_ROOT = BASE_DIR.parent
BUILD_DIR = BASE_DIR / "build"
STUB_CLASSES_DIR = BUILD_DIR / "stub_classes"
CLASSES_DIR = BUILD_DIR / "classes"
DEX_DIR = BUILD_DIR / "dex"
PKG_STAGE_DIR = BUILD_DIR / "pkg_stage"
USB_ROOT_DIR = BUILD_DIR / "usb_root"

OUTER_ZIP_PATH = REPO_ROOT / "HKG_5W_CarrotNavi_USB.zip"
VERSION_JSON_PATH = REPO_ROOT / "version.json"

BRIDGE_VERSION = "1.3.12"
GITHUB_OWNER = "GRT47"
GITHUB_REPO = "HKG_5W_CarrotNavi"
GITHUB_BRANCH = "main"


def find_javac() -> str:
    javac = shutil.which("javac")
    if javac:
        return javac
    candidates = [
        r"C:\Program Files\Eclipse Adoptium\jdk-17.0.19.10-hotspot\bin\javac.exe",
        r"C:\Program Files\Android\Android Studio\jbr\bin\javac.exe",
    ]
    for c in candidates:
        if os.path.exists(c):
            return c
    raise RuntimeError("javac not found in PATH or standard locations")


def find_java() -> str:
    java = shutil.which("java")
    if java:
        return java
    javac = find_javac()
    return str(Path(javac).with_name("java.exe" if os.name == "nt" else "java"))


def find_d8() -> str:
    d8 = shutil.which("d8") or shutil.which("d8.bat")
    if d8:
        return d8
    sdk_roots = [
        os.environ.get("ANDROID_HOME", ""),
        os.environ.get("ANDROID_SDK_ROOT", ""),
        os.path.expanduser(r"~\AppData\Local\Android\Sdk"),
        "/usr/local/lib/android/sdk",
        "/usr/lib/android-sdk",
    ]
    for root in sdk_roots:
        if not root or not os.path.isdir(root):
            continue
        bt_dir = Path(root) / "build-tools"
        if bt_dir.is_dir():
            for ver_dir in sorted(bt_dir.iterdir(), reverse=True):
                for name in ("d8.bat", "d8"):
                    cand = ver_dir / name
                    if cand.is_file():
                        return str(cand)
    raise RuntimeError("Android SDK d8 not found")


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def require_lf(path: Path) -> bytes:
    raw = path.read_bytes()
    if b"\r" in raw:
        raise RuntimeError(f"Use the repository LF checkout for {path}")
    return raw


def _clean_md_inline(text: str) -> str:
    text = re.sub(r":[a-zA-Z0-9_+-]+:", "", text)
    text = text.replace("**", "").replace("`", "")
    return re.sub(r"\s{2,}", " ", text).strip()


def extract_release_notes(changelog_path: Path) -> str:
    """Convert changelog/vX.Y.Z.md into clean structured lines for the OTA update popup."""
    if not changelog_path.is_file():
        return ""
    out_lines: list[str] = []
    for raw_line in changelog_path.read_text(encoding="utf-8").splitlines():
        if not raw_line.strip():
            continue
        stripped = raw_line.strip()
        if stripped.startswith("# ") or stripped == "---":
            continue
        if stripped.startswith("## "):
            heading = _clean_md_inline(stripped[3:])
            if heading:
                out_lines.append(f"[{heading}]")
            continue
        leading_spaces = len(raw_line) - len(raw_line.lstrip(" "))
        if stripped.startswith("- ") or stripped.startswith("* "):
            body = _clean_md_inline(stripped[2:])
            if body:
                if leading_spaces >= 2:
                    out_lines.append(f"  - {body}")
                else:
                    out_lines.append(f"• {body}")
            continue
        cleaned = _clean_md_inline(stripped)
        if cleaned:
            out_lines.append(cleaned)
    return "\n".join(out_lines)


def _parse_uleb128(data: bytes, off: int) -> tuple[int, int]:
    val = 0
    shift = 0
    while True:
        b = data[off]
        off += 1
        val |= (b & 0x7F) << shift
        if (b & 0x80) == 0:
            return val, off
        shift += 7


def verify_dex_classes(dex_bytes: bytes) -> None:
    """Verify DEX 035 defines only com.hkg.carrotbridge.* classes (no leaked android.* stubs)."""
    if dex_bytes[:8] != b"dex\n035\x00":
        raise RuntimeError(f"Unexpected DEX magic header: {dex_bytes[:8]!r} (expected b'dex\\n035\\x00')")
    hdr = struct.unpack_from("<8sI20sIIIIIIIIIIIIIIIIII", dex_bytes, 0)
    str_cnt, str_off = hdr[9], hdr[10]
    type_cnt, type_off = hdr[11], hdr[12]
    cls_cnt, cls_off = hdr[19], hdr[20]

    strings = []
    for i in range(str_cnt):
        soff = struct.unpack_from("<I", dex_bytes, str_off + i * 4)[0]
        _, pos = _parse_uleb128(dex_bytes, soff)
        end = dex_bytes.find(b"\x00", pos)
        strings.append(dex_bytes[pos:end].decode("utf-8", errors="replace"))

    types = [strings[struct.unpack_from("<I", dex_bytes, type_off + i * 4)[0]] for i in range(type_cnt)]
    defined = set()
    for i in range(cls_cnt):
        c_idx = struct.unpack_from("<I", dex_bytes, cls_off + i * 32)[0]
        cname = types[c_idx]
        if not cname.startswith("Lcom/hkg/carrotbridge/"):
            raise RuntimeError(f"Stub or unexpected class leaked into classes.dex: {cname}")
        defined.add(cname)

    if "Landroid/location/IGpsStatusListener$Stub;" not in types or "Landroid/location/IGpsStatusListener$Stub;" in defined:
        raise RuntimeError("IGpsStatusListener$Stub must be referenced externally, not defined in DEX")


PANEL_SHA = "b87310dc9f505b9962b02b7496221af6f6d9e1cc05fb3b690ea969b82d30e760"
PANEL_SIZE = 107268
AUTHOR_SHA = "770b42026fce5655f1524f1058406cfa83653c1511aa7f61f3f9a7dd358f0eb4"
APK_CERT_SHA = "876f02f4d1d5869fa7a5ec06bdbe3d81cc4dc4e7ad3ecf9c89089b478fe66e9a"
OTA_FILES = ["NEMESIS.data", "config/bridge_config.json", "scripts/post.sh",
             "scripts/preun.sh", "scripts/tbt-dump.sh", "bin/launch.sh", "svc/bridge-daemon.sh"]


def pack(zf, name, data):
    # Avoid machine-dependent ZIP timestamps, permissions, host OS and compression.
    info = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
    info.create_system = 3
    info.external_attr = (0o100755 if name.endswith(".sh") else 0o100644) << 16
    zf.writestr(info, data)


def descriptor(data):
    return {"size": len(data), "sha256": sha256_bytes(data)}


def manifest(jar, sign):
    repo = f"https://github.com/{GITHUB_OWNER}/{GITHUB_REPO}"
    base = f"{repo}/releases/download/v{BRIDGE_VERSION}/"
    panel = json.loads((REPO_ROOT / "package_hmgapi_panel/mod.json").read_text(encoding="utf-8"))
    if panel["version"] != "1.2.2":
        raise RuntimeError("Review and verify the new signed panel before changing the release pin")
    doc = {
        "version": BRIDGE_VERSION, "package": "carrotnavi.bridge", "branch": GITHUB_BRANCH,
        "repository": repo + ".git",
        "release_jar_url": base + "carrotbridge.jar",
        "jar_sha256_url": base + "carrotbridge.jar.sha256",
        "release_panel_version": panel["version"],
        "release_panel_zip_url": base + "carrotbridge-panel.zip",
        "panel_sha256_url": base + "carrotbridge-panel.zip.sha256",
        "jar": descriptor(jar), "panel": {"size": PANEL_SIZE, "sha256": PANEL_SHA},
        # Old clients MUST use their strict file verifier for just the JAR. Do not
        # expose the old optional sidecar fields (short hashes / ignored panel errors).
        "bootstrap": {"bin/carrotbridge.jar": {"remote": base + "carrotbridge.jar", "sha256": sha256_bytes(jar)}},
        "files": {name: descriptor((BASE_DIR / name).read_bytes()) for name in OTA_FILES},
        "release_notes": extract_release_notes(REPO_ROOT / "changelog" / f"v{BRIDGE_VERSION}.md"),
    }
    if not doc["release_notes"]:
        raise RuntimeError("Missing release notes")
    payload = json.dumps(doc, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    if sign:
        # Explicit, offline release preparation only. No key creation or key material in CI.
        from cryptography.hazmat.primitives import hashes, serialization
        from cryptography.hazmat.primitives.asymmetric import ec
        key = Path.home() / ".hmgapi_keys/carrotbridge_author.key"
        pub = base64.b64decode(key.with_suffix(".key.pub").read_bytes().strip(), validate=True)
        if sha256_bytes(pub) != AUTHOR_SHA:
            raise RuntimeError("Unrecognized existing HMG author")
        private = serialization.load_der_private_key(base64.b64decode(key.read_bytes().strip(), validate=True), None)
        data = b"carrotnavi.bridge:main:ota-v1\n" + payload
        signature = private.sign(data, ec.ECDSA(hashes.SHA256()))
        serialization.load_der_public_key(pub).verify(signature, data, ec.ECDSA(hashes.SHA256()))
        wire = payload[:-1] + b',"signature":"' + signature.hex().encode() + b'"}\n'
    else:
        wire = VERSION_JSON_PATH.read_bytes()
        if not wire.startswith(payload[:-1] + b',"signature":"'):
            raise RuntimeError("Build differs from signed version.json. Check D8/JDK and source. Do not publish.")
    path = BUILD_DIR / "version.json"
    path.write_bytes(wire)
    java_cp = os.pathsep.join(map(str, [CLASSES_DIR, STUB_CLASSES_DIR]))
    subprocess.run([find_java(), "-cp", java_cp, "com.hkg.carrotbridge.OtaManifest",
                    str(path), str(BUILD_DIR / "carrotbridge.jar")], check=True)
    if sign:
        VERSION_JSON_PATH.write_bytes(wire)
    return wire


def verify_panel(path, d8):
    data = path.read_bytes()
    if len(data) != PANEL_SIZE or sha256_bytes(data) != PANEL_SHA:
        raise RuntimeError("Panel differs from the published 1.2.2 package")
    stage = BUILD_DIR / "panel-check"
    with zipfile.ZipFile(path) as zf:
        zf.extractall(stage)
    meta = json.loads((stage / "META-HMGAPI/manifest.json").read_bytes())
    if sha256_bytes(base64.b64decode(meta["key"])) != AUTHOR_SHA or meta["version"] != "1.2.2" or meta["id"] != "carrotbridge-panel":
        raise RuntimeError("Panel author or identity mismatch")
    signer = REPO_ROOT / "package_hmgapi_panel/signer/HmgModSigner.java"
    subprocess.run([find_javac(), "--release", "8", "-encoding", "UTF-8", "-d", str(BUILD_DIR), str(signer)], check=True)
    subprocess.run([find_java(), "-cp", str(BUILD_DIR), "HmgModSigner", "verify", str(stage)], check=True)
    apktool = Path(d8).with_name("apksigner.bat" if os.name == "nt" else "apksigner")
    out = subprocess.check_output([str(apktool), "verify", "--min-sdk-version", "19", "--verbose",
                                  "--print-certs", str(stage / "app/CarrotPanel.apk")])
    if b"Verified using v1 scheme (JAR signing): true" not in out or APK_CERT_SHA.encode() not in out:
        raise RuntimeError("Panel APK signing certificate or v1 verification failed")
    (BUILD_DIR / "carrotbridge-panel.zip").write_bytes(data)
    (BUILD_DIR / "carrotbridge-panel.zip.sha256").write_bytes(f"{PANEL_SHA}  carrotbridge-panel.zip\n".encode())


def build(sign=False, panel=None) -> None:
    if BUILD_DIR.exists():
        import time
        archive = BASE_DIR / "out"
        archive.mkdir(exist_ok=True)
        BUILD_DIR.rename(archive / ("build-" + str(time.time_ns())))
    STUB_CLASSES_DIR.mkdir(parents=True, exist_ok=True)
    CLASSES_DIR.mkdir(parents=True, exist_ok=True)
    DEX_DIR.mkdir(parents=True, exist_ok=True)
    PKG_STAGE_DIR.mkdir(parents=True, exist_ok=True)
    USB_ROOT_DIR.mkdir(parents=True, exist_ok=True)

    # 1. Check LF line endings on all source scripts/configs
    source_files = OTA_FILES
    for rel in source_files:
        require_lf(BASE_DIR / rel)

    # 1b. Verify NEMESIS.data separates descriptor schema version (<= 1.3) from package-version
    nemesis_data = (BASE_DIR / "NEMESIS.data").read_text(encoding="utf-8")
    m_schema = re.search(r"^version=([0-9.]+)$", nemesis_data, re.MULTILINE)
    m_pkgver = re.search(r"^package-version=([0-9.]+)$", nemesis_data, re.MULTILINE)
    if not m_schema or tuple(int(x) for x in m_schema.group(1).split(".")) > (1, 3):
        raise RuntimeError(
            f"NEMESIS.data version= must be schema version <= 1.3 (found {m_schema.group(1) if m_schema else 'missing'})"
        )
    if not m_pkgver or m_pkgver.group(1) != BRIDGE_VERSION:
        raise RuntimeError(
            f"NEMESIS.data package-version= must match BRIDGE_VERSION {BRIDGE_VERSION} "
            f"(found {m_pkgver.group(1) if m_pkgver else 'missing'})"
        )

    main = (BASE_DIR / "src_java/com/hkg/carrotbridge/CarrotBridgeMain.java").read_text(encoding="utf-8")
    if f'BRIDGE_VERSION = "{BRIDGE_VERSION}";' not in main:
        raise RuntimeError("Java and package versions differ")

    # 3. Compile compile-only Android stubs, then application Java sources (Java 8 target -> Android API 19 DEX)
    javac = find_javac()
    java = find_java()
    d8 = find_d8()
    stub_sources = [str(p) for p in sorted((BASE_DIR / "src_stub").rglob("*.java"))]
    java_sources = [str(p) for p in sorted((BASE_DIR / "src_java").rglob("*.java"))]

    subprocess.run(
        [javac, "--release", "8", "-encoding", "UTF-8", "-d", str(STUB_CLASSES_DIR), *stub_sources],
        check=True,
    )
    subprocess.run(
        [javac, "--release", "8", "-encoding", "UTF-8", "-cp", str(STUB_CLASSES_DIR), "-d", str(CLASSES_DIR), *java_sources],
        check=True,
    )

    # 4. Run host self-test suite on compiled classes (+ stubs on host classpath)
    subprocess.run(
        [java, "-cp", f"{CLASSES_DIR}{os.pathsep}{STUB_CLASSES_DIR}", "com.hkg.carrotbridge.CarrotBridgeMain", "test-self"],
        check=True,
    )

    # 5. Convert app .class files to Dalvik DEX (--min-api 19 -> DEX 035; stubs stay classpath-only)
    # Bundle .class files into a jar first so d8.bat never hits Windows cmd.exe's 8191-char limit.
    class_files = sorted(CLASSES_DIR.rglob("*.class"))
    classes_jar = BUILD_DIR / "app_classes.jar"
    with zipfile.ZipFile(classes_jar, "w", compression=zipfile.ZIP_STORED) as zf:
        for p in class_files:
            arcname = p.relative_to(CLASSES_DIR).as_posix()
            zinfo = zipfile.ZipInfo(arcname, date_time=(2026, 1, 1, 0, 0, 0))
            zinfo.compress_type = zipfile.ZIP_STORED
            zf.writestr(zinfo, p.read_bytes())
    subprocess.run(
        [d8, "--min-api", "19", "--no-desugaring", "--classpath", str(STUB_CLASSES_DIR), "--output", str(DEX_DIR), str(classes_jar)],
        check=True,
    )

    classes_dex = DEX_DIR / "classes.dex"
    dex_bytes = classes_dex.read_bytes()
    verify_dex_classes(dex_bytes)

    jar_path = BUILD_DIR / "carrotbridge.jar"
    with zipfile.ZipFile(jar_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        pack(zf, "classes.dex", dex_bytes)
        for rel in OTA_FILES:
            pack(zf, "ota/" + rel, (BASE_DIR / rel).read_bytes())
        # The legacy client backs up the JAR but overwrites version.json.
        for commit in ("87ac8f1", "c55c259", "9c0aa0e"):
            rel = "legacy/" + commit + ".json"
            pack(zf, rel, (BASE_DIR / rel).read_bytes())

    if panel:
        verify_panel(panel, d8)
    version_bytes = manifest(jar_path.read_bytes(), sign)

    jar_sha = sha256_bytes(jar_path.read_bytes())
    (BUILD_DIR / "carrotbridge.jar.sha256").write_bytes(f"{jar_sha}  carrotbridge.jar\n".encode("utf-8"))

    # 6. Stage NEMESIS package files
    for rel in source_files:
        src = BASE_DIR / rel
        dst = PKG_STAGE_DIR / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)

    (PKG_STAGE_DIR / "version.json").write_bytes(version_bytes)
    stage_jar = PKG_STAGE_DIR / "bin" / "carrotbridge.jar"
    stage_jar.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(jar_path, stage_jar)

    # 7. Build inner NEMESIS package zip (packages/carrotnavi.bridge.zip)
    inner_zip_path = USB_ROOT_DIR / "packages" / "carrotnavi.bridge.zip"
    inner_zip_path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(inner_zip_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for file_path in sorted(PKG_STAGE_DIR.rglob("*")):
            if file_path.is_file():
                arcname = file_path.relative_to(PKG_STAGE_DIR).as_posix()
                pack(zf, arcname, file_path.read_bytes())

    # 8. Build USB root descriptor (usb_root/NEMESIS.data)
    usb_meta = (
        "[nemesis]\n"
        "version=1.0\n"
        "type=install\n"
        "path=packages/carrotnavi.bridge.zip\n"
    )
    (USB_ROOT_DIR / "NEMESIS.data").write_bytes(usb_meta.encode("utf-8"))

    # 9. Build outer USB bundle zip (HKG_5W_CarrotNavi_USB.zip)
    with zipfile.ZipFile(OUTER_ZIP_PATH, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for file_path in sorted(USB_ROOT_DIR.rglob("*")):
            if file_path.is_file():
                arcname = file_path.relative_to(USB_ROOT_DIR).as_posix()
                pack(zf, arcname, file_path.read_bytes())

    print(f"Built DEX jar:       {jar_path} ({jar_path.stat().st_size} bytes, sha256={jar_sha[:16]}...)")
    print(f"Built inner package: {inner_zip_path} ({inner_zip_path.stat().st_size} bytes)")
    print(f"Built USB bundle:    {OUTER_ZIP_PATH} ({OUTER_ZIP_PATH.stat().st_size} bytes)")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--panel", type=Path, help="Published 1.2.2 panel ZIP, required for release")
    parser.add_argument("--sign-ota", action="store_true", help="Sign with the existing trusted HMG author")
    args = parser.parse_args()
    if args.sign_ota and not args.panel:
        parser.error("--sign-ota requires --panel")
    build(args.sign_ota, args.panel)
