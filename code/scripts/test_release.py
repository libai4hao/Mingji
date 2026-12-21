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

    def trusted_manifest(self, root, **changes):
        data = {
            "package": "com.libai4hao.mingji",
            "signing_certificate_sha256": "a" * 64,
        }
        data.update(changes)
        path = root / "trusted.json"
        path.write_text(json.dumps(data), encoding="utf-8")
        return path

    def test_the_published_package_and_signer_are_anchored_to_the_existing_manifest(self):
        path, apk = self.assets(package="com.libai4hao.mingji", signing_certificate_sha256="a" * 64)
        trusted = self.trusted_manifest(path.parent)
        self.assertEqual("v1.2.3", release.verify_published("v1.2.3", path, apk, trusted)["tag"])

    def test_a_changed_package_or_signer_is_refused(self):
        path, apk = self.assets(package="com.example.other", signing_certificate_sha256="a" * 64)
        with self.assertRaisesRegex(ValueError, "package"):
            release.verify_published("v1.2.3", path, apk, self.trusted_manifest(path.parent))
        path, apk = self.assets(package="com.libai4hao.mingji", signing_certificate_sha256="b" * 64)
        with self.assertRaisesRegex(ValueError, "signing_certificate_sha256"):
            release.verify_published("v1.2.3", path, apk, self.trusted_manifest(path.parent))


class SignerDigestTest(unittest.TestCase):
    def test_old_and_scheme_qualified_signer_lines_both_parse(self):
        digest = "a" * 64
        old = f"Signer #1 certificate SHA-256 digest: {digest.upper()}\n"
        new = (
            "Number of signers: 1\n"
            f"V2 Signer: certificate SHA-256 digest: {digest}\n"
            f"V3.0 Signer: certificate SHA-256 digest: {digest}\n"
        )
        self.assertEqual({digest}, release.signer_digests(old))
        self.assertEqual({digest}, release.signer_digests(new))

    def test_a_second_signer_or_no_sha256_is_not_hidden(self):
        self.assertEqual({"a" * 64, "b" * 64}, release.signer_digests(
            f"V3.0 Signer: certificate SHA-256 digest: {'a' * 64}\n"
            f"V3.0 Signer: certificate SHA-256 digest: {'b' * 64}\n"))
        self.assertEqual(set(), release.signer_digests(
            "V3.0 Signer: certificate SHA-1 digest: 93466abf4522246eb5e077d0d837d35e40eda068\n"))


if __name__ == "__main__":
    unittest.main()