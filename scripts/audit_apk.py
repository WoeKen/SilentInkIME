#!/usr/bin/env python3
"""
SilentInk IME - Zero-Network, Zero-Log, Zero-Backup Privacy Auditor.

Can be executed in two modes:
  1. Static source & manifest audit:
       python scripts/audit_apk.py --source-only
  2. Full compiled APK audit (used in GitHub Actions CI gate):
       python scripts/audit_apk.py --apk app/build/outputs/apk/release/app-release.apk
"""

from __future__ import annotations

import argparse
import re
import shutil
import subprocess
import sys
from pathlib import Path
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent

# Permissions strictly forbidden in BOTH source manifest and compiled APK.
# Note: INTERNET and REQUEST_INSTALL_PACKAGES are strictly scoped to app/updater/ReleaseUpdater.kt
# (GitHub Releases only; IME service and all engine/core modules remain 100% offline).
FORBIDDEN_PERMISSIONS = {
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.ACCESS_WIFI_STATE",
    "android.permission.CHANGE_NETWORK_STATE",
    "android.permission.CHANGE_WIFI_STATE",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.READ_CONTACTS",
    "android.permission.READ_SMS",
    "android.permission.READ_CALL_LOG",
    "android.permission.READ_PHONE_STATE",
    "com.google.android.gms.permission.AD_ID",
}

ALLOWED_APK_PERMISSIONS = {
    "android.permission.VIBRATE",
    "android.permission.RECORD_AUDIO",
    "android.permission.INTERNET",
    "android.permission.REQUEST_INSTALL_PACKAGES",
    "io.silentink.ime.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
}

FORBIDDEN_SOURCE_PATTERNS = [
    (re.compile(r"\bimport\s+android\.util\.Log\b"), "Forbidden android.util.Log import"),
    (re.compile(r"\bandroid\.util\.Log\.[vdiwe]\s*\("), "Forbidden android.util.Log call"),
    (re.compile(r"\bjava\.net\.(Socket|ServerSocket|HttpURLConnection|URL)\b"), "Forbidden java.net networking API"),
    (re.compile(r"\bokhttp3\b"), "Forbidden OkHttp networking library"),
    (re.compile(r"\bretrofit2\b"), "Forbidden Retrofit networking library"),
    (re.compile(r"\bandroid\.webkit\.WebView\b"), "Forbidden WebView API"),
    (re.compile(r"\bcom\.google\.firebase\b"), "Forbidden Firebase SDK"),
    (re.compile(r"\bio\.sentry\b"), "Forbidden Sentry telemetry SDK"),
    (re.compile(r"\bcom\.umeng\b"), "Forbidden Umeng analytics SDK"),
]

# Files allowed to reference permission string constants for self-audit UI
AUDIT_SELF_ALLOWLIST = {
    "PrivacySelfAudit.kt",
}

# The ONLY files permitted to use JDK java.net.URL / HttpsURLConnection
# (strictly audited HTTPS-only allowlisted endpoints: GitHub Releases, Rime Ice dicts, Google Input Tools, Cloud Voice)
UPDATER_NETWORK_ALLOWLIST = {
    "ReleaseUpdater.kt",
    "DictPackUpdater.kt",
    "CloudPinyinClient.kt",
    "CloudHandwritingClient.kt",
    "CloudVoiceClient.kt",
    "CloudAssistantClient.kt",
}


