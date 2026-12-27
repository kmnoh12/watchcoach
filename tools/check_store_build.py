#!/usr/bin/env python3
"""스토어판 AAB 확인: 병합 매니페스트, versionCode, 64비트 .so의 16KB 정렬.
빌드 명령은 docs/STORE_BUILD.md.
"""
import struct, sys, zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
A = "{http://schemas.android.com/apk/res/android}"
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


codes = {}
for module in ("phone", "wear"):
    build = ROOT / module / "build"
    bundle = build / "outputs/bundle/release" / f"{module}-release.aab"
    manifest = build / "intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml"
    if not bundle.is_file() or not manifest.is_file():
        sys.exit(f"{module}: 스토어 AAB가 없어. 먼저 빌드해.")
    tree = ET.parse(manifest).getroot()
    codes[module] = int(tree.get(A + "versionCode"))
    names = [e.get(A + "name", "") for e in tree.iter()]
    problems += [f"{module}: 매니페스트에 {n}" for n in names if any(bad in n for bad in FORBIDDEN)]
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
        for name in z.namelist():
            if name.endswith(".so") and ("/lib/arm64-v8a/" in name or "/lib/x86_64/" in name):
                smallest = min(load_alignments(z.read(name)))
                print(f"  {name}: 정렬 {smallest}")
                if smallest < 16384:
                    problems.append(f"{module}: {name} 16KB 정렬 아님 ({smallest})")
        if module == "phone" and "base/assets/viewer3d/index.html" not in z.namelist():
            problems.append("phone: 3D 뷰어 묶음(viewer3d)이 빠졌어")
if not (100_000_000 < codes["phone"] < 200_000_000 < codes["wear"]):
    problems.append(f"versionCode 대역이 겹치거나 틀려: {codes}")
print("\n".join(problems) if problems else "통과")
sys.exit(1 if problems else 0)
