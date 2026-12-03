from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from release_metadata import load_manifest, release_notes, stable_version, validate_gradle, validate_upgrade


class ReleaseMetadataTest(unittest.TestCase):
    def test_only_requested_notes_are_returned(self):
        source = (
            "# 更新日志\n\n## [Unreleased]\n\n- 尚未公开\n\n"
            "## [1.2.0] - 2026-12-03\n\n- 新功能\n\n### 细节\n\n- 细节\n\n"
            "## [1.1.1]\n\n- 上一版\n"
        )
        self.assertEqual(release_notes(source, "1.2.0"), "- 新功能\n\n### 细节\n\n- 细节")

    def test_missing_duplicate_or_empty_notes_fail(self):
        for source in ("## [Unreleased]\n- 草稿", "## [1.2.0]\n", "## [1.2.0]\n- 每次\n## [1.2.0]\n- 重复"):
            with self.subTest(source=source), self.assertRaises(ValueError):
                release_notes(source, "1.2.0")

    def test_only_stable_semver_is_accepted(self):
        self.assertEqual(stable_version("1.10.0"), (1, 10, 0))
        for version in ("01.2.3", "v1.2.3", "1.2", "1.2.3-rc.1", "1.2.3+build"):
            with self.subTest(version=version), self.assertRaises(ValueError):
                stable_version(version)

    def test_versions_and_codes_both_increase(self):
        validate_upgrade(("1.9.0", 5), ("1.10.0", 6))
        for current in (("1.9.0", 6), ("1.8.1", 6), ("1.10.0", 5), ("1.10.0", 4)):
            with self.subTest(current=current), self.assertRaises(ValueError):
                validate_upgrade(("1.9.0", 5), current)

    def test_gradle_must_match_the_manifest(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "build.gradle.kts"
            path.write_text('    versionCode = 3\n    versionName = "1.1.1"\n', encoding="utf-8")
            validate_gradle(path, "1.1.1", 3)
            with self.assertRaises(ValueError):
                validate_gradle(path, "1.1.1", 4)
            with self.assertRaises(ValueError):
                validate_gradle(path, "1.1.2", 3)

    def test_boolean_and_nonpositive_version_codes_fail(self):
        with TemporaryDirectory() as directory:
            path = Path(directory) / "plugin.manifest.json"
            for code in ("true", "0", "3.0"):
                with self.subTest(code=code), self.assertRaises(ValueError):
                    path.write_text(f'{{"version":"1.1.1", "versionCode":{code}}}', encoding="utf-8")
                    load_manifest(path)
