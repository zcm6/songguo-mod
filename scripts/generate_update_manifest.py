#!/usr/bin/env python3
"""
Cross-platform update manifest generator for Songguo-SONG Mod (com.songguomusic.app.mod).

Works on both Linux/macOS (e.g. GitHub Actions) and Windows:
1. Inspects the signed Release APK via Android SDK `aapt2` (packageName, versionCode,
   versionName, minSdk) and `apksigner` (signing certificate SHA-256).
2. Cross-checks the APK signing certificate against `RELEASE_CERTIFICATE_SHA256` in
   `app/src/main/java/com/songguomusic/app/update/UpdateSupport.kt`.
3. Optionally verifies that the release Git tag matches `v<versionName>` (`--expected-tag`).
4. Validates all constraints enforced by `UpdatePolicy.parse()` and writes
   `update-songguomusic.json` + renamed `SONG-v<versionName>.apk` into `--out-dir`.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_APK_PATH = REPO_ROOT / "app" / "build" / "outputs" / "apk" / "release" / "app-release.apk"
UPDATE_SUPPORT_KT = (
    REPO_ROOT
    / "app"
    / "src"
    / "main"
    / "java"
    / "com"
    / "songguomusic"
    / "app"
    / "update"
    / "UpdateSupport.kt"
)

EXPECTED_PACKAGE_NAME = "com.songguomusic.app.mod"
RELEASES_BASE_URL = "https://github.com/zcm6/songguo-mod/releases"
BACKUP_LANZOU_URL = "https://wwbaj.lanzouw.com/b01jtmjx0f"
BACKUP_LANZOU_CODE = "ljhzcm999"
MAX_APK_BYTES = 200 * 1024 * 1024
MAX_MANIFEST_BYTES = 64 * 1024
MAX_RELEASE_NOTES_CHARS = 12_000
VERSION_NAME_RE = re.compile(r"^[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z]+(?:\.[0-9A-Za-z]+)*)?$")
SHA256_HEX_RE = re.compile(r"^[a-f0-9]{64}$")
AAPT2_MIN_SDK_RE = re.compile(r"(?m)^(?:minSdkVersion|sdkVersion):'(\d+)'")
APKSIGNER_CERT_SHA256_RE = re.compile(
    r"(?m)^(?:Signer #\d+|V\d+(?:\.\d+)? Signer(?:\s*#\d+)?:?)\s+certificate SHA-256 digest:\s*([a-fA-F0-9]{64})\s*$"
)


def utf16_code_unit_len(text: str) -> int:
    """Count UTF-16 code units to match Kotlin/JVM String.length."""
    return len(text.encode("utf-16-le")) // 2


def resolve_android_sdk(explicit_sdk: Path | None = None, env: dict[str, str] | None = None) -> Path:
    if explicit_sdk is not None:
        return explicit_sdk.expanduser().resolve()
    source_env = env if env is not None else os.environ
    for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        raw = source_env.get(key, "").strip()
        if raw:
            return Path(raw).expanduser().resolve()
    raise FileNotFoundError(
        "Android SDK path not found. Set ANDROID_HOME / ANDROID_SDK_ROOT or pass --android-sdk."
    )


def find_tool_binary(build_tools_dir: Path, names: tuple[str, ...]) -> Path | None:
    for name in names:
        candidate = build_tools_dir / name
        if candidate.is_file():
            return candidate
    return None


def aapt2_candidate_names(is_windows: bool | None = None) -> tuple[str, ...]:
    win = (os.name == "nt") if is_windows is None else is_windows
    return ("aapt2.exe", "aapt2") if win else ("aapt2",)


def apksigner_candidate_names(is_windows: bool | None = None) -> tuple[str, ...]:
    win = (os.name == "nt") if is_windows is None else is_windows
    return ("apksigner.bat", "apksigner.exe", "apksigner") if win else ("apksigner",)


def build_tools_version_key(path: Path) -> tuple[tuple[int, ...], int, str]:
    base, sep, suffix = path.name.partition("-")
    nums = tuple(int(x) for x in re.findall(r"\d+", base)) or (0,)
    is_stable = 1 if not sep else 0
    return (nums, is_stable, suffix)


def find_latest_build_tools_dir(android_sdk: Path, is_windows: bool | None = None) -> Path:
    bt_root = android_sdk / "build-tools"
    if not bt_root.is_dir():
        raise FileNotFoundError(f"Android SDK build-tools directory not found: {bt_root}")
    aapt2_names = aapt2_candidate_names(is_windows=is_windows)
    candidates = [
        p
        for p in bt_root.iterdir()
        if p.is_dir() and find_tool_binary(p, aapt2_names) is not None
    ]
    if not candidates:
        raise FileNotFoundError(f"No build-tools version containing aapt2 found under: {bt_root}")
    return sorted(candidates, key=build_tools_version_key)[-1]


def parse_expected_cert_sha256(update_support_kt: Path = UPDATE_SUPPORT_KT) -> str:
    if not update_support_kt.is_file():
        raise FileNotFoundError(f"Missing UpdateSupport.kt: {update_support_kt}")
    text = update_support_kt.read_text(encoding="utf-8")
    m = re.search(r'RELEASE_CERTIFICATE_SHA256\s*=\s*"([a-fA-F0-9]{64})"', text)
    if not m:
        raise ValueError(f"Could not parse RELEASE_CERTIFICATE_SHA256 from {update_support_kt}")
    return m.group(1).lower()


def run_tool(cmd: list[str], env: dict[str, str]) -> str:
    proc = subprocess.run(
        cmd,
        cwd=str(REPO_ROOT),
        text=True,
        encoding="utf-8",
        errors="replace",
        capture_output=True,
        env=env,
    )
    if proc.returncode != 0:
        detail = (proc.stderr or proc.stdout or "").strip()
        raise RuntimeError(f"Command failed (exit={proc.returncode}): {' '.join(cmd)}\n{detail}")
    return proc.stdout


def parse_aapt2_badging(out: str) -> dict[str, object]:
    pkg_m = re.search(
        r"package:\s+name='([^']+)'\s+versionCode='(\d+)'\s+versionName='([^']+)'",
        out,
    )
    if not pkg_m:
        raise ValueError("aapt2 output missing package / versionCode / versionName")
    sdk_m = AAPT2_MIN_SDK_RE.search(out)
    if not sdk_m:
        raise ValueError("aapt2 output missing minSdkVersion / sdkVersion")
    return {
        "packageName": pkg_m.group(1),
        "versionCode": int(pkg_m.group(2)),
        "versionName": pkg_m.group(3),
        "minSdk": int(sdk_m.group(1)),
    }


def extract_apk_badging(build_tools: Path, apk_path: Path, env: dict[str, str]) -> dict[str, object]:
    aapt2 = find_tool_binary(build_tools, aapt2_candidate_names())
    if aapt2 is None:
        raise FileNotFoundError(f"aapt2 not found in {build_tools}")
    out = run_tool([str(aapt2), "dump", "badging", str(apk_path)], env)
    return parse_aapt2_badging(out)


def parse_apksigner_cert_sha256(out: str) -> str:
    signers = APKSIGNER_CERT_SHA256_RE.findall(out)
    if not signers:
        raise ValueError(f"apksigner did not return a valid SHA-256 certificate digest:\n{out}")
    unique = sorted({s.lower() for s in signers})
    if len(unique) != 1:
        raise ValueError(f"APK has multiple distinct signing certificates (unsupported): {unique}")
    return unique[0]


def extract_apk_signing_cert_sha256(build_tools: Path, apk_path: Path, env: dict[str, str]) -> str:
    apksigner = find_tool_binary(build_tools, apksigner_candidate_names())
    if apksigner is None:
        raise FileNotFoundError(f"apksigner not found in {build_tools}")
    if apksigner.suffix.lower() == ".bat":
        cmd = ["cmd", "/c", str(apksigner), "verify", "--print-certs", str(apk_path)]
    else:
        cmd = [str(apksigner), "verify", "--print-certs", str(apk_path)]
    out = run_tool(cmd, env)
    return parse_apksigner_cert_sha256(out)


def compute_sha256_and_size(apk_path: Path) -> tuple[int, str]:
    size_bytes = apk_path.stat().st_size
    digest = hashlib.sha256()
    with apk_path.open("rb") as f:
        while True:
            chunk = f.read(1024 * 1024)
            if not chunk:
                break
            digest.update(chunk)
    return size_bytes, digest.hexdigest().lower()


def verify_expected_tag(expected_tag: str | None, version_name: str) -> None:
    if not expected_tag:
        return
    expected_from_apk = f"v{version_name}"
    if expected_tag != expected_from_apk:
        raise ValueError(
            f"Git Tag '{expected_tag}' does not match APK versionName '{expected_from_apk}'. "
            "Update versionName / versionCode in app/build.gradle.kts before tagging."
        )


def validate_manifest(manifest: dict[str, object], expected_cert: str) -> bytes:
    version_name = str(manifest["versionName"])
    version_code = int(manifest["versionCode"])  # type: ignore[arg-type]
    min_sdk = int(manifest["minSdk"])  # type: ignore[arg-type]
    package_name = str(manifest["packageName"])
    apk_url = str(manifest["apkUrl"])
    size_bytes = int(manifest["sizeBytes"])  # type: ignore[arg-type]
    sha256 = str(manifest["sha256"])
    signing_cert = str(manifest["signingCertificateSha256"])
    release_notes = str(manifest["releaseNotes"])

    if manifest["schemaVersion"] != 1:
        raise ValueError("schemaVersion must be 1")
    if package_name != EXPECTED_PACKAGE_NAME:
        raise ValueError(f"packageName mismatch: got '{package_name}', expected '{EXPECTED_PACKAGE_NAME}'")
    if version_code <= 0 or min_sdk < 26:
        raise ValueError(f"Invalid versionCode/minSdk: versionCode={version_code}, minSdk={min_sdk}")
    if len(version_name) > 32 or not VERSION_NAME_RE.match(version_name):
        raise ValueError(f"Invalid versionName for UpdatePolicy: {version_name!r}")
    if not (1 <= size_bytes <= MAX_APK_BYTES):
        raise ValueError(f"APK size out of bounds: {size_bytes} bytes (max {MAX_APK_BYTES})")
    if not SHA256_HEX_RE.match(sha256):
        raise ValueError(f"Invalid APK sha256: {sha256!r}")
    if signing_cert != expected_cert:
        raise ValueError(
            "APK signing certificate SHA-256 does not match RELEASE_CERTIFICATE_SHA256 in UpdateSupport.kt!\n"
            f"  Actual APK cert  : {signing_cert}\n"
            f"  Expected app cert: {expected_cert}\n"
            "  Ensure you built a formally signed Release APK (not a Debug APK)."
        )
    allowed_urls = {
        f"{RELEASES_BASE_URL}/download/v{version_name}/SONG-v{version_name}.apk",
        f"{RELEASES_BASE_URL}/download/v{version_name}/songguo-mod-v{version_name}.apk",
    }
    if apk_url not in allowed_urls:
        raise ValueError(f"apkUrl is outside the allowed release path: {apk_url}")
    notes_utf16_len = utf16_code_unit_len(release_notes)
    if notes_utf16_len > MAX_RELEASE_NOTES_CHARS:
        raise ValueError(f"releaseNotes UTF-16 length exceeds limit: {notes_utf16_len} > {MAX_RELEASE_NOTES_CHARS}")

    text = json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"
    encoded = text.encode("utf-8")
    if len(encoded) > MAX_MANIFEST_BYTES or utf16_code_unit_len(text) > MAX_MANIFEST_BYTES:
        raise ValueError(
            f"Generated update-songguomusic.json exceeds 64KB limit "
            f"(utf8={len(encoded)} bytes, utf16={utf16_code_unit_len(text)} chars)"
        )
    return encoded


def write_github_outputs(output_file: Path, values: dict[str, str]) -> None:
    with output_file.open("a", encoding="utf-8") as f:
        for key, value in values.items():
            if "\n" in value or "\r" in value:
                raise ValueError(f"Multiline value not supported for GITHUB_OUTPUT key '{key}'")
            f.write(f"{key}={value}\n")


def run_cli(
    argv: list[str] | None = None,
    *,
    default_out_root: Path | None = None,
    base_env: dict[str, str] | None = None,
    default_android_sdk: Path | None = None,
) -> int:
    parser = argparse.ArgumentParser(
        description="Generate and verify GitHub Releases update-songguomusic.json from a signed Release APK."
    )
    parser.add_argument(
        "--apk",
        type=Path,
        default=DEFAULT_APK_PATH,
        help=f"Signed Release APK path (default: {DEFAULT_APK_PATH})",
    )
    parser.add_argument(
        "--asset-prefix",
        choices=["SONG", "songguo-mod"],
        default="SONG",
        help="Release APK asset filename prefix: SONG -> SONG-v<ver>.apk (default), or songguo-mod",
    )
    parser.add_argument(
        "--notes",
        default="",
        help="Inline release notes text (mutually exclusive with --notes-file)",
    )
    parser.add_argument(
        "--notes-file",
        type=Path,
        default=None,
        help="Path to UTF-8 text file containing release notes",
    )
    parser.add_argument(
        "--out-dir",
        type=Path,
        default=None,
        help="Output directory (default: <out_root>/v<versionName>/)",
    )
    parser.add_argument(
        "--no-copy-apk",
        action="store_true",
        help="Generate update-songguomusic.json only without copying the APK to --out-dir",
    )
    parser.add_argument(
        "--android-sdk",
        type=Path,
        default=None,
        help="Android SDK root directory (defaults to ANDROID_HOME / ANDROID_SDK_ROOT)",
    )
    parser.add_argument(
        "--expected-tag",
        default="",
        help="Expected Git tag (e.g. v1.0.36-mod1); fails if it does not match APK v<versionName>",
    )
    parser.add_argument(
        "--github-output",
        type=Path,
        default=None,
        help="Optional GitHub Actions GITHUB_OUTPUT file to append generated metadata keys",
    )
    args = parser.parse_args(argv)

    apk_path = args.apk.resolve()
    if not apk_path.is_file():
        print(f"ERROR: APK file not found: {apk_path}", file=sys.stderr)
        print("       Build it first with :app:assembleRelease", file=sys.stderr)
        return 1

    if args.notes and args.notes_file:
        print("ERROR: --notes and --notes-file cannot be used together", file=sys.stderr)
        return 1

    if args.notes_file is not None:
        if not args.notes_file.is_file():
            print(f"ERROR: Release notes file not found: {args.notes_file}", file=sys.stderr)
            return 1
        release_notes = args.notes_file.read_text(encoding="utf-8").strip()
    elif args.notes:
        release_notes = args.notes.replace("\\n", "\n").strip()
    else:
        release_notes = "常规更新与稳定性优化。"

    if not release_notes:
        release_notes = "常规更新与稳定性优化。"

    env = dict(base_env) if base_env is not None else os.environ.copy()
    env.setdefault("PYTHONIOENCODING", "utf-8")

    try:
        sdk_arg = args.android_sdk
        if sdk_arg is None and not env.get("ANDROID_HOME") and not env.get("ANDROID_SDK_ROOT"):
            sdk_arg = default_android_sdk
        android_sdk = resolve_android_sdk(sdk_arg, env=env)
        build_tools = find_latest_build_tools_dir(android_sdk)
        expected_cert = parse_expected_cert_sha256()
        badging = extract_apk_badging(build_tools, apk_path, env)
        signing_cert = extract_apk_signing_cert_sha256(build_tools, apk_path, env)
        size_bytes, sha256 = compute_sha256_and_size(apk_path)

        version_name = str(badging["versionName"])
        verify_expected_tag(args.expected_tag.strip() or None, version_name)
        asset_name = f"{args.asset_prefix}-v{version_name}.apk"
        apk_url = f"{RELEASES_BASE_URL}/download/v{version_name}/{asset_name}"

        manifest: dict[str, object] = {
            "schemaVersion": 1,
            "versionCode": badging["versionCode"],
            "versionName": version_name,
            "minSdk": badging["minSdk"],
            "packageName": badging["packageName"],
            "apkUrl": apk_url,
            "sizeBytes": size_bytes,
            "sha256": sha256,
            "signingCertificateSha256": signing_cert,
            "releaseNotes": release_notes,
        }
        payload = validate_manifest(manifest, expected_cert)
    except Exception as exc:
        print(f"ERROR: Manifest generation/validation failed: {exc}", file=sys.stderr)
        return 2

    out_root = default_out_root or (REPO_ROOT / "build" / "release-staging")
    out_dir = (args.out_dir or (out_root / f"v{version_name}")).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    manifest_path = out_dir / "update-songguomusic.json"
    manifest_path.write_bytes(payload)

    staged_apk_path = out_dir / asset_name
    if not args.no_copy_apk and apk_path != staged_apk_path:
        shutil.copy2(apk_path, staged_apk_path)

    if args.github_output is not None:
        write_github_outputs(
            args.github_output,
            {
                "version_name": version_name,
                "version_code": str(manifest["versionCode"]),
                "tag_name": f"v{version_name}",
                "asset_name": asset_name,
                "apk_sha256": sha256,
                "apk_size_bytes": str(size_bytes),
                "cert_sha256": signing_cert,
                "manifest_path": str(manifest_path),
                "apk_path": str(staged_apk_path if not args.no_copy_apk else apk_path),
                "out_dir": str(out_dir),
            },
        )

    print("OK: Verified Release APK and generated update-songguomusic.json")
    print(f"  - Build-Tools : {build_tools.name}")
    print(f"  - PackageName : {manifest['packageName']}")
    print(f"  - Version     : {version_name} (versionCode={manifest['versionCode']}, minSdk={manifest['minSdk']})")
    print(f"  - SizeBytes   : {size_bytes:,} bytes ({size_bytes / (1024 * 1024):.2f} MB)")
    print(f"  - APK SHA-256 : {sha256}")
    print(f"  - Cert SHA-256: {signing_cert} (matches UpdateSupport.kt)")
    print(f"  - Manifest    : {manifest_path}")
    if not args.no_copy_apk:
        print(f"  - Release APK : {staged_apk_path}")
    print("\nGitHub Release checklist:")
    print(f"  1. Tag: v{version_name}")
    print(f"  2. Assets: {asset_name}, update-songguomusic.json")
    print(f"  3. Optional Lanzou mirror: {BACKUP_LANZOU_URL} (code: {BACKUP_LANZOU_CODE})")
    return 0


def main() -> int:
    return run_cli()


if __name__ == "__main__":
    raise SystemExit(main())
