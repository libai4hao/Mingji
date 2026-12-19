# SPDX-FileCopyrightText: 2026 ybblab
# SPDX-License-Identifier: Apache-2.0

"""Checks for the published release assets before the mirror branch is written."""

import hashlib
import json
import shutil
import tempfile
import unittest
from pathlib import Path

import release


class PublishedReleaseTest(unittest.TestCase):
    def assets(self, data=b"apk-bytes", **changes):
        root = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, root, True)
        apk = root / "mingji-1.2.3.apk"
        apk.write_bytes(data)
        manifest = {
            "version_name": "1.2.3",
            "tag": "v1.2.3",
            "apk": apk.name,
            "size_bytes": len(data),
            "sha256": hashlib.sha256(data).hexdigest(),
        }
        manifest.update(changes)
        path = root / "release.json"
        path.write_text(json.dumps(manifest), encoding="utf-8")
        return path, apk

    def test_a_matching_pair_passes(self):
        path, apk = self.assets()
        self.assertEqual("v1.2.3", release.verify_published("v1.2.3", path, apk)["tag"])

    def test_a_changed_digest_is_refused(self):
        path, apk = self.assets(sha256="0" * 64)
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            release.verify_published("v1.2.3", path, apk)

    def test_a_changed_size_is_refused(self):
        path, apk = self.assets(size_bytes=999)
        with self.assertRaisesRegex(ValueError, "size"):
            release.verify_published("v1.2.3", path, apk)

    def test_another_tag_or_apk_name_is_refused(self):
        path, apk = self.assets(tag="v9.9.9")
        with self.assertRaisesRegex(ValueError, "Manifest"):
            release.verify_published("v1.2.3", path, apk)
        path, apk = self.assets(apk="someone-elses.apk")
        with self.assertRaisesRegex(ValueError, "names APK"):
            release.verify_published("v1.2.3", path, apk)


if __name__ == "__main__":
    unittest.main()