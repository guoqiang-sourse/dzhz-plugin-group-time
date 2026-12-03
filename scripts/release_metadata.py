"""Validate plugin version metadata and extract a release's changelog."""

import argparse
import json
import re
from pathlib import Path


STABLE_VERSION = re.compile(r"(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)")
HEADING = re.compile(r"^##[ \t]+([^\n]+)$", re.MULTILINE)


def stable_version(value):
    match = STABLE_VERSION.fullmatch(value) if isinstance(value, str) else None
    if match is None:
        raise ValueError(f"版本号必须是稳定版 SemVer（例如 1.2.0），收到 {value!r}。")
    return tuple(map(int, match.groups()))


def load_manifest(path):
    manifest = json.loads(path.read_text(encoding="utf-8"))
    version = manifest.get("version")
    version_code = manifest.get("versionCode")
    stable_version(version)
    if type(version_code) is not int or version_code < 1:
        raise ValueError(f"{path} 的 versionCode 必须是正整数。")
    return version, version_code


def validate_gradle(path, version, version_code):
    content = path.read_text(encoding="utf-8")
    names = re.findall(r'^\s*versionName\s*=\s*"([^"]+)"\s*$', content, re.MULTILINE)
    codes = re.findall(r"^\s*versionCode\s*=\s*([0-9]+)\s*$", content, re.MULTILINE)
    if names != [version] or codes != [str(version_code)]:
        raise ValueError("plugin/build.gradle.kts 的 versionName 和 versionCode 必须与插件清单一致。")


def release_notes(changelog, version):
    headings = list(HEADING.finditer(changelog))
    title = re.compile(rf"\[{re.escape(version)}\](?:[ \t]+-[ \t]+\d{{4}}-\d{{2}}-\d{{2}})?")
    matches = [i for i, heading in enumerate(headings) if title.fullmatch(heading[1].strip())]
    if len(matches) != 1:
        raise ValueError(f"CHANGELOG.md 必须有且仅有一个 ## [{version}] 小节。")
    index = matches[0]
    end = headings[index + 1].start() if index + 1 < len(headings) else len(changelog)
    notes = changelog[headings[index].end():end].strip()
    if not notes:
        raise ValueError(f"CHANGELOG.md 的 {version} 小节为空。")
    return notes


def validate_upgrade(previous, current):
    previous_version, previous_code = previous
    version, version_code = current
    if stable_version(version) <= stable_version(previous_version) or version_code <= previous_code:
        raise ValueError(
            f"版本号和 versionCode 都必须递增。"
            f"已发布 {previous_version}（{previous_code}），准备发布 {version}（{version_code}）。"
        )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--requested-version", default="")
    parser.add_argument("--previous-manifest", type=Path)
    parser.add_argument("--notes-file", type=Path)
    args = parser.parse_args()

    try:
        manifest = load_manifest(Path("plugin.manifest.json"))
        version, version_code = manifest
        validate_gradle(Path("plugin/build.gradle.kts"), version, version_code)
        if args.requested_version:
            if args.requested_version != version:
                raise ValueError("发版输入必须与 plugin.manifest.json 的 version 一致。")
            notes = release_notes(Path("CHANGELOG.md").read_text(encoding="utf-8"), version)
            if args.previous_manifest is not None:
                validate_upgrade(load_manifest(args.previous_manifest), manifest)
            if args.notes_file is not None:
                args.notes_file.write_text(notes + "\n", encoding="utf-8")
        elif args.notes_file is not None or args.previous_manifest is not None:
            raise ValueError("正式发版校验需要填写 --requested-version。")
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")
    print(version)


if __name__ == "__main__":
    main()
