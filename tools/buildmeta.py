#!/usr/bin/env python3
"""版本元数据和构建输入指纹；只依赖 Python 标准库。"""
import hashlib
import os
import re
import sys
import xml.etree.ElementTree as ET

ANDROID = "{http://schemas.android.com/apk/res/android}"
INPUT_DIRS = ("src", "res", "assets", "lib")
INPUT_FILES = (
    "AndroidManifest.xml", "build.sh", "proguard-rules.pro", "obf-dict.txt",
    "libs/dexkit.jar", "libs/flatbuffers.jar", "libs/kotlin-stdlib-1.9.24.jar",
    "libs/annotations.jar", "tools/buildmeta.py", "tools/package.py",
    "tools/gen-anchordata.py", "tools/gen-anchorkey.py", "tools/verify_apk.py",
)
SKIP_SUFFIX = (".bak", ".orig", ".rej", ".tmp", ".swp")
SKIP_NAMES = (".DS_Store", "Thumbs.db")


def read_manifest_version(path):
    root = ET.parse(path).getroot()
    name = root.get(ANDROID + "versionName", "")
    code = root.get(ANDROID + "versionCode", "")
    if root.tag != "manifest" or not re.fullmatch(r"[0-9]+(?:\.[0-9]+)+(?:-[A-Za-z0-9.-]+)?", name):
        raise SystemExit("AndroidManifest.xml 的 versionName 格式不正确")
    if not re.fullmatch(r"[1-9][0-9]{0,9}", code) or int(code) > 2100000000:
        raise SystemExit("AndroidManifest.xml 的 versionCode 格式不正确")
    return name, code


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def source_digest(project):
    """跟踪项目内构建输入；不包含外部工具链、签名材料和构建开关。"""
    paths = [p for p in INPUT_FILES if os.path.isfile(os.path.join(project, p))]
    for top in INPUT_DIRS:
        for dirpath, dirs, files in os.walk(os.path.join(project, top)):
            dirs[:] = sorted(d for d in dirs if wanted(d))
            for fn in files:
                if wanted(fn):
                    full = os.path.join(dirpath, fn)
                    paths.append(os.path.relpath(full, project).replace(os.sep, "/"))
    h = hashlib.sha256()
    for rel in sorted(paths):
        h.update(rel.encode("utf-8"))
        h.update(b"\0")
        h.update(sha256_file(os.path.join(project, rel)).encode("ascii"))
        h.update(b"\n")
    return h.hexdigest()[:16], len(paths)


def wanted(name):
    return not (name in SKIP_NAMES or ".bak" in name or name.endswith(SKIP_SUFFIX) or name.startswith("."))


def main(argv):
    if len(argv) != 2:
        raise SystemExit("usage: buildmeta.py <AndroidManifest.xml>")
    print("%s %s" % read_manifest_version(argv[1]))


if __name__ == "__main__":
    main(sys.argv)
