from copy import deepcopy
import unittest

from discussion_sync import all_nodes, read_release, synchronize


REPOSITORY = "guoqiang-sourse/dzhz-plugin-group-time"
ZIP = f"https://github.com/{REPOSITORY}/releases/download/v1.2.0/top.dzhz.plugin.grouptime-1.2.0.zip"
THREAD = "https://github.com/xjtu-dzhz/dzhz/discussions/700"
RELEASE_DATA = {
    "tag_name": "v1.2.0",
    "draft": False,
    "prerelease": False,
    "body": "- A new feature.",
    "assets": [{"name": "top.dzhz.plugin.grouptime-1.2.0.zip", "browser_download_url": ZIP, "state": "uploaded"}],
}


def comment(number, body, author="publisher", kind="User"):
    return {
        "id": str(number),
        "url": f"{THREAD}#discussioncomment-{number}",
        "body": body,
        "author": {"login": author, "__typename": kind},
    }


class FakeDiscussion:
    def __init__(self, *, admin=True):
        self.is_admin = admin
        self.viewer = "publisher"
        self.thread_author = "owner"
        self.top_level = []
        self.nested = {}
        self.posts = []

    def comments(self):
        return iter(self.top_level)

    def replies(self, parent):
        return self.nested.get(parent, [])

    def post(self, body, parent=None):
        posted = comment(len(self.posts) + 1, body)
        self.posts.append((body, parent))
        if parent is None:
            self.top_level.append(posted)
        else:
            self.nested.setdefault(parent, []).append(posted)
        return posted


class DiscussionSyncTest(unittest.TestCase):
    def setUp(self):
        self.release = read_release(REPOSITORY, "1.2.0", RELEASE_DATA)

    def test_rejects_drafts_prereleases_or_untrusted_assets(self):
        for field, value in (("draft", True), ("prerelease", True), ("tag_name", "v9.9.9"), ("assets", [])):
            with self.subTest(field=field), self.assertRaises(ValueError):
                read_release(REPOSITORY, "1.2.0", {**RELEASE_DATA, field: value})
        invalid = deepcopy(RELEASE_DATA)
        invalid["assets"][0]["browser_download_url"] = "https://other.example/plugin.zip"
        with self.assertRaises(ValueError):
            read_release(REPOSITORY, "1.2.0", invalid)

    def test_admin_posts_a_single_update_and_command_across_retries(self):
        discussion = FakeDiscussion()
        result = synchronize(discussion, self.release)
        self.assertEqual(result[0], "market_pending")
        self.assertEqual(discussion.posts, [(self.release.message(), None), ("/update-market", "1")])
        self.assertIn(f"## 插件直链\n\n{ZIP}", discussion.posts[0][0])
        self.assertEqual(synchronize(discussion, self.release), result)
        self.assertEqual(len(discussion.posts), 2)

    def test_non_admin_posts_update_without_triggering_market(self):
        discussion = FakeDiscussion(admin=False)
        result = synchronize(discussion, self.release)
        self.assertEqual(result, ("awaiting_admin", comment(1, "")["url"], ""))
        self.assertEqual(len(discussion.posts), 1)

    def test_dry_run_posts_neither_update_nor_command(self):
        discussion = FakeDiscussion()
        self.assertEqual(synchronize(discussion, self.release, dry_run=True)[0], "would_post")
        discussion.top_level.append(comment(10, self.release.message(), "owner"))
        self.assertEqual(synchronize(discussion, self.release, dry_run=True)[0], "would_request_market")
        self.assertEqual(discussion.posts, [])

    def test_recognizes_receipt_only_from_bot_for_matching_command_and_version(self):
        discussion = FakeDiscussion()
        discussion.top_level.append(comment(10, self.release.message(), "owner"))
        command = comment(11, "/update-market", "first-admin")
        receipt_body = f"> {command['url']}\n\n✅ 已更新在线市场：小组约时间 v1.2.0（versionCode 4）"
        discussion.nested["10"] = [command, comment(12, receipt_body, "random-user")]
        self.assertEqual(synchronize(discussion, self.release, dry_run=True)[0], "would_request_market")
        discussion.nested["10"].append(comment(13, receipt_body.replace("v1.2.0", "v1.2.01"), "github-actions", "Bot"))
        self.assertEqual(synchronize(discussion, self.release, dry_run=True)[0], "would_request_market")
        receipt = comment(14, receipt_body, "github-actions", "Bot")
        discussion.nested["10"].append(receipt)
        self.assertEqual(synchronize(discussion, self.release)[::2], ("market_confirmed", receipt["url"]))
        self.assertEqual(discussion.posts, [])

    def test_reads_all_comment_pages(self):
        first = {"nodes": [1], "pageInfo": {"hasNextPage": True, "endCursor": "page2"}}
        second = {"nodes": [2], "pageInfo": {"hasNextPage": False}}
        self.assertEqual(list(all_nodes(first, {"page2": second}.__getitem__)), [1, 2])