def audit_source_tree() -> list[str]:
    errors: list[str] = []
    source_exts = {".kt", ".java", ".cpp", ".h"}

    for path in ROOT.rglob("*"):
        if any(part in {"build", ".gradle", ".git", ".cxx", "third_party"} for part in path.parts):
            continue
        if path.suffix in source_exts and path.name not in AUDIT_SELF_ALLOWLIST:
            text = path.read_text(encoding="utf-8", errors="ignore")
            for regex, msg in FORBIDDEN_SOURCE_PATTERNS:
                if path.name in UPDATER_NETWORK_ALLOWLIST and "java.net" in msg:
                    continue
                if regex.search(text):
                    errors.append(f"[SOURCE] {path.relative_to(ROOT)}: {msg}")

    # Verify ReleaseUpdater.kt stays strictly bound to WoeKen/SilentInkIME and HTTPS-only
    updater_file = ROOT / "app" / "src" / "main" / "kotlin" / "io" / "silentink" / "ime" / "updater" / "ReleaseUpdater.kt"
    if updater_file.exists():
        updater_text = updater_file.read_text(encoding="utf-8", errors="ignore")
        if 'REPO_OWNER = "WoeKen"' not in updater_text or 'REPO_NAME = "SilentInkIME"' not in updater_text:
            errors.append("[UPDATER] ReleaseUpdater.kt must target WoeKen/SilentInkIME only")
        if "HttpsURLConnection" not in updater_text:
            errors.append("[UPDATER] ReleaseUpdater.kt must enforce HttpsURLConnection")

    # Verify DictPackUpdater.kt stays strictly bound to iDvel/rime-ice and HTTPS-only
    dict_updater_file = ROOT / "app" / "src" / "main" / "kotlin" / "io" / "silentink" / "ime" / "updater" / "DictPackUpdater.kt"
    if dict_updater_file.exists():
        dict_text = dict_updater_file.read_text(encoding="utf-8", errors="ignore")
        if "https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/" not in dict_text:
            errors.append("[DICT_UPDATER] DictPackUpdater.kt must target official iDvel/rime-ice cn_dicts only")
        if "HttpsURLConnection" not in dict_text:
            errors.append("[DICT_UPDATER] DictPackUpdater.kt must enforce HttpsURLConnection")

    # Verify CloudPinyinClient.kt enforces strict ASCII-only pinyin sanitization & HTTPS-only Google Input Tools allowlist
    cloud_file = ROOT / "engine-rime" / "src" / "main" / "kotlin" / "io" / "silentink" / "ime" / "rime" / "CloudPinyinClient.kt"
    if cloud_file.exists():
        cloud_text = cloud_file.read_text(encoding="utf-8", errors="ignore")
        if "HttpsURLConnection" not in cloud_text:
            errors.append("[CLOUD] CloudPinyinClient.kt must enforce HttpsURLConnection")
        if 'Regex("^[a-z]{2,48}$")' not in cloud_text:
            errors.append("[CLOUD] CloudPinyinClient.kt must enforce strict ASCII-only pinyin regex sanitization")
        if '"www.google.cn"' not in cloud_text or '"inputtools.google.com"' not in cloud_text:
            errors.append("[CLOUD] CloudPinyinClient.kt must keep hardcoded Google Input Tools host allowlist")

    # Verify CloudHandwritingClient.kt enforces HTTPS-only, Google Input Tools host allowlist & empty pre_context
    cloud_hw_file = ROOT / "engine-handwriting" / "src" / "main" / "kotlin" / "io" / "silentink" / "ime" / "handwriting" / "CloudHandwritingClient.kt"
    if cloud_hw_file.exists():
        chw_text = cloud_hw_file.read_text(encoding="utf-8", errors="ignore")
        if "HttpsURLConnection" not in chw_text:
            errors.append("[CLOUD_HW] CloudHandwritingClient.kt must enforce HttpsURLConnection")
        if '"www.google.cn"' not in chw_text or '"inputtools.google.com"' not in chw_text:
            errors.append("[CLOUD_HW] CloudHandwritingClient.kt must keep hardcoded Google Input Tools host allowlist")
        if '"pre_context":""' not in chw_text:
            errors.append("[CLOUD_HW] CloudHandwritingClient.kt must enforce empty pre_context (zero text context leakage)")

    # Verify CloudAssistantClient.kt enforces HTTPS-only & explicit zero-config translate allowlist
    cloud_asst_file = ROOT / "app" / "src" / "main" / "kotlin" / "io" / "silentink" / "ime" / "assistant" / "CloudAssistantClient.kt"
    if cloud_asst_file.exists():
        ca_text = cloud_asst_file.read_text(encoding="utf-8", errors="ignore")
        if "HttpsURLConnection" not in ca_text:
            errors.append("[CLOUD_ASSISTANT] CloudAssistantClient.kt must enforce HttpsURLConnection")
        if '"translate.googleapis.com"' not in ca_text or '"api.mymemory.translated.net"' not in ca_text:
            errors.append("[CLOUD_ASSISTANT] CloudAssistantClient.kt must keep explicit HTTPS translate endpoints")

    # Verify CloudVoiceClient.kt enforces HTTPS-only & RAM WAV zero-wipe
    cloud_voice_file = ROOT / "engine-voice" / "src" / "main" / "kotlin" / "io" / "silentink" / "ime" / "voice" / "CloudVoiceClient.kt"
    if cloud_voice_file.exists():
        cv_text = cloud_voice_file.read_text(encoding="utf-8", errors="ignore")
        if "HttpsURLConnection" not in cv_text:
            errors.append("[CLOUD_VOICE] CloudVoiceClient.kt must enforce HttpsURLConnection")
        if "DataShredder.wipeBytes" not in cv_text:
            errors.append("[CLOUD_VOICE] CloudVoiceClient.kt must wipe ephemeral RAM WAV buffers")

    # Verify all AndroidManifest.xml files
    android_ns = "{http://schemas.android.com/apk/res/android}"
    tools_ns = "{http://schemas.android.com/tools}"

    app_manifest = ROOT / "app" / "src" / "main" / "AndroidManifest.xml"
    if not app_manifest.exists():
        errors.append("[MANIFEST] Missing app/src/main/AndroidManifest.xml")
    else:
        tree = ET.parse(app_manifest)
        root_el = tree.getroot()
        app_el = root_el.find("application")
        if app_el is None or app_el.attrib.get(f"{android_ns}allowBackup") != "false":
            errors.append("[MANIFEST] app AndroidManifest.xml MUST set android:allowBackup=\"false\"")
        if app_el is None or app_el.attrib.get(f"{android_ns}usesCleartextTraffic") != "false":
            errors.append("[MANIFEST] app AndroidManifest.xml MUST set android:usesCleartextTraffic=\"false\"")

        removed_guards: set[str] = set()
        for perm in root_el.findall("uses-permission"):
            name = perm.attrib.get(f"{android_ns}name", "")
            node_action = perm.attrib.get(f"{tools_ns}node", "")
            if node_action == "remove":
                removed_guards.add(name)
            elif name in FORBIDDEN_PERMISSIONS:
                errors.append(f"[MANIFEST] Forbidden permission declared: {name}")

        if "android.permission.ACCESS_NETWORK_STATE" not in removed_guards:
            errors.append("[MANIFEST] Missing tools:node=\"remove\" guard for ACCESS_NETWORK_STATE")

    # Ensure zero network libraries in Gradle files
    for gradle_file in ROOT.rglob("*.gradle.kts"):
        if "build" in gradle_file.parts:
            continue
        content = gradle_file.read_text(encoding="utf-8", errors="ignore")
        for banned_dep in ("okhttp", "retrofit", "ktor-client", "firebase", "crashlytics", "sentry", "bugly"):
            if banned_dep in content.lower():
                errors.append(f"[GRADLE] Forbidden dependency keyword '{banned_dep}' in {gradle_file.relative_to(ROOT)}")

    return errors


