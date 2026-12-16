#!/usr/bin/env python3
"""Check an unminified APK against the YunX classes of the same debug build.

After :app:assembleGithubDebug run python scripts/verify_yunx_apk.py from
android/ to check all ABI outputs, or pass one or more APK paths explicitly.
Uses only the Python standard library. A reference to a class in a DEX string
table is not evidence that its definition was packaged.
"""
import argparse
import hashlib
import re
import struct
import sys
from pathlib import Path
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
PREFIX = "com/yunx/app/"
REQUIRED = {"YunXApp", "MainActivity", "util/TextCipher", "util/ArchiveProbe"}


def definitions(data):
    if data[:4] != b"dex\n" or data[7] != 0:
        raise ValueError("invalid DEX header")
    if hashlib.sha1(data[32:]).digest() != data[12:32]:
        raise ValueError("invalid DEX content signature")

    def uint(offset):
        return struct.unpack_from("<I", data, offset)[0]

    # DEX header offsets: string_ids, type_ids, class_defs.
    strings, types = uint(60), uint(68)
    count, classes = uint(96), uint(100)
    for index in range(count):
        class_idx = uint(classes + 32 * index)
        descriptor_idx = uint(types + 4 * class_idx)
        offset = uint(strings + 4 * descriptor_idx)
        while data[offset] & 0x80:  # string_data_item begins with a ULEB128 length
            offset += 1
        start = offset + 1
        if data.startswith(b"Lcom/yunx/app/", start):
            end = data.index(b";", start)
            yield data[start + 1 + len(PREFIX):end].decode("utf-8")


def expected_classes(directory):
    root = directory / PREFIX
    expected = {p.relative_to(root).with_suffix("").as_posix() for p in root.rglob("*.class")}
    if not REQUIRED <= expected:
        raise ValueError(f"missing compiled YunX classes in {root}. Run :app:assembleGithubDebug first")
    return expected


def check(apk, expected):
    found = set()
    with ZipFile(apk) as archive:
        dex = [name for name in archive.namelist() if re.fullmatch(r"classes(?:[0-9]+)?\.dex", name)]
        for name in dex:
            for cls in definitions(archive.read(name)):
                if cls in found:
                    raise ValueError(f"{apk.name}: duplicate class {cls}")
                found.add(cls)
    missing = sorted(expected - found)
    print(f"{apk.name}  DEX={len(dex)}  YunX={len(expected & found)}/{len(expected)}  missing={len(missing)}")
    for cls in missing:
        print(f"  missing {PREFIX}{cls}")
    return not missing


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apks", nargs="*", type=Path)
    parser.add_argument("--classes", type=Path, default=ROOT / "yunx/build/tmp/kotlin-classes/debug")
    args = parser.parse_args()
    expected = expected_classes(args.classes)
    apks = args.apks or sorted((ROOT / "app/build/outputs/apk/github/debug").glob("*.apk"))
    if not apks:
        parser.error("No debug APK found")
    results = [check(apk, expected) for apk in apks]
    return 0 if all(results) else 1


if __name__ == "__main__":
    sys.exit(main())
