# SPDX-FileCopyrightText: 2026 ybblab
# SPDX-License-Identifier: Apache-2.0

"""Checks for the published manifest's size and digest fields."""

import json
import tempfile
import unittest
from pathlib import Path

from check_repository import digest_format_errors, manifest_errors, published_manifest_errors


def manifest(**changes):
    data = {
        "version_name": "1.2.3",
        "tag": "v1.2.3",
        "apk": "mingji-1.2.3.apk",
        "size_bytes": 123,
        "sha256": "a" * 64,
    }
    data.update(changes)
    return data


class PublishedManifestTest(unittest.TestCase):
    def test_equal_digests_have_no_errors(self):
        self.assertEqual([], published_manifest_errors(manifest(), manifest()))

    def test_sha256_mismatch_is_reported(self):
        errors = published_manifest_errors(manifest(), manifest(sha256="b" * 64))
        self.assertTrue(any("sha256" in e for e in errors), errors)

    def test_size_mismatch_is_reported(self):
        errors = published_manifest_errors(manifest(), manifest(size_bytes=124))
        self.assertTrue(any("size_bytes" in e for e in errors), errors)

    def test_malformed_digest_and_size_are_reported(self):
        errors = digest_format_errors(manifest(sha256="nope", size_bytes=0))
        self.assertTrue(any("sha256" in e for e in errors), errors)
        self.assertTrue(any("size_bytes" in e for e in errors), errors)

    def test_manifest_errors_checks_digest_shape(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "docs").mkdir()
            (root / "docs/release.json").write_text(
                json.dumps(manifest(sha256="nope", size_bytes=-1)), encoding="utf-8")
            errors = list(manifest_errors(root))
            self.assertTrue(any("sha256" in e for e in errors), errors)
            self.assertTrue(any("size_bytes" in e for e in errors), errors)


if __name__ == "__main__":
    unittest.main()
