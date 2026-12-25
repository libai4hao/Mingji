# SPDX-FileCopyrightText: 2026 ybblab
# SPDX-License-Identifier: Apache-2.0

import base64
import json
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from check_repository import (
    APP, BUILD, PROBE, PROTOCOL, ROOT, STORE, localization_errors, manifest_errors, migration_steps,
    native_provenance_errors, readme_download_errors, readme_errors, repository_errors, rule_field_errors,
    test_count_errors, version_errors,
)
from release import (MANIFEST_KEYS, build_identity, check_release_body, download_notice, load_download_pages,
                     sign_manifest)


class RepositoryContractsTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        self.aidl = next((ROOT / PROBE).rglob("IProbeService.aidl")).relative_to(ROOT)
        for path in (self.aidl, PROTOCOL, STORE, BUILD):
            self.put(path, (ROOT / path).read_text(encoding="utf-8"))
        self.key = self.root / "manifest-test-key.pem"
        subprocess.run(["openssl", "genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256",
                        "-out", str(self.key)], check=True, capture_output=True)
        public = self.root / "manifest-test-key.der"
        subprocess.run(["openssl", "pkey", "-in", str(self.key), "-pubout", "-outform", "DER",
                        "-out", str(public)], check=True, capture_output=True)
        self.put(Path(MANIFEST_KEYS), json.dumps({"keys": [
            {"id": "test-key", "public_key": base64.b64encode(public.read_bytes()).decode("ascii")}]}))
        self.git("init", "-q")
        self.git("add", ".")
        self.commit("Initial fixture")

    def git(self, *args):
        subprocess.run(["git", *args], cwd=self.root, check=True, capture_output=True)

    def commit(self, title):
        self.git("-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                 "-c", "core.hooksPath=/dev/null", "commit", "-qm", title)

    def put(self, path, text):
        target = self.root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(text, encoding="utf-8")

    def test_aidl_comments_do_not_require_a_bump_but_contract_edits_do(self):
        original = (self.root / self.aidl).read_text(encoding="utf-8")
        self.put(self.aidl, "// clarification\n" + original)
        self.assertEqual(list(version_errors(self.root, "HEAD")), [])
        self.put(self.aidl, original.replace("interface IProbeService {", "interface IProbeService {\n    void example();"))
        self.assertIn("increase ProbeProtocol.VERSION", "\n".join(version_errors(self.root, "HEAD")))
        (self.root / self.aidl).unlink()
        self.assertIn("increase ProbeProtocol.VERSION", "\n".join(version_errors(self.root, "HEAD")))

    def test_schema_change_needs_both_a_version_bump_and_an_upgrade_step(self):
        old = (self.root / STORE).read_text(encoding="utf-8")
        step = max(migration_steps(old)) + 1
        # Either form of the statement, so the test survives "IF NOT EXISTS" being added.
        updated = re.sub(r"CREATE TABLE (?:IF NOT EXISTS )?meta \(key TEXT PRIMARY KEY, value INTEGER NOT NULL\)",
                         "CREATE TABLE meta (key TEXT PRIMARY KEY, value INTEGER)", old)
        self.put(STORE, updated)
        self.assertIn("increase the database version", "\n".join(version_errors(self.root, "HEAD")))
        updated = re.sub(r'const val VERSION = \d+', f'const val VERSION = {step}', updated)
        self.put(STORE, updated)
        self.assertIn("add an onUpgrade step", "\n".join(version_errors(self.root, "HEAD")))
        updated = updated.replace("fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {",
                                  "fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {\n"
                                  f"        if (oldVersion < {step}) updateMeta(db)")
        self.put(STORE, updated)
        self.assertEqual(list(version_errors(self.root, "HEAD")), [])

    def test_runtime_table_loop_sql_is_not_a_schema_definition(self):
        old = (self.root / STORE).read_text(encoding="utf-8")
        dynamic = '        for (table in tables) db.execSQL("DROP TABLE IF EXISTS `$table`")\n'
        self.put(STORE, old.replace("    override fun onUpgrade(", dynamic + "    override fun onUpgrade(", 1))
        self.assertEqual(list(version_errors(self.root, "HEAD")), [])

    def test_release_version_changes_need_a_matching_release_commit(self):
        old = (self.root / BUILD).read_text(encoding="utf-8")
        identity = build_identity(old)
        major, minor, patch = map(int, identity["version_name"].split("-")[0].split("."))
        version = f"{major}.{minor}.{patch + 1}"
        newer = old.replace(f'versionName = "{identity["version_name"]}"', f'versionName = "{version}"')
        newer = re.sub(r'versionCode = \d+', f'versionCode = {identity["version_code"] + 1}', newer)
        self.put(BUILD, newer)
        self.assertIn(f"only Release {version}", "\n".join(version_errors(self.root, "HEAD")))
        self.git("add", str(BUILD))
        self.commit(f"Release {version}")
        self.assertEqual(list(version_errors(self.root, "HEAD^")), [])

    def test_documented_test_totals_follow_the_test_annotations(self):
        self.put(Path("code/app/src/test/java/com/libai4hao/mingji/OneTest.kt"),
                 "class OneTest {\n    @Test\n    fun a() {}\n    @Test\n    fun b() {}\n}\n")
        self.put(Path("code/core/probe/src/test/java/com/libai4hao/mingji/probe/TwoTest.kt"),
                 "class TwoTest {\n    @Test\n    fun a() {}\n}\n")
        self.put(Path("code/core/adb/src/test/java/com/libai4hao/mingji/adb/ThreeTest.kt"),
                 "class ThreeTest {\n    @Test\n    fun a() {}\n    @Test\n    fun b() {}\n    @Test\n    fun c() {}\n}\n")
        self.put(Path("code/core/util/src/test/java/com/libai4hao/mingji/util/FourTest.kt"),
                 "class FourTest {\n    @Test\n    fun a() {}\n}\n")
        self.put(Path("docs/CODE_MAP.md"),
                 "测试合计 7 例（`:app` 2 例、`:core:probe` 1 例、`:core:adb` 3 例、`:core:util` 1 例）\n")
        self.put(Path("docs/PRD.md"), "当前 7 例单测 0 失败\n")
        self.assertEqual(list(test_count_errors(self.root)), [])
        self.put(Path("docs/CODE_MAP.md"),
                 "测试合计 8 例（`:app` 2 例、`:core:probe` 1 例、`:core:adb` 3 例、`:core:util` 1 例）\n")
        self.assertIn("says 8 tests", "\n".join(test_count_errors(self.root)))
        self.put(Path("docs/CODE_MAP.md"),
                 "测试合计 7 例（`:app` 2 例、`:core:probe` 2 例、`:core:adb` 3 例、`:core:util` 1 例）\n")
        self.put(Path("docs/PRD.md"), "当前 8 例单测 0 失败\n")
        errors = "\n".join(test_count_errors(self.root))
        self.assertIn("`:core:probe` says 2 tests", errors)
        self.assertIn("docs/PRD.md: says 8 tests", errors)
        self.put(Path("docs/CODE_MAP.md"),
                 "测试合计 9 例（`:app` 2 例、`:core:probe` 2 例、`:core:adb` 3 例、`:core:util` 2 例）\n")
        self.put(Path("docs/PRD.md"), "当前 9 例单测 0 失败\n")
        self.assertIn("`:core:util` says 2 tests", "\n".join(test_count_errors(self.root)))

    def test_each_locale_needs_names_and_both_forms_of_traced_method_lookup_are_supported(self):
        assets = APP / "src/main/assets/rules/access_categories.json"
        res = APP / "src/main/res"
        self.put(assets, '{"categories":[{"id":"clipboard","calls":["IClipboard.read"]}],"groups":[]}')
        values = """<resources><string name="cat_clipboard">Read</string>
            <string name="catd_clipboard">Text</string><string name="act_iclipboard_read">Get</string>
            <string name="app_label">Mingji</string><string name="package" translatable="false">org.example</string>
            </resources>"""
        self.put(res / "values/strings.xml", values)
        self.put(res / "values-zh/strings.xml", values.replace('<string name="app_label">Mingji</string>', ''))
        self.assertEqual(list(localization_errors(self.root)),
                         ["code/app/src/main/res/values-zh: missing string app_label"])
        self.put(res / "values-zh/strings.xml", values)
        self.assertEqual(list(localization_errors(self.root)), [])

    def test_release_body_checks_language_order_and_bullet_count(self):
        chinese = "- 第一項\n- 第二項\n- 第三項"
        english = "- First\n- Second\n- Third"
        check_release_body(f"{chinese}\n\n{english}\n")
        with self.assertRaisesRegex(ValueError, "Chinese first"):
            check_release_body(f"{english}\n\n{chinese}")
        with self.assertRaisesRegex(ValueError, "three to five"):
            check_release_body(f"{chinese}\n\n- First")

    def test_native_provenance_rejects_packaged_files_with_changed_bytes(self):
        native = Path("code/third_party/libadb")
        adb = Path("code/core/adb/src/main")
        for path in (native, adb / "assets/licenses/libadb", adb / "jniLibs"):
            shutil.copytree(ROOT / path, self.root / path)
        self.assertEqual(list(native_provenance_errors(self.root)), [])
        library = next((self.root / adb / "jniLibs").rglob("libadb.so"))
        library.write_bytes(b"other")
        self.assertIn("SHA-256 differs", "\n".join(native_provenance_errors(self.root)))

    def test_translations_keep_the_sections_and_table_rows_of_the_readme(self):
        page = "# Title\n\n## Features\n\n| Feature | What |\n| --- | --- |\n| One | First |\n"
        self.put(Path("README.md"), page)
        self.put(Path("docs/readme/README.en.md"), page)
        self.assertEqual(list(readme_errors(self.root)), [])
        self.put(Path("docs/readme/README.de.md"), page.replace("| One | First |\n", ""))
        self.assertIn("keep the sections and table rows of README.md", "\n".join(readme_errors(self.root)))

    def test_download_pages_come_from_the_one_hand_edited_file(self):
        self.put(Path("docs/download-pages.json"),
                 '{"pages": [{"id": "lanzou", "name": "蓝奏云", "url": "https://host.lanzoub.com/iabc"}]}')
        self.assertEqual(load_download_pages(self.root),
                         [dict(id="lanzou", name="蓝奏云", url="https://host.lanzoub.com/iabc")])
        # A file that is not there simply names no page; the app then keeps its built-in one.
        (self.root / "docs/download-pages.json").unlink()
        self.assertEqual(load_download_pages(self.root), [])
        # A page that cannot be opened is refused here rather than published into the manifest.
        for broken in ('{"pages": [{"id": "lanzou", "name": "蓝奏云", "url": "http://host/iabc"}]}',
                       '{"pages": [{"id": "a", "name": "A", "url": "https://a.example/x"},'
                       ' {"id": "a", "name": "B", "url": "https://b.example/x"}]}',
                       '{"pages": {}}'):
            self.put(Path("docs/download-pages.json"), broken)
            with self.assertRaises(ValueError):
                load_download_pages(self.root)

    def put_manifest(self, text, signed=True):
        self.put(Path("docs/release.json"), text)
        if signed:
            manifest = self.root / "docs/release.json"
            sign_manifest(manifest, manifest.with_name(manifest.name + ".sig"), self.key, "test-key")

    def test_the_published_manifest_must_carry_a_valid_signature(self):
        agreed = '{"tag": "v0.1.0", "version_name": "0.1.0", "apk": "mingji-0.1.0.apk", ' \
                 '"size_bytes": 123, "sha256": "' + "a" * 64 + '"}'
        self.put_manifest(agreed)
        self.assertEqual(list(manifest_errors(self.root)), [])
        # A manifest changed after signing, or signed by a key the app does not ship, is refused.
        self.put_manifest(agreed.replace("123", "124"), signed=False)
        self.assertIn("does not verify", "\n".join(manifest_errors(self.root)))
        sign_manifest(self.root / "docs/release.json", self.root / "docs/release.json.sig", self.key, "other-key")
        self.assertIn("unknown key id", "\n".join(manifest_errors(self.root)))
        # And so is a manifest with no signature file beside it.
        (self.root / "docs/release.json.sig").unlink()
        self.assertIn("missing docs/release.json.sig", "\n".join(manifest_errors(self.root)))

    def test_the_published_manifest_matches_the_hand_edited_pages(self):
        page = '{"id": "lanzou", "name": "蓝奏云", "url": "https://host.lanzoub.com/iabc"}'
        self.put(Path("docs/download-pages.json"), '{"pages": [' + page + ']}')
        agreed = '{"tag": "v0.1.0", "version_name": "0.1.0", "apk": "mingji-0.1.0.apk", ' \
                 '"size_bytes": 123, "sha256": "' + "a" * 64 + '", ' \
                 '"download_pages": [' + page + ']}'
        self.put_manifest(agreed)
        self.assertEqual(list(manifest_errors(self.root)), [])
        # A link filled in by hand but never synced into the manifest is what this check exists for.
        self.put_manifest(agreed.replace("host.lanzoub.com/iabc", "host.lanzoub.com/inew"))
        self.assertIn("run python code/scripts/release.py sync-pages", "\n".join(manifest_errors(self.root)))
        # So is a handle-edited file the manifest does not name at all.
        self.put_manifest(agreed.replace(', "download_pages": [' + page + ']', ""))
        self.assertIn("names no download_pages", "\n".join(manifest_errors(self.root)))
        # The manifest's own version has to match its tag and its asset, whatever the build says.
        self.put_manifest(agreed.replace('"apk": "mingji-0.1.0.apk"', '"apk": "mingji-0.1.1.apk"'))
        self.assertIn("is not the asset of version", "\n".join(manifest_errors(self.root)))
        # A manifest without the list and without any page to name is simply an older one.
        (self.root / "docs/download-pages.json").unlink()
        self.put_manifest(agreed.replace(', "download_pages": [' + page + ']', ""))
        self.assertEqual(list(manifest_errors(self.root)), [])

    def test_readme_links_use_the_hand_edited_download_pages(self):
        page = '{"id": "lanzou", "name": "蓝奏云", "url": "https://host.lanzoub.com/iabc"}'
        self.put(Path("docs/download-pages.json"), '{"pages": [' + page + ']}')
        self.put(Path("README.md"), "国内下载：[蓝奏云](https://host.lanzoub.com/iabc)\n")
        self.put(Path("docs/readme/README.en.md"), "[Lanzou](https://host.lanzoub.com/iabc)\n")
        self.assertEqual(list(readme_download_errors(self.root)), [])
        # A package upload whose README link was not updated is caught before a reader sees it.
        self.put(Path("README.md"), "国内下载：[蓝奏云](https://host.lanzoub.com/iold)\n")
        errors = "\n".join(readme_download_errors(self.root))
        self.assertIn("README.md: manual download link for 蓝奏云", errors)
        self.assertNotIn("README.en.md", errors)
        # A page disabled in the list is not required in the README.
        self.put(Path("README.md"), "no link here\n")
        self.put(Path("docs/download-pages.json"),
                 '{"pages": [{"id": "lanzou", "name": "蓝奏云", "url": "https://host.lanzoub.com/iabc", "enabled": false}]}')
        self.assertEqual(list(readme_download_errors(self.root)), [])

    def test_low_sensitivity_attention_rules_are_checked(self):
        rules = self.root / "code/app/src/main/assets/rules"
        self.put(Path("code/app/src/main/assets/rules/manage.json"), json.dumps({
            "sharedUsers": ["u0"], "corePackages": ["c"], "protectedPackages": ["p"],
            "cautionPackages": ["k"], "cautionPrefixes": ["q."],
        }))
        self.put(Path("code/app/src/main/assets/rules/access_categories.json"), json.dumps({
            "categories": [dict(id="installed_apps", ops=["READ"]), dict(id="clipboard_read", ops=["READ"])]
        }))
        attention = {
            "items": [dict(id="frequent_low", notify=False, kinds=["third_party"])],
            "frequentPerHour": 60, "lowSensitivityCategories": ["installed_apps"],
        }
        self.put(Path("code/app/src/main/assets/rules/attention.json"), json.dumps(attention))
        self.assertEqual(list(rule_field_errors(self.root)), [])
        # A typo or an emptied list silently changes which reads count as routine, so both are refused.
        for low in ([], ["installed_app"]):
            self.put(Path("code/app/src/main/assets/rules/attention.json"),
                     json.dumps(dict(attention, lowSensitivityCategories=low)))
            self.assertIn("lowSensitivityCategories", "\n".join(rule_field_errors(self.root)))
        # The folded item must exist and must never be posted as an alert.
        self.put(Path("code/app/src/main/assets/rules/attention.json"),
                 json.dumps(dict(attention, items=[dict(id="frequent", notify=True, kinds=["third_party"])])))
        self.assertIn("must include frequent_low", "\n".join(rule_field_errors(self.root)))
        self.put(Path("code/app/src/main/assets/rules/attention.json"),
                 json.dumps(dict(attention, items=[dict(id="frequent_low", notify=True, kinds=["third_party"])])))
        self.assertIn("notify false", "\n".join(rule_field_errors(self.root)))

    def test_download_notice_names_the_page_and_the_signing_switch(self):
        page = '{"id": "lanzou", "name": "蓝奏云", "url": "https://host.lanzoub.com/iabc"}'
        self.put(Path("docs/download-pages.json"), '{"pages": [' + page + ']}')
        notice = download_notice(self.root)
        self.assertIn("https://host.lanzoub.com/iabc", notice)
        self.assertIn("手动下载与升级提示", notice)
        self.assertIn("签名不同", notice)
        self.assertIn("independent certificate", notice)
        self.assertIn("export your records", notice)
        # Without a page the footer still carries the signing/export warning, just no link.
        (self.root / "docs/download-pages.json").unlink()
        without = download_notice(self.root)
        self.assertNotIn("lanzoub.com", without)
        self.assertIn("签名不同", without)

    def test_repository_rejects_force_added_ignored_files(self):
        self.put(Path(".gitignore"), "/ignored.txt\n")
        self.put(Path("ignored.txt"), "private")
        self.git("add", "-f", "ignored.txt")
        self.assertEqual(list(repository_errors(self.root, None)),
                         ["ignored.txt: tracked file matches the repository's ignore rules"])

    def test_a_base_commit_missing_from_the_clone_is_rejected_with_a_hint(self):
        # github.event.before can point at a commit a force-push removed; git would only say "bad object".
        with self.assertRaises(ValueError) as caught:
            list(repository_errors(self.root, "1" * 40))
        message = str(caught.exception)
        self.assertIn("1" * 40, message)
        self.assertIn("no longer in this clone", message)
        self.assertIn("git merge-base origin/main HEAD", message)

    def test_missing_base_hint_follows_the_remote_default_branch(self):
        # Clones whose default branch is not main should get a hint they can paste as-is.
        self.git("update-ref", "refs/remotes/origin/trunk", "HEAD")
        self.git("symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/trunk")
        with self.assertRaises(ValueError) as caught:
            list(repository_errors(self.root, "1" * 40))
        self.assertIn("git merge-base origin/trunk HEAD", str(caught.exception))


if __name__ == "__main__":
    unittest.main()
