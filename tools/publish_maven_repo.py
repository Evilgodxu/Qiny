#!/usr/bin/env python3
"""同步 Qiny 本地 Maven 制品到公开远程 Maven 仓库 Qiny-maven，并做远端 SHA1 验收。

纯 Python 标准库实现，无第三方依赖。默认同步根 build.gradle.kts 的当前版本。

典型用法（先 ./gradlew publishToMavenLocal 生成全量 Release 制品）：
    python tools/publish_maven_repo.py                 # 只同步到 build/qiny-maven-repo 工作副本，不推送
    python tools/publish_maven_repo.py --push          # 提交推送 main，轮询 Pages 部署完成并验证远端 SHA1
    python tools/publish_maven_repo.py --verify 0.0.3  # 只验证远端某个已发布版本的 HTTP 可达与 SHA1
"""

from __future__ import annotations

import argparse
import hashlib
import os
import pathlib
import re
import shutil
import subprocess
import sys
import time
import urllib.request
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
MODULES = [
    "qiny-core",
    "qiny-codec",
    "qiny-player",
    "qiny-native",
    "qiny-media",
    "qiny-usb",
    "qiny-analysis",
    "qiny-tag",
]
PAGES_BASE = "https://evilgodxu.github.io/Qiny-maven"
DEFAULT_REMOTE = "git@github.com:Evilgodxu/Qiny-maven.git"


def run(args: list[str], cwd: pathlib.Path | None = None, check: bool = True) -> str:
    result = subprocess.run(args, cwd=cwd, capture_output=True, text=True, encoding="utf-8")
    if check and result.returncode != 0:
        raise RuntimeError(f"命令失败 {args}:\n{result.stdout}\n{result.stderr}")
    return result.stdout.strip()


def current_version() -> str:
    text = (ROOT / "build.gradle.kts").read_text(encoding="utf-8")
    match = re.search(r'version\s*=\s*"([0-9]+\.[0-9]+\.[0-9]+)"', text)
    if not match:
        raise SystemExit("无法从根 build.gradle.kts 解析版本号")
    return match.group(1)


def version_key(ver: str) -> tuple[int, ...]:
    nums = re.findall(r"\d+", ver)
    return tuple(int(x) for x in nums[:4]) or (0,)


def write_digests(path: pathlib.Path) -> None:
    data = path.read_bytes()
    path.with_name(path.name + ".sha1").write_text(hashlib.sha1(data).hexdigest(), encoding="ascii")
    path.with_name(path.name + ".md5").write_text(hashlib.md5(data).hexdigest(), encoding="ascii")


def prepare_local_mirror(work: pathlib.Path, remote: str, m2_group: pathlib.Path, target_version: str) -> bool:
    """把新版本目录同步进本地镜像副本（只新增不可变版本目录，不改动旧版本制品）。"""
    if (work / ".git").is_dir():
        run(["git", "fetch", "origin", "main"], cwd=work)
        if run(["git", "status", "--porcelain"], cwd=work):
            raise SystemExit(f"工作副本存在未提交改动，已中止以防误删：{work}")
        run(["git", "checkout", "-B", "main", "origin/main"], cwd=work)
    else:
        if work.exists():
            shutil.rmtree(work)
        work.parent.mkdir(parents=True, exist_ok=True)
        run(["git", "clone", remote, str(work)])

    # 禁止换行转换，确保 .pom 等文本文件原字节落库，SHA1 与提交内容完全一致
    (work / ".gitattributes").write_text("* -text\n", encoding="utf-8")

    for mod in MODULES:
        src_dir = m2_group / mod / target_version
        if not src_dir.is_dir():
            raise SystemExit(f"本机 Maven 目录缺少 {src_dir}，请先执行 ./gradlew publishToMavenLocal")
        dst_dir = work / "io" / "github" / "qiny" / mod / target_version
        dst_dir.mkdir(parents=True, exist_ok=True)
        copied = 0
        for f in sorted(src_dir.iterdir()):
            if f.name.endswith("maven-metadata-local.xml"):
                continue
            if f.suffix in (".aar", ".jar", ".pom") or f.name.endswith(".module"):
                shutil.copyfile(f, dst_dir / f.name)
                copied += 1
        if copied < 4:
            raise SystemExit(f"{src_dir} 制品数量异常（{copied} 个），请检查 publishToMavenLocal 结果")

        # 根据仓库内实际存在的版本目录重建 maven-metadata.xml
        mod_dir = dst_dir.parent
        versions = sorted(
            [p.name for p in mod_dir.iterdir() if p.is_dir() and re.match(r"^\d+\.\d+\.\d+$", p.name)],
            key=version_key,
        )
        latest = target_version if target_version in versions else versions[-1]
        meta = ET.Element("metadata")
        ET.SubElement(meta, "groupId").text = "io.github.qiny"
        ET.SubElement(meta, "artifactId").text = mod
        versioning = ET.SubElement(meta, "versioning")
        ET.SubElement(versioning, "latest").text = latest
        ET.SubElement(versioning, "release").text = latest
        versions_el = ET.SubElement(versioning, "versions")
        for v in versions:
            ET.SubElement(versions_el, "version").text = v
        ET.SubElement(versioning, "lastUpdated").text = time.strftime("%Y%m%d%H%M%S", time.gmtime())
        ET.indent(meta, space="  ")
        meta_path = mod_dir / "maven-metadata.xml"
        meta_path.write_bytes(ET.tostring(meta, encoding="utf-8", xml_declaration=True))

    # 清理孤立校验文件（目标制品已不在），并按磁盘原始字节重算全部 SHA1 / MD5
    for f in list((work / "io").rglob("*.sha1")) + list((work / "io").rglob("*.md5")):
        target_name = f.name[: -4]
        if not (f.parent / target_name).exists():
            f.unlink()
    for f in (work / "io").rglob("*"):
        if f.is_file() and not f.name.endswith((".sha1", ".md5")):
            write_digests(f)

    env = {"GIT_CONFIG_COUNT": "1", "GIT_CONFIG_KEY_0": "core.autocrlf", "GIT_CONFIG_VALUE_0": "false"}
    subprocess.run(["git", "add", "-A"], cwd=work, check=True, env={**os.environ, **env})
    local_pom = m2_group / "qiny-player" / target_version / f"qiny-player-{target_version}.pom"
    staged_bytes = subprocess.run(
        ["git", "show", f":io/github/qiny/qiny-player/{target_version}/{local_pom.name}"],
        cwd=work, capture_output=True, check=True,
    ).stdout
    expected_sha1 = hashlib.sha1(local_pom.read_bytes()).hexdigest()
    if hashlib.sha1(staged_bytes).hexdigest() != expected_sha1:
        raise SystemExit("暂存区 POM 字节哈希与本地制品不一致，禁止推送（检查 git autocrlf / .gitattributes）")

    has_changes = subprocess.run(["git", "diff", "--cached", "--quiet"], cwd=work).returncode != 0
    return has_changes