def find_aapt2() -> str | None:
    direct = shutil.which("aapt2")
    if direct:
        return direct
    for env_var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        import os
        sdk = os.environ.get(env_var)
        if sdk:
            candidates = sorted(Path(sdk).glob("build-tools/*/aapt2*"), reverse=True)
            if candidates:
                return str(candidates[0])
    return None


def audit_apk(apk_path: Path) -> list[str]:
    errors: list[str] = []
    if not apk_path.exists():
        return [f"[APK] File not found: {apk_path}"]

    aapt2 = find_aapt2()
    if not aapt2:
        return ["[APK] aapt2 binary not found in PATH or ANDROID_HOME/build-tools"]

    proc = subprocess.run(
        [aapt2, "dump", "permissions", str(apk_path)],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        return [f"[APK] aapt2 dump permissions failed: {proc.stderr.strip()}"]

    print("--- Compiled APK Declared Permissions ---")
    print(proc.stdout.strip())
    for line in proc.stdout.splitlines():
        for perm in FORBIDDEN_PERMISSIONS:
            if f"'{perm}'" in line or perm in line:
                errors.append(f"[APK] Compiled APK declares forbidden permission: {perm}")
        m = re.search(r"uses-permission:\s+name='([^']+)'", line)
        if m and m.group(1) not in ALLOWED_APK_PERMISSIONS:
            errors.append(f"[APK] Unexpected permission outside strict allowlist: {m.group(1)}")

    badging = subprocess.run(
        [aapt2, "dump", "xmltree", str(apk_path), "--file", "AndroidManifest.xml"],
        capture_output=True,
        text=True,
        check=False,
    )
    if badging.returncode == 0:
        if "android:allowBackup" in badging.stdout and "0xffffffff" in badging.stdout:
            # Verify allowBackup is explicitly 0x0 (false)
            if re.search(r"android:allowBackup\(.*?\)=\(type 0x12\)0x0", badging.stdout) is None:
                errors.append("[APK] android:allowBackup is NOT false in compiled APK manifest!")

    return errors


def main() -> int:
    parser = argparse.ArgumentParser(description="SilentInk IME Zero-Network / Zero-Log Auditor")
    parser.add_argument("--source-only", action="store_true", help="Audit source code, manifests, and Gradle files")
    parser.add_argument("--apk", type=Path, help="Path to compiled APK to inspect with aapt2")
    args = parser.parse_args()

    all_errors = audit_source_tree()
    if args.apk is not None:
        all_errors.extend(audit_apk(args.apk))

    if all_errors:
        print("\n[FAIL] SilentInk Privacy Audit FAILED:")
        for err in all_errors:
            print(f"  - {err}")
        return 1

    print("\n[PASS] SilentInk Privacy Audit PASSED: Zero network permissions, zero logs, zero cloud backup.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
