#!/usr/bin/env python3
"""스토어판 AAB 확인: 매니페스트, 언어 분할, 카메라 ABI 및 16KB 정렬.
빌드 명령은 docs/STORE_BUILD.md.
"""
import io
import struct
import sys
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
A = "{http://schemas.android.com/apk/res/android}"
STORE_ID = "app.watchcoach.android"
FORBIDDEN = ("REQUEST_INSTALL_PACKAGES", "UPDATE_PACKAGES_WITHOUT_USER_ACTION", "FOREGROUND_SERVICE_DATA_SYNC",
             "ProbeActivity", "ProbeService", "OtaInstall", "OTA_ROLE", "SystemForegroundService")
problems = []


def load_alignments(so):
    """PT_LOAD alignments of a little-endian 64-bit ELF."""
    assert so[:4] == b"\x7fELF" and so[4] == 2 and so[5] == 1, "not a 64-bit little-endian ELF"
    offset, = struct.unpack_from("<Q", so, 32)
    size, count = struct.unpack_from("<HH", so, 54)
    return [struct.unpack_from("<Q", so, offset + i * size + 48)[0]
            for i in range(count) if struct.unpack_from("<I", so, offset + i * size)[0] == 1]


def bundle_config_fields(data):
    """Read the varint and nested-message fields used by BundleConfig.pb."""
    stream = io.BytesIO(data)

    def varint():
        value = 0
        for shift in range(0, 70, 7):
            raw = stream.read(1)
            if not raw:
                break
            byte = raw[0]
            value |= (byte & 127) << shift
            if byte < 128:
                return value
        raise ValueError("잘못된 BundleConfig varint")

    while stream.tell() < len(data):
        number, wire = divmod(varint(), 8)
        if wire == 0:
            yield number, varint()
        elif wire == 2:
            yield number, stream.read(varint())
        else:
            stream.read({1: 8, 5: 4}[wire])


def language_split_disabled(config):
    # BundleConfig.optimizations (2) -> Optimizations.splits_config (1) -> SplitsConfig.split_dimension (1).
    optimizations = dict(bundle_config_fields(config)).get(2, b"")
    splits = dict(bundle_config_fields(optimizations)).get(1, b"")
    for number, data in bundle_config_fields(splits):
        if number == 1:
            dimension = dict(bundle_config_fields(data))
            if dimension.get(1) == 3:  # SplitDimension.Value.LANGUAGE
                return dimension.get(2) == 1  # negate
    return False


codes = {}
for module in ("phone", "wear"):
    build = ROOT / module / "build"
    bundle = build / "outputs/bundle/release" / f"{module}-release.aab"
    manifest = build / "intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml"
    if not bundle.is_file() or not manifest.is_file():
        sys.exit(f"{module}: 스토어 AAB가 없어. 먼저 빌드해.")
    tree = ET.parse(manifest).getroot()
    codes[module] = int(tree.get(A + "versionCode"))
    if tree.get("package") != STORE_ID:
        problems.append(f"{module}: 스토어 앱 ID가 {STORE_ID}가 아니야")
    names = [e.get(A + "name", "") for e in tree.iter()]
    problems += [f"{module}: 매니페스트에 {n}" for n in names if any(bad in n for bad in FORBIDDEN)]
    if any(e.get(A + "pathPrefix") == "/watchcoach/update/" for e in tree.iter("data")):
        problems.append(f"{module}: 자체 업데이트 수신 필터가 남아 있어")
    if module == "phone":
        result_hosts = [e.get(A + "host") for e in tree.iter("data")
                        if e.get(A + "scheme") == "watchcoach" and e.get(A + "path") == "/result"]
        if result_hosts != [STORE_ID]:
            problems.append("phone: 운동 결과 링크가 스토어판 전용이 아니야")
        if not any(e.get(A + "authorities") == f"{STORE_ID}.updates"
                   for e in tree.iter("provider")):
            problems.append("phone: 결과 이미지 공유용 FileProvider가 빠졌어")
    if tree.find("application").get(A + "debuggable") == "true":
        problems.append(f"{module}: debuggable")
    print(f"{module}: versionCode {codes[module]}, {bundle.stat().st_size / 1e6:.1f}MB")
    for permission in tree.findall("uses-permission"):
        print("  권한", permission.get(A + "name"))
    for tag in ("activity", "service", "receiver", "provider"):
        for e in tree.find("application").findall(tag):
            kind = e.get(A + "foregroundServiceType")
            print(f"  {tag} {e.get(A + 'name')}" + (f" [{kind}]" if kind else ""))
    with zipfile.ZipFile(bundle) as z:
        entries = set(z.namelist())
        if not language_split_disabled(z.read("BundleConfig.pb")):
            problems.append(f"{module}: 언어 분할이 켜져 있어")
        for name in sorted(entries):
            if name.endswith(".so") and ("/lib/arm64-v8a/" in name or "/lib/x86_64/" in name):
                smallest = min(load_alignments(z.read(name)))
                print(f"  {name}: 정렬 {smallest}")
                if smallest < 16384:
                    problems.append(f"{module}: {name} 16KB 정렬 아님 ({smallest})")
        if module == "phone":
            for asset in ("viewer3d/index.html", "viewer3d/human_stats.html",
                          "viewer3d/human_v5/base.json", "viewer3d/muscle_targets.json",
                          "pose_landmarker_lite.task"):
                if f"base/assets/{asset}" not in entries:
                    problems.append(f"phone: {asset}이 기본 모듈에 없어")
            abis = {name.split("/")[2] for name in entries
                    if name.startswith("base/lib/") and name.endswith(".so")}
            for abi in sorted(abis | {"arm64-v8a"}):
                if f"base/lib/{abi}/libmediapipe_tasks_jni.so" not in entries:
                    problems.append(f"phone: {abi}에 카메라용 MediaPipe JNI가 없어")
if not (100_000_000 < codes["phone"] < 200_000_000 < codes["wear"]):
    problems.append(f"versionCode 대역이 겹치거나 틀려: {codes}")
print("\n".join(problems) if problems else "통과")
sys.exit(1 if problems else 0)
