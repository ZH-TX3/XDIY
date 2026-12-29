#!/usr/bin/env python3
"""每次构建前把版本号 +1（versionCode / versionName）。

用法（在仓库根目录）：
    uv run tools/bump_version.py          # 真的改
    uv run tools/bump_version.py --dry-run # 只看会变成什么
    uv run tools/bump_version.py --build   # bump 完顺手跑 assembleDebug

改两处：
    app/build.gradle.kts  ->  versionCode = N   (N+1)
    gradle.properties     ->  avboxVersion=1.4.X-diy  (X+1)
"""
from __future__ import annotations

import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
BUILD_GRADLE = ROOT / "app" / "build.gradle.kts"
GRADLE_PROPS = ROOT / "gradle.properties"
BUILD_PYTHON = "C:/Users/陈强/AppData/Roaming/uv/python/cpython-3.10-windows-x86_64-none/python.exe"

CODE_RE = re.compile(r"(versionCode\s*=\s*)(\d+)")
NAME_RE = re.compile(r"^(avboxVersion=)(\d+)\.(\d+)\.(\d+)(.*)$", re.M)


def read_text(path: pathlib.Path) -> str:
    return path.read_text(encoding="utf-8")


def main() -> int:
    dry = "--dry-run" in sys.argv
    do_build = "--build" in sys.argv

    gradle = read_text(BUILD_GRADLE)
    m_code = CODE_RE.search(gradle)
    if not m_code:
        print("versionCode not found in app/build.gradle.kts")
        return 1
    old_code = int(m_code.group(2))
    new_code = old_code + 1
    new_gradle = CODE_RE.sub(lambda m: f"{m.group(1)}{new_code}", gradle, count=1)

    props = read_text(GRADLE_PROPS)
    m_name = NAME_RE.search(props)
    if not m_name:
        print("avboxVersion not found in gradle.properties")
        return 1
    major, minor, patch, suffix = m_name.group(2), m_name.group(3), m_name.group(4), m_name.group(5)
    new_name = f"{major}.{minor}.{int(patch) + 1}{suffix}"
    new_props = NAME_RE.sub(lambda m: f"{m.group(1)}{major}.{minor}.{int(patch) + 1}{suffix}", props, count=1)

    print(f"versionCode   {old_code} -> {new_code}")
    print(f"versionName   {major}.{minor}.{patch}{suffix} -> {new_name}")

    if dry:
        print("(dry-run, 未写文件)")
        return 0

    BUILD_GRADLE.write_text(new_gradle, encoding="utf-8")
    GRADLE_PROPS.write_text(new_props, encoding="utf-8")
    print("已写入 app/build.gradle.kts / gradle.properties")

    if do_build:
        cmd = [
            str(ROOT / "gradlew"),
            ":app:assembleDebug",
            f"-PbuildPython={BUILD_PYTHON}",
            "--console=plain",
        ]
        print("运行:", " ".join(cmd))
        return subprocess.call(cmd, cwd=str(ROOT))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
