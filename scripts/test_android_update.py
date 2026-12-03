from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from android_update import apk_name, apk_url, merge_entry, prepare_entry


def entry(code):
    return {"versionCode": code, "versionName": f"build-{code}", "apk": apk_url(code), "sha256": "a" * 64}


class AndroidUpdateTest(unittest.TestCase):
    def test_merging_one_channel_keeps_the_others_and_is_idempotent(self):
        current = {"stable": entry(1), "prerelease": entry(2), "snapshot": entry(3)}
        candidate = {"prerelease": entry(4)}
        merged = merge_entry(current, candidate)
        self.assertEqual(merged, {"stable": entry(1), "prerelease": entry(4), "snapshot": entry(3)})
        self.assertEqual(merge_entry(merged, candidate), merged)
        self.assertEqual(merge_entry(merged, {"snapshot": entry(3)}), merged)
        self.assertEqual(merge_entry({}, candidate), candidate)

    def test_version_code_must_increase_across_channels(self):
        current = {"stable": entry(1), "snapshot": entry(5)}
        for code in (4, 5):
            with self.subTest(code=code), self.assertRaisesRegex(ValueError, "highest: 5"):
                merge_entry(current, {"stable": entry(code)})

    def test_unexpected_candidate_metadata_cannot_be_published(self):
        for fields in ({"apk": "https://github.com/other.apk"}, {"sha256": "missing"}, {"versionCode": True}):
            with self.subTest(fields=fields), self.assertRaises(ValueError):
                merge_entry({}, {"stable": entry(2) | fields})
        with self.assertRaisesRegex(ValueError, "exactly one channel"):
            merge_entry({}, {"stable": entry(2), "snapshot": entry(3)})

    def test_package_uses_the_exact_signed_apk_bytes_and_matching_manifest(self):
        with TemporaryDirectory() as directory:
            apk = Path(directory) / apk_name(5)
            apk.write_bytes(b"signed APK")
            with patch("android_update.subprocess.check_output", return_value=(
                "package: name='org.opents.android' versionCode='5' versionName='build-5'\n"
            )) as badging:
                prepared = prepare_entry("stable", 5, "build-5", apk, "/sdk/aapt2")
                self.assertEqual(prepared, {"stable": entry(5) | {"sha256": sha256(b"signed APK").hexdigest()}})
                badging.assert_called_with(["/sdk/aapt2", "dump", "badging", str(apk)], text=True)
                with self.assertRaisesRegex(ValueError, "does not match"):
                    prepare_entry("stable", 5, "other-version", apk, "/sdk/aapt2")


    def test_semantic_release_tag_matches_version_name_and_keeps_legacy_entries(self):
        with TemporaryDirectory() as directory:
            apk = Path(directory) / apk_name(6)
            apk.write_bytes(b"signed APK")
            with patch("android_update.subprocess.check_output", return_value=(
                "package: name='org.opents.android' versionCode='6' versionName='1.0.0'\n"
            )):
                candidate = prepare_entry("prerelease", 6, "1.0.0", apk, "/sdk/aapt2", "v1.0.0")
                self.assertIn("/v1.0.0/", candidate["prerelease"]["apk"])
                self.assertEqual(merge_entry({"stable": entry(5)}, candidate),
                                 {"stable": entry(5), **candidate})
                candidate["prerelease"]["apk"] = apk_url(6, "v2.0.0")
                with self.assertRaisesRegex(ValueError, "Invalid production APK URL"):
                    merge_entry({}, candidate)
                with self.assertRaisesRegex(ValueError, "match versionName"):
                    prepare_entry("prerelease", 6, "1.0.0", apk, "/sdk/aapt2", "v2.0.0")
