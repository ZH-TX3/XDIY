#!/usr/bin/env python3
"""一键发布：版本号 +1 -> 提交推送 -> 打 tag -> 等 CI -> 下载 release APK。

用法（在仓库根目录）：
    uv run tools/release_apk.py
    uv run tools/release_apk.py --message "feat: ..."
    uv run tools/release_apk.py --output-dir work/apks
"""
from __future__ import annotations

import argparse
import json
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def run(cmd: list[str], *, capture: bool = False, check: bool = True) -> subprocess.CompletedProcess[str]:
    if capture:
        proc = subprocess.run(
            cmd,
            cwd=ROOT,
            text=True,
            encoding="utf-8",
            errors="replace",
            capture_output=True,
        )
    else:
        proc = subprocess.run(cmd, cwd=ROOT)
    if check and proc.returncode != 0:
        detail = ""
        if capture:
            detail = (proc.stderr or proc.stdout or "").strip()
        message = f"{' '.join(cmd)} 失败（退出码 {proc.returncode}）"
        if detail:
            message += f": {detail}"
        raise RuntimeError(message)
    return proc


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="版本号 +1、推送 tag、等 CI 并下载 release APK")
    parser.add_argument("--message", default="", help="提交与 tag 说明；默认 release: v<version>")
    parser.add_argument("--output-dir", default="work/apks", help="APK 下载目录（默认 work/apks）")
    return parser.parse_args()


def main() -> int:
    args = parse_args()

    for name in ("git", "gh", "uv"):
        if not shutil.which(name):
            raise RuntimeError(f"缺少命令: {name}")
    git = shutil.which("git") or "git"
    gh = shutil.which("gh") or "gh"
    uv = shutil.which("uv") or "uv"

    inside = run([git, "rev-parse", "--is-inside-work-tree"], capture=True).stdout.strip()
    if inside != "true":
        raise RuntimeError("当前目录不是 git 仓库")

    branch = run([git, "rev-parse", "--abbrev-ref", "HEAD"], capture=True).stdout.strip()
    if branch == "HEAD":
        raise RuntimeError("当前处于 detached HEAD，无法自动发布")
    if branch not in ("main", "master"):
        raise RuntimeError(f"CI 只在 main/master 触发，当前分支: {branch}")

    origin = run([git, "remote", "get-url", "origin"], capture=True).stdout.strip()
    match = re.search(r"github\.com[:/]([^/]+)/([^/]+)", origin)
    if not match:
        raise RuntimeError(f"无法从 origin 解析 GitHub 仓库: {origin}")
    repo = f"{match.group(1)}/{match.group(2).removesuffix('.git')}"

    run([gh, "auth", "status"])
    run([gh, "repo", "view", repo, "--json", "nameWithOwner"], capture=True)

    print("==> 版本号 +1")
    run([uv, "run", "tools/bump_version.py"])

    props = (ROOT / "gradle.properties").read_text(encoding="utf-8")
    version_match = re.search(r"(?m)^avboxVersion=(.+?)\r?$", props)
    if not version_match:
        raise RuntimeError("无法读取 gradle.properties 中的 avboxVersion")
    version = version_match.group(1).strip()

    gradle = (ROOT / "app" / "build.gradle.kts").read_text(encoding="utf-8")
    code_match = re.search(r"versionCode\s*=\s*(\d+)", gradle)
    if not code_match:
        raise RuntimeError("无法读取 app/build.gradle.kts 中的 versionCode")
    code = code_match.group(1)
    tag = f"v{version}"

    if run([git, "rev-parse", "-q", "--verify", f"refs/tags/{tag}"], capture=True, check=False).returncode == 0:
        raise RuntimeError(f"本地已存在 tag: {tag}")
    remote_tag = run([git, "ls-remote", "--tags", "origin", f"refs/tags/{tag}"], capture=True).stdout.strip()
    if remote_tag:
        raise RuntimeError(f"远端已存在 tag: {tag}")

    message = args.message or f"release: {tag}"

    print(f"==> 提交改动: {message}")
    run([git, "add", "-A"])
    run([git, "commit", "-m", message])
    sha = run([git, "rev-parse", "HEAD"], capture=True).stdout.strip()

    print(f"==> 推送分支 {branch}")
    run([git, "push", "origin", branch])

    print(f"==> 打 tag 并推送: {tag}")
    run([git, "tag", "-a", tag, "-m", message])
    run([git, "push", "origin", f"refs/tags/{tag}"])

    print("==> 等待 tag CI 启动...")
    run_info = None
    for _ in range(30):
        raw = run(
            [
                gh, "run", "list",
                "-R", repo,
                "--workflow", "ci.yml",
                "--event", "push",
                "--commit", sha,
                "--limit", "20",
                "--json", "databaseId,headBranch,headSha,status,conclusion,url",
            ],
            capture=True,
        ).stdout
        runs = json.loads(raw or "[]")
        run_info = next(
            (item for item in runs if item.get("headBranch") == tag and item.get("headSha") == sha),
            None,
        )
        if run_info:
            break
        time.sleep(2)
    if not run_info:
        raise RuntimeError(f"未找到 tag {tag} 对应的 CI run（commit {sha}）")

    run_id = run_info["databaseId"]
    print(f"==> 等待 CI 完成: {run_info.get('url', '')}")
    watch = run([gh, "run", "watch", str(run_id), "-R", repo, "--exit-status", "--compact"], check=False)
    view = run([gh, "run", "view", str(run_id), "-R", repo, "--json", "status,conclusion,url"], capture=True)
    info = json.loads(view.stdout)
    if watch.returncode != 0 or info.get("conclusion") != "success":
        raise RuntimeError(f"CI 未通过（conclusion={info.get('conclusion')}）：{info.get('url', '')}")

    out_dir = Path(args.output_dir)
    if not out_dir.is_absolute():
        out_dir = ROOT / out_dir
    out_dir.mkdir(parents=True, exist_ok=True)
    asset = f"XDIY-{version}-vc{code}.apk"
    apk = out_dir / asset

    print(f"==> 下载 release APK: {asset}")
    run(
        [
            gh, "release", "download", tag,
            "-R", repo,
            "--pattern", asset,
            "--dir", str(out_dir),
            "--clobber",
        ]
    )
    if not apk.exists() or apk.stat().st_size == 0:
        raise RuntimeError(f"APK 下载失败或为空: {apk}")

    print("")
    print("发布完成")
    print(f"  commit : {sha}")
    print(f"  tag    : {tag}")
    print(f"  CI     : {info.get('url', '')}")
    print(f"  APK    : {apk}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(f"错误: {exc}", file=sys.stderr)
        raise SystemExit(1)
