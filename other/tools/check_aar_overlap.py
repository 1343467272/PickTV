#!/usr/bin/env python3
"""Inspect the AAR/JAR files in app/libs before swapping them.

Why this exists
---------------
PickTV's media3 runtime does not come from Maven: the ExoPlayer classes are
provided by the git-ignored ``lib-*.aar`` files in ``app/libs`` (see
``app/build.gradle``: ``implementation fileTree(dir: "libs", include: ["*.aar"])``).

That means replacing those files - for example to pick up an mpv ``Player``
implementation or extra decoders - can silently introduce

* the same class exported by two AARs (whichever lands first on the classpath wins,
  and behaviour becomes build-order dependent), or
* the same ``jni/<abi>/*.so`` path in two AARs (duplicate native library in the APK,
  which fails packaging or shadows one build of e.g. ``libavcodec.so``).

This script reports both, and can snapshot the current set so the next swap shows
exactly which classes and native libraries appeared or disappeared.

Usage
-----
    python3 other/tools/check_aar_overlap.py
    python3 other/tools/check_aar_overlap.py --libs app/libs
    python3 other/tools/check_aar_overlap.py --write-baseline other/tools/aar-baseline.json
    python3 other/tools/check_aar_overlap.py --baseline other/tools/aar-baseline.json

Exit status is 1 when duplicates are present, or when a baseline comparison shows
that something disappeared.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import zipfile


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--libs", default="app/libs", help="directory holding the .aar/.jar files (default: app/libs)")
    parser.add_argument("--baseline", help="baseline JSON written by --write-baseline; reports what changed since")
    parser.add_argument("--write-baseline", help="write a baseline JSON describing the current set")
    parser.add_argument("--quiet", action="store_true", help="only print problems and the summary")
    return parser.parse_args()


def archive_entries(path: str) -> tuple[list[str], list[str]]:
    """Return (class names, jni .so paths) contained in an .aar or .jar."""
    classes: list[str] = []
    jni: list[str] = []
    try:
        with zipfile.ZipFile(path) as archive:
            names = archive.namelist()
            for name in names:
                if name.startswith("jni/") and name.endswith(".so"):
                    jni.append(name)
            # An .aar keeps its classes in classes.jar; a plain .jar is the classes.
            payload = "classes.jar" if "classes.jar" in names else None
            if payload is not None:
                import io

                with zipfile.ZipFile(io.BytesIO(archive.read(payload))) as class_jar:
                    class_names = class_jar.namelist()
            else:
                class_names = names
            for name in class_names:
                if name.endswith(".class") and not name.startswith("META-INF/"):
                    classes.append(name)
    except zipfile.BadZipFile:
        print(f"  ! {os.path.basename(path)} is not a readable zip archive", file=sys.stderr)
    return classes, jni


def collect(libs_dir: str) -> dict[str, dict]:
    result: dict[str, dict] = {}
    for name in sorted(os.listdir(libs_dir)):
        if not name.endswith((".aar", ".jar")):
            continue
        path = os.path.join(libs_dir, name)
        classes, jni = archive_entries(path)
        digest = hashlib.sha256("\n".join(sorted(classes)).encode("utf-8")).hexdigest()
        result[name] = {
            "classes": len(classes),
            "class_set_sha256": digest,
            "jni": sorted(jni),
            "bytes": os.path.getsize(path),
        }
    return result


def duplicates(owner_by_class: dict[str, list[str]]) -> dict[str, list[str]]:
    return {key: owners for key, owners in owner_by_class.items() if len(owners) > 1}


def build_indexes(libs_dir: str) -> tuple[dict[str, list[str]], dict[str, list[str]]]:
    class_owners: dict[str, list[str]] = {}
    jni_owners: dict[str, list[str]] = {}
    for name in sorted(os.listdir(libs_dir)):
        if not name.endswith((".aar", ".jar")):
            continue
        classes, jni = archive_entries(os.path.join(libs_dir, name))
        for cls in set(classes):
            class_owners.setdefault(cls, []).append(name)
        for lib in set(jni):
            jni_owners.setdefault(lib, []).append(name)
    return class_owners, jni_owners


def main() -> int:
    args = parse_args()
    if not os.path.isdir(args.libs):
        print(f"error: {args.libs} is not a directory", file=sys.stderr)
        return 2

    current = collect(args.libs)
    class_owners, jni_owners = build_indexes(args.libs)
    dup_classes = duplicates(class_owners)
    dup_jni = duplicates(jni_owners)

    if not args.quiet:
        print(f"inspected {len(current)} archives in {args.libs}")
        for name, info in current.items():
            print(f"  {name:45s} classes={info['classes']:<6d} jni={len(info['jni']):<3d} {info['bytes'] / 1024:9.1f} KiB")

    problems = 0

    print("\nduplicate classes across archives:", len(dup_classes))
    for cls, owners in list(sorted(dup_classes.items()))[:10]:
        print(f"  {cls}\n      in {', '.join(owners)}")
    if len(dup_classes) > 10:
        print(f"  ... {len(dup_classes) - 10} more")
    problems += len(dup_classes)

    print("\nduplicate native libraries across archives:", len(dup_jni))
    for lib, owners in sorted(dup_jni.items()):
        print(f"  {lib}\n      in {', '.join(owners)}")
    problems += len(dup_jni)

    if args.write_baseline:
        with open(args.write_baseline, "w", encoding="utf-8") as handle:
            json.dump(current, handle, indent=2, sort_keys=True)
            handle.write("\n")
        print(f"\nbaseline written to {args.write_baseline}")

    if args.baseline:
        with open(args.baseline, encoding="utf-8") as handle:
            baseline = json.load(handle)
        added = sorted(set(current) - set(baseline))
        removed = sorted(set(baseline) - set(current))
        shared = sorted(set(current) & set(baseline))
        changed = [name for name in shared if current[name]["class_set_sha256"] != baseline[name]["class_set_sha256"]]
        class_delta = {name: current[name]["classes"] - baseline[name]["classes"] for name in shared}
        class_delta = {name: delta for name, delta in class_delta.items() if delta}
        jni_delta = {
            name: {
                "added": sorted(set(current[name]["jni"]) - set(baseline[name]["jni"])),
                "removed": sorted(set(baseline[name]["jni"]) - set(current[name]["jni"])),
            }
            for name in shared
        }
        jni_delta = {name: delta for name, delta in jni_delta.items() if delta["added"] or delta["removed"]}

        print(f"\ncompared with {args.baseline}")
        print(f"  archives added:   {added or '-'}")
        print(f"  archives removed: {removed or '-'}")
        print(f"  class set changed: {changed or '-'}")
        print(f"  class count delta: {class_delta or '-'}")
        for name, delta in jni_delta.items():
            print(f"  jni changed in {name}: +{delta['added']} -{delta['removed']}")
        # Losses are regressions; additions are expected when extending the player stack.
        problems += len(removed)
        problems += sum(-delta for delta in class_delta.values() if delta < 0)
        problems += sum(len(delta["removed"]) for delta in jni_delta.values())

    print(f"\n{'FAIL' if problems else 'OK'}: {problems} problem(s)")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