def verify_remote(version: str, timeout_s: int = 900) -> None:
    """轮询 GitHub Pages 部署完成后，验证 8 个模块版本文件 HTTP 200 且 SHA1 严格匹配。"""
    gh_repo = "Evilgodxu/Qiny-maven"
    head_sha = run(["gh", "api", f"repos/{gh_repo}/commits/main", "--jq", ".sha"])
    deadline = time.time() + timeout_s
    print(f"等待 GitHub Pages 部署 commit {head_sha[:8]} ...")
    while time.time() < deadline:
        try:
            out = run([
                "gh", "api", f"repos/{gh_repo}/pages/builds/latest",
                "--jq", ".status + \" \" + (.commit // \"\")",
            ], check=True)
            parts = out.split()
            if len(parts) == 2 and parts[0] == "built" and parts[1] == head_sha:
                break
        except Exception as exc:  # 网络瞬断继续等
            print(f"  pages 状态查询重试：{exc}")
        time.sleep(15)
    else:
        raise SystemExit("等待 GitHub Pages 部署超时（未完成 built）")

    checked = 0
    for mod in MODULES:
        base = f"{PAGES_BASE}/io/github/qiny/{mod}/{version}"
        for name in (f"{mod}-{version}.pom", f"{mod}-{version}.module"):
            url = f"{base}/{name}"
            body = fetch_bytes(url)
            expected = fetch_bytes(f"{url}.sha1").decode("ascii").strip()
            actual = hashlib.sha1(body).hexdigest()
            if actual != expected:
                raise SystemExit(f"远端 SHA1 不匹配：{url}（期望 {expected}，实得 {actual}）")
            checked += 1
        # 验证主二进制制品（JAR 或 AAR 任一存在即可）
        for ext in (".aar", ".jar"):
            url = f"{base}/{mod}-{version}{ext}"
            try:
                body = fetch_bytes(url)
            except Exception:
                continue
            expected = fetch_bytes(f"{url}.sha1").decode("ascii").strip()
            if hashlib.sha1(body).hexdigest() != expected:
                raise SystemExit(f"远端二进制 SHA1 不匹配：{url}")
            checked += 1
            break
    print(f"远端验收通过：{version} 全部 {checked} 个文件 HTTP 可达且 SHA1 一致（{PAGES_BASE}）")


def fetch_bytes(url: str, timeout: int = 25) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "Qiny-Maven-Publisher"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        if resp.status != 200:
            raise RuntimeError(f"HTTP {resp.status}: {url}")
        return resp.read()


def main() -> None:
    parser = argparse.ArgumentParser(description="同步 Qiny 制品到公开 Maven 仓库 Qiny-maven")
    parser.add_argument("version_pos", nargs="?", help=argparse.SUPPRESS)
    parser.add_argument("--push", action="store_true", help="提交并推送 main，随后自动轮询 Pages 并验收")
    parser.add_argument("--verify", metavar="VERSION", help="只验证远端某个已发布版本（如 0.0.3）")
    parser.add_argument("--repo-dir", default=str(ROOT / "build" / "qiny-maven-repo"), help="本地 Qiny-maven 工作副本目录（仓库 build/ 内，不入库）")
    parser.add_argument("--m2-repo", default=str(pathlib.Path.home() / ".m2" / "repository" / "io" / "github" / "qiny"), help="publishToMavenLocal 输出目录")
    parser.add_argument("--remote", default=DEFAULT_REMOTE, help="Qiny-maven 远程 git 地址")
    args = parser.parse_args()

    if args.verify:
        verify_remote(args.verify)
        return

    version = args.version_pos or current_version()
    work = pathlib.Path(args.repo_dir).resolve()
    print(f"准备同步版本 {version} 到工作副本 {work}")
    changed = prepare_local_mirror(work, args.remote, pathlib.Path(args.m2_repo).resolve(), version)
    if not changed:
        print(f"版本 {version} 的制品与远端 main 完全一致，无需提交。")
        if args.push:
            verify_remote(version)
        return

    if not args.push:
        print("已完成本地同步与暂存（未提交/未推送）。加 --push 执行提交、推送与远端验收。")
        return

    run(["git", "commit", "-m", f"release: 发布 Qiny {version} 到公开 Maven 仓库"], cwd=work)
    run(["git", "push", "origin", "main"], cwd=work)
    verify_remote(version)


if __name__ == "__main__":
    main()
