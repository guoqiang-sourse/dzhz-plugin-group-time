"""Post a published plugin release to a configured GitHub Discussion."""

import argparse
import json
import os
import re
import subprocess
import time
from dataclasses import dataclass

from release_metadata import stable_version


DISCUSSION_URL = re.compile(r"https://github\.com/([\w.-]+)/([\w.-]+)/discussions/([1-9][0-9]*)/?", re.ASCII)
REPOSITORY_NAME = re.compile(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
PAGE = "pageInfo { hasNextPage endCursor }"
COMMENT = "id url body author { login __typename }"
MARKET_COMMAND = "/update-market"

DISCUSSION_QUERY = """
query($owner: String!, $repo: String!, $number: Int!, $after: String) {
  viewer { login }
  repository(owner: $owner, name: $repo) {
    viewerCanAdminister
    discussion(number: $number) {
      id locked author { login }
      comments(first: 50, after: $after) {
        PAGE nodes { COMMENT }
      }
    }
  }
}
""".replace("PAGE", PAGE).replace("COMMENT", COMMENT)
REPLIES_QUERY = """
query($id: ID!, $after: String) {
  node(id: $id) {
    ... on DiscussionComment {
      replies(first: 50, after: $after) { PAGE nodes { COMMENT } }
    }
  }
}
""".replace("PAGE", PAGE).replace("COMMENT", COMMENT)
ADD_COMMENT = """
mutation($discussion: ID!, $parent: ID, $body: String!) {
  addDiscussionComment(input: {discussionId: $discussion, replyToId: $parent, body: $body}) {
    comment { id url }
  }
}
"""


@dataclass(frozen=True)
class Release:
    version: str
    notes: str
    asset_url: str

    @property
    def heading(self):
        return f"## v{self.version} 更新"

    def message(self):
        return f"{self.heading}\n\n{self.notes}\n\n## 插件直链\n\n{self.asset_url}"


def read_release(repository, version, payload):
    if not REPOSITORY_NAME.fullmatch(repository):
        raise ValueError("无效的发布仓库地址。")
    stable_version(version)
    tag = f"v{version}"
    if payload["tag_name"] != tag or payload["draft"] or payload["prerelease"]:
        raise ValueError("社区仅同步已经发布的正式版本。")
    name = f"top.dzhz.plugin.grouptime-{version}.zip"
    url = f"https://github.com/{repository}/releases/download/{tag}/{name}"
    if not any(item["name"] == name and item["browser_download_url"] == url and item["state"] == "uploaded"
               for item in payload["assets"]):
        raise ValueError("Release 中没有上传完成的插件 ZIP。")
    notes = (payload.get("body") or "").strip()
    if not notes or any(line.startswith("## 插件直链") for line in notes.splitlines()):
        raise ValueError("Release 说明为空，或已经含有社区保留的「插件直链」标题。")
    return Release(version, notes, url)


def gh(token, args, payload=None):
    env = {key: value for key, value in os.environ.items() if key not in ("RELEASE_TOKEN", "DISCUSSION_TOKEN")}
    env.update(GH_TOKEN=token, GH_PROMPT_DISABLED="1")
    result = subprocess.run(
        ["gh", "api", *args],
        input=json.dumps(payload) if payload is not None else None,
        capture_output=True,
        text=True,
        encoding="utf-8",
        env=env,
        timeout=20,
    )
    if result.returncode:
        detail = result.stderr.strip().replace(token, "[redacted]")
        raise RuntimeError(detail or "GitHub API 请求失败。")
    return json.loads(result.stdout)


class Discussion:
    def __init__(self, token, url):
        match = DISCUSSION_URL.fullmatch(url)
        if match is None:
            raise ValueError("请使用完整的 github.com/组织/仓库/discussions/编号 地址。")
        self.token = token
        self.address = dict(owner=match[1], repo=match[2], number=int(match[3]))
        self.first = self.lookup(None)
        repo = self.first["repository"]
        if not repo or not repo["discussion"]:
            raise ValueError("找不到配置的社区讨论。")
        thread = repo["discussion"]
        if thread["locked"]:
            raise ValueError("配置的社区讨论已锁定。")
        self.id = thread["id"]
        self.viewer = self.first["viewer"]["login"]
        self.thread_author = author_login(thread)
        self.is_admin = repo["viewerCanAdminister"]

    def graphql(self, query, **variables):
        response = gh(self.token, ["graphql", "--input", "-"], dict(query=query, variables=variables))
        if response.get("errors"):
            raise RuntimeError("GitHub GraphQL 请求失败。")
        return response["data"]

    def lookup(self, after):
        return self.graphql(DISCUSSION_QUERY, **self.address, after=after)

    def comments(self):
        first = self.first["repository"]["discussion"]["comments"]
        return all_nodes(first, lambda cursor: self.lookup(cursor)["repository"]["discussion"]["comments"])

    def replies(self, parent):
        def page(cursor):
            return self.graphql(REPLIES_QUERY, id=parent, after=cursor)["node"]["replies"]
        return list(all_nodes(page(None), page))

    def post(self, body, parent=None):
        result = self.graphql(ADD_COMMENT, discussion=self.id, parent=parent, body=body)
        return result["addDiscussionComment"]["comment"]


def all_nodes(page, next_page):
    while True:
        yield from page["nodes"]
        info = page["pageInfo"]
        if not info["hasNextPage"]:
            return
        page = next_page(info["endCursor"])


def author_login(comment):
    return ((comment.get("author") or {}).get("login") or "").casefold()


def existing_update(comments, release, allowed):
    for comment in comments:
        if author_login(comment) not in allowed:
            continue
        lines = comment["body"].splitlines()
        if release.heading in lines and release.asset_url in lines:
            return comment
    return None


def is_market_command(reply, release):
    lines = reply["body"].splitlines()
    if not lines:
        return False
    return lines[0].strip() in (MARKET_COMMAND, f"{MARKET_COMMAND} {release.asset_url}")


def market_receipt(replies, command, release):
    for reply in replies:
        if author_login(reply) != "github-actions" or reply["author"].get("__typename") != "Bot":
            continue
        if command["url"] in reply["body"] and "✅ 已更新在线市场" in reply["body"]:
            if re.search(rf"(?<![\w.])v{re.escape(release.version)}(?![\w.])", reply["body"]):
                return reply["url"]
    return None


def synchronize(discussion, release, *, dry_run=False, wait_seconds=0):
    allowed = {discussion.viewer.casefold(), discussion.thread_author} - {""}
    comment = existing_update(discussion.comments(), release, allowed)
    if comment is None:
        if dry_run:
            return "would_post", "", ""
        comment = discussion.post(release.message())

    replies = discussion.replies(comment["id"])
    commands = [reply for reply in replies if is_market_command(reply, release)]
    for command in commands:
        receipt = market_receipt(replies, command, release)
        if receipt:
            return "market_confirmed", comment["url"], receipt

    command = next((reply for reply in commands if author_login(reply) == discussion.viewer.casefold()), None)
    if command is None:
        if not discussion.is_admin:
            return "awaiting_admin", comment["url"], ""
        if dry_run:
            return "would_request_market", comment["url"], ""
        command = discussion.post(MARKET_COMMAND, parent=comment["id"])

    deadline = time.monotonic() + wait_seconds
    while not dry_run and time.monotonic() < deadline:
        time.sleep(min(15, max(0, deadline - time.monotonic())))
        receipt = market_receipt(discussion.replies(comment["id"]), command, release)
        if receipt:
            return "market_confirmed", comment["url"], receipt
    return "market_pending", comment["url"], command["url"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repository", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--discussion-url", required=True)
    parser.add_argument("--wait-seconds", type=int, choices=(0, 180), default=0)
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()
    try:
        if not REPOSITORY_NAME.fullmatch(args.repository):
            raise ValueError("无效的发布仓库地址。")
        stable_version(args.version)
        release_token = os.environ["RELEASE_TOKEN"]
        discussion_token = os.environ["DISCUSSION_TOKEN"]
        if not release_token or not discussion_token:
            raise ValueError("缺少 GitHub 读取或社区发布凭证。")
        payload = gh(release_token, [f"repos/{args.repository}/releases/tags/v{args.version}"])
        release = read_release(args.repository, args.version, payload)
        discussion = Discussion(discussion_token, args.discussion_url)
        status, comment, detail = synchronize(
            discussion, release, dry_run=args.dry_run, wait_seconds=args.wait_seconds,
        )
    except (KeyError, ValueError, RuntimeError, OSError, subprocess.TimeoutExpired) as error:
        parser.exit(1, f"社区同步失败：{error}\n")

    messages = {
        "would_post": "将发出社区更新跟帖。",
        "would_request_market": "已有社区跟帖，可以发送市场更新命令。",
        "awaiting_admin": "已同步社区跟帖，等待管理员发送 /update-market。",
        "market_pending": "已发送市场更新命令，尚未确认索引更新。",
        "market_confirmed": "社区机器人已确认市场版本更新。",
    }
    summary = "\n".join(line for line in (messages[status], comment, detail) if line) + "\n"
    print(summary, end="")
    if summary_file := os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(summary_file, "a", encoding="utf-8") as output:
            output.write(summary)


if __name__ == "__main__":
    main()
