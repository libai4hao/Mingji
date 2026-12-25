#!/usr/bin/env python3
# SPDX-FileCopyrightText: 2026 ybblab
# SPDX-License-Identifier: Apache-2.0

"""Check repository contracts that Android Lint and the build cannot see."""

import argparse
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path
from xml.etree import ElementTree

from release import MANIFEST_KEYS, build_identity, load_download_pages, verify_manifest

ROOT = Path(__file__).resolve().parents[2]
README = Path("README.md")
READMES = Path("docs/readme")
APP = Path("code/app")
ADB = Path("code/core/adb")
PROBE = Path("code/core/probe")
UTIL = Path("code/core/util")
KOTLIN = Path("src/main/java/com/libai4hao/mingji")
STORE = APP / KOTLIN / "data/MingjiStore.kt"
PROTOCOL = PROBE / KOTLIN / "probe/ProbeProtocol.kt"
BUILD = APP / "build.gradle.kts"
RULES = APP / "src/main/assets/rules"
DDL = re.compile(
    r'\bdb\.execSQL\s*\(\s*("""|")\s*((?:CREATE|ALTER|DROP)\s+(?:UNIQUE\s+)?(?:TABLE|INDEX|VIEW|TRIGGER)\b.*?)\1',
    re.IGNORECASE | re.DOTALL,
)
AIDL_TOKEN = re.compile(r'//[^\n]*|/\*[\s\S]*?\*/|"(?:\\.|[^"\\])*"|\w+|[^\s]')


def git(root, *args):
    return subprocess.check_output(["git", *args], cwd=root, text=True, encoding="utf-8")


def compare_version(old, new, pattern):
    def read(source):
        values = re.findall(pattern, source, re.MULTILINE)
        if len(values) != 1:
            raise ValueError(f"expected exactly one version matching {pattern!r}")
        return int(values[0])

    return read(old), read(new)


def aidl_tokens(source):
    return tuple(token for token in AIDL_TOKEN.findall(source) if not token.startswith(("//", "/*")))


def schema(source):
    # A statement whose SQL is built at run time ("DROP TABLE `$table`") is not a schema definition;
    # removing a loop that dropped tables for the current schema does not need a version bump.
    return tuple(" ".join(sql.split()) for _, sql in DDL.findall(source) if "$" not in sql)


def migration_steps(source):
    upgrade = re.search(r"^    override fun onUpgrade\(.*?^    }", source, re.MULTILINE | re.DOTALL)
    if upgrade is None:
        return set()
    return {int(step) for step in re.findall(r'\bif\s*\(\s*oldVersion\s*<\s*(\d+)\s*\)', upgrade[0])}


def version_errors(root, base):
    def before(path):
        # Git paths are POSIX even where the checkout is not; a Windows Path string is not.
        # The project was renamed from Jiumi (com.ybblab.jiumi) to Mingji: fall back to the old path
        # so the commit that moves the files is compared with the file it came from.
        candidates = [Path(path), Path(Path(path).as_posix().replace(
            "com/libai4hao/mingji", "com/ybblab/jiumi").replace("MingjiStore.kt", "JiumiStore.kt"))]
        for candidate in candidates:
            result = subprocess.run(["git", "show", f"{base}:{candidate.as_posix()}"], cwd=root,
                                    capture_output=True, text=True, encoding="utf-8")
            if result.returncode == 0:
                return result.stdout
        raise subprocess.CalledProcessError(1, ["git", "show", f"{base}:{Path(path).as_posix()}"])

    def after(path):
        return (root / path).read_text(encoding="utf-8")

    files = git(root, "diff", "--name-only", "--no-renames", "-z", base, "--", "code").split("\0")[:-1]
    if any(path.endswith(".aidl") for path in files) or PROTOCOL.as_posix() in files:
        def aidl_changed(path):
            exists_before = bool(git(root, "ls-tree", base, "--", Path(path).as_posix()))
            old = aidl_tokens(before(path)) if exists_before else None
            new = aidl_tokens(after(path)) if (root / path).exists() else None
            return old != new

        protocol_change = any(aidl_changed(p) for p in files if p.endswith(".aidl"))
        old, new = compare_version(before(PROTOCOL), after(PROTOCOL), r"^\s*const val VERSION\s*=\s*(\d+)\s*$")
        if new < old or protocol_change and new == old:
            yield f"{PROTOCOL}: increase ProbeProtocol.VERSION when an AIDL contract changes"

    if STORE.as_posix() in files:
        old_code, new_code = before(STORE), after(STORE)
        old, new = compare_version(old_code, new_code, r"^\s*const val VERSION\s*=\s*(\d+)\s*$")
        if new < old or schema(old_code) != schema(new_code) and new == old:
            yield f"{STORE}: increase the database version when SQL schema changes"
        if new > old and not set(range(old + 1, new + 1)) <= migration_steps(new_code):
            yield f"{STORE}: add an onUpgrade step for each new database version"

    if BUILD.as_posix() in files:
        old = build_identity(before(BUILD))
        new = build_identity(after(BUILD))
        old_code, new_code = old["version_code"], new["version_code"]
        old_name, new_name = old["version_name"], new["version_name"]
        if (old_code, old_name) != (new_code, new_name):
            subjects = git(root, "log", "--format=%s", f"{base}..HEAD", "--", str(BUILD)).splitlines()
            if new_code <= old_code or new_name == old_name or f"Release {new_name}" not in subjects:
                yield f"{BUILD}: only Release {new_name} may change both versionName and increasing versionCode"


def text_resources(directory):
    resources = {}
    for path in sorted(directory.glob("*.xml")):
        for element in ElementTree.parse(path).getroot():
            kind = element.tag
            if kind == "item":
                kind = element.get("type")
            if kind in {"string", "plurals", "string-array", "array"} and element.get("name"):
                resources[kind, element.get("name")] = element.get("translatable") != "false"
    return resources


def rule_text_groups(rules):
    for category in rules["categories"]:
        name = category["id"]
        yield (f"cat_{name}",)
        yield (f"catd_{name}",)
        for op in category.get("ops", ()):
            yield (f"act_{op.removeprefix('android:')}",)
        for call in category.get("calls", ()):
            if not call.startswith("ContentProvider@") and not call.endswith(".*"):
                interface, _, method = call.partition(".")
                yield (f"act_{interface.lower()}_{method.lower()}", f"act_{method.lower()}")
    for group in rules["groups"]:
        yield (f"group_{group['id']}",)


def localization_errors(root):
    rules = json.loads((root / RULES / "access_categories.json").read_text(encoding="utf-8"))
    for module in (APP, ADB):
        res = root / module / "src/main/res"
        default = text_resources(res / "values")
        chinese = text_resources(res / "values-zh")
        for kind, name in sorted(default):
            if default[kind, name] and (kind, name) not in chinese:
                yield f"{res.relative_to(root).as_posix()}/values-zh: missing {kind} {name}"
        for directory, resources in (("values", default), ("values-zh", chinese)):
            if module == APP:
                for choices in sorted(set(rule_text_groups(rules))):
                    if all(("string", name) not in resources for name in choices):
                        yield f"{res.relative_to(root).as_posix()}/{directory}: missing rule text {' or '.join(choices)}"


def rule_field_errors(root):
    """A rule file that lost a list still loads and silently stops protecting or watching."""
    manage = json.loads((root / RULES / "manage.json").read_text(encoding="utf-8"))
    for name in ("sharedUsers", "corePackages", "protectedPackages", "cautionPackages", "cautionPrefixes"):
        if not manage.get(name):
            yield f"{RULES.as_posix()}/manage.json: {name} must be a non-empty list"
    rules = json.loads((root / RULES / "access_categories.json").read_text(encoding="utf-8"))
    for category in rules["categories"]:
        # A category that only traces calls has no AppOps operation to watch; one naming neither watches nothing.
        if "ops" not in category and "calls" not in category:
            yield f"{RULES.as_posix()}/access_categories.json: category {category.get('id')} has neither ops nor calls"
        for field in ("ops", "calls"):
            if field in category and not category[field]:
                yield f"{RULES.as_posix()}/access_categories.json: category {category.get('id')} has an empty {field} list"
    attention = json.loads((root / RULES / "attention.json").read_text(encoding="utf-8"))
    category_ids = {category.get("id") for category in rules["categories"]}
    low = attention.get("lowSensitivityCategories")
    if not isinstance(low, list) or not low or any(not isinstance(category, str) for category in low):
        yield f"{RULES.as_posix()}/attention.json: lowSensitivityCategories must be a non-empty list of category ids"
    else:
        unknown = [category for category in low if category not in category_ids]
        if unknown:
            yield (f"{RULES.as_posix()}/attention.json: lowSensitivityCategories names unknown categories: "
                   + ", ".join(unknown))
    items = attention.get("items")
    if not isinstance(items, list):
        yield f"{RULES.as_posix()}/attention.json: items must be a list"
    else:
        low_item = next((item for item in items if isinstance(item, dict) and item.get("id") == "frequent_low"), None)
        if low_item is None:
            yield f"{RULES.as_posix()}/attention.json: items must include frequent_low"
        elif low_item.get("notify") is not False:
            yield f"{RULES.as_posix()}/attention.json: frequent_low must have notify false"


def matches_provenance(path, digest):
    """A file's bytes as provenance recorded them; a Windows checkout turns the text files' LF into CRLF."""
    data = path.read_bytes()
    return hashlib.sha256(data).hexdigest() == digest or \
        hashlib.sha256(data.replace(b"\r\n", b"\n")).hexdigest() == digest


def native_provenance_errors(root):
    recipe = Path("code/third_party/libadb")
    provenance = json.loads((root / recipe / "provenance.json").read_text(encoding="utf-8"))
    adb = ADB / "src/main"
    jni = adb / "jniLibs"
    licenses = adb / "assets/licenses/libadb"
    declared = {recipe / name: digest for name, digest in provenance["recipe_input_sha256"].items()}
    library_hashes = {jni / abi / "libadb.so": metadata["sha256"]
                      for abi, metadata in provenance["libraries"].items()}
    license_hashes = {licenses / name: digest for name, digest in provenance["license_output_sha256"].items()}
    packaged = {p.relative_to(root) for module in (APP, ADB, PROBE)
                for p in (root / module / "src").glob("*/jniLibs/*/libadb.so")}
    if packaged != library_hashes.keys():
        yield "The packaged libadb.so files must match the ABIs and paths in libadb provenance.json"
    on_disk = {p.relative_to(root) for p in (root / licenses).rglob("*") if p.is_file()}
    if on_disk != license_hashes.keys():
        yield "The packaged libadb license files must match provenance.json"
    for path, digest in (declared | library_hashes | license_hashes).items():
        if not (root / path).is_file() or not matches_provenance(root / path, digest):
            yield f"{path}: SHA-256 differs from libadb provenance.json"


TEST_DIRS = {"app": APP / "src/test", "core:probe": PROBE / "src/test", "core:adb": ADB / "src/test",
             "core:util": UTIL / "src/test"}
TEST_ANNOTATION = re.compile(r"^\s*@Test\b", re.MULTILINE)


def test_counts(root):
    """Number of @Test cases per module, as the docs quote them."""
    counts = {}
    for name, directory in TEST_DIRS.items():
        counts[name] = sum(len(TEST_ANNOTATION.findall(path.read_text(encoding="utf-8")))
                           for path in sorted((root / directory).rglob("*.kt")))
    return counts


def test_count_errors(root):
    """The test totals quoted in CODE_MAP and PRD have drifted before; keep them equal to the @Test count."""
    counts = test_counts(root)
    total = sum(counts.values())
    code_map = root / "docs/CODE_MAP.md"
    if code_map.exists():
        text = code_map.read_text(encoding="utf-8")
        stated_total = re.search(r"测试合计\s*(\d+)\s*例", text)
        if stated_total is None:
            yield "docs/CODE_MAP.md: state the test total as 测试合计 N 例"
        elif int(stated_total.group(1)) != total:
            yield f"docs/CODE_MAP.md: says {stated_total.group(1)} tests, the @Test count is {total}"
        for name, count in counts.items():
            stated = re.search(rf"`:?{re.escape(name)}`\s*(\d+)\s*例", text)
            if stated and int(stated.group(1)) != count:
                yield f"docs/CODE_MAP.md: `:{name}` says {stated.group(1)} tests, the @Test count is {count}"
    prd = root / "docs/PRD.md"
    if prd.exists():
        for stated in re.findall(r"当前\s*(\d+)\s*例单测", prd.read_text(encoding="utf-8")):
            if int(stated) != total:
                yield f"docs/PRD.md: says {stated} tests, the @Test count is {total}"


def readme_shape(source):
    """Heading levels and the number of data rows of each table, in document order."""
    headings, tables, rows = [], [], 0
    for line in source.splitlines():
        stripped = line.strip()
        if stripped.startswith("|"):
            rows += 1
            continue
        if rows:
            tables.append(rows - 2)  # the header and the separator carry no content
            rows = 0
        if stripped.startswith("#"):
            headings.append(len(stripped) - len(stripped.lstrip("#")))
    if rows:
        tables.append(rows - 2)
    return headings, tables


def readme_errors(root):
    reference = readme_shape((root / README).read_text(encoding="utf-8"))
    for path in sorted((root / READMES).glob("README.*.md")):
        headings, tables = readme_shape(path.read_text(encoding="utf-8"))
        if (headings, tables) != reference:
            yield (f"{path.relative_to(root).as_posix()}: keep the sections and table rows of README.md "
                   f"(headings {len(headings)} of {len(reference[0])}, table rows {tables} instead of {reference[1]})")


def page_shape(entries):
    """The parts of a download page both files have to agree on, in the order they are listed."""
    shaped = []
    for entry in entries:
        if not isinstance(entry, dict):
            raise ValueError("every download page must be an object")
        page = {key: str(entry.get(key, "")).strip() for key in ("id", "name", "url")}
        if entry.get("enabled") is False:
            page["enabled"] = False
        shaped.append(page)
    return shaped


def digest_format_errors(manifest):
    """The size and digest the updater checks have to be well-formed before anyone can trust them."""
    errors = []
    sha = str(manifest.get("sha256", ""))
    if len(sha) != 64 or any(c not in "0123456789abcdefABCDEF" for c in sha):
        errors.append(f"docs/release.json: sha256 {sha!r} is not a 64-character hex digest")
    size = manifest.get("size_bytes")
    if not isinstance(size, int) or isinstance(size, bool) or size <= 0:
        errors.append(f"docs/release.json: size_bytes {size!r} is not a positive integer")
    return errors


def published_manifest_errors(published, generated):
    """The published manifest must name the very bytes the release pipeline verified."""
    errors = []
    for key in ("sha256", "size_bytes"):
        if published.get(key) != generated.get(key):
            errors.append(f"docs/release.json: {key} {published.get(key)!r} does not match "
                          f"the generated {generated.get(key)!r}")
    return errors


def manifest_errors(root, generated=None):
    """The published manifest has to name this release and the pages the hand-edited file names.

    When [generated] is given, its digest and size must match the published one too.

    A package is uploaded before its share link exists, so the manifest published with it carries the
    pages current at build time; filling the link in later is `release.py sync-pages`, and forgetting
    that step is what this check exists for. The version here is the manifest's own, not the build's:
    the two differ between a version bump and the manifest published with it.
    """
    path = root / "docs/release.json"
    if not path.exists():
        return
    manifest = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(manifest, dict):
        yield "docs/release.json: the manifest must be an object"
        return
    yield from digest_format_errors(manifest)
    signature = root / "docs/release.json.sig"
    if not signature.exists():
        yield ("docs/release.json: missing docs/release.json.sig "
               "(sign it with python code/scripts/release.py sign-manifest)")
    else:
        try:
            verify_manifest(path, signature, root / MANIFEST_KEYS)
        except (ValueError, OSError) as exc:
            yield f"docs/release.json: {exc}"
    if generated is not None:
        yield from published_manifest_errors(manifest, generated)
    tag, version, apk = (str(manifest.get(key, "")) for key in ("tag", "version_name", "apk"))
    if not version or tag != f"v{version}":
        yield f"docs/release.json: tag {tag!r} does not name version {version!r}"
    if apk and apk != f"mingji-{version}.apk":
        yield f"docs/release.json: apk {apk!r} is not the asset of version {version!r}"
    wanted = page_shape(load_download_pages(root))
    published = manifest.get("download_pages")
    if published is None:
        if wanted:
            yield (f"docs/release.json: names no download_pages while docs/download-pages.json names "
                   f"{len(wanted)}: run python code/scripts/release.py sync-pages")
        return
    if not isinstance(published, list):
        yield "docs/release.json: download_pages must be a list"
        return
    if page_shape(published) != wanted:
        yield ("docs/release.json: download_pages differ from docs/download-pages.json: "
               "run python code/scripts/release.py sync-pages")


def readme_download_errors(root):
    """Every manual download page a person can open is also linked from both first-class READMEs.

    The README is what a reader sees before opening any JSON file; a package upload that changes
    the share link must update README.md and docs/readme/README.en.md together with
    docs/download-pages.json, so this contract fails the commit check instead of leaving a stale link.
    """
    pages = [page for page in load_download_pages(root) if page.get("enabled") is not False]
    for relative in (README, READMES / "README.en.md"):
        path = root / relative
        if not path.exists():
            continue
        text = path.read_text(encoding="utf-8")
        for page in pages:
            if page["url"] not in text:
                yield (f"{relative}: manual download link for {page['name']} differs from docs/download-pages.json: "
                       "update it after uploading a package")


def remote_default_branch(root):
    """origin's default branch as a remote-tracking ref (e.g. origin/main), for error hints."""
    ref = subprocess.run(["git", "symbolic-ref", "--quiet", "--short", "refs/remotes/origin/HEAD"],
                         cwd=root, capture_output=True, text=True).stdout.strip()
    return ref or "origin/main"


def repository_errors(root, base):
    ignored = git(root, "ls-files", "--cached", "--ignored", "--exclude-per-directory=.gitignore", "-z")
    for path in ignored.split("\0")[:-1]:
        yield f"{path}: tracked file matches the repository's ignore rules"
    if not base or re.fullmatch("0+", base):
        return
    # A force-push (amend/rebase) leaves github.event.before pointing at a commit no longer in the
    # clone; fail with an actionable message instead of git's "fatal: bad object".
    exists = subprocess.run(["git", "cat-file", "-e", f"{base}^{{commit}}"], cwd=root, capture_output=True)
    if exists.returncode != 0:
        raise ValueError(
            f"--base {base} is no longer in this clone (force-pushed or stale revision); "
            f"pass a reachable base such as $(git merge-base {remote_default_branch(root)} HEAD)")
    yield from version_errors(root, base)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", help="Git revision to compare for protocol, schema and release checks")
    parser.add_argument("--generated", type=Path,
                        help="Release identity JSON whose size and digest the published manifest must match")
    args = parser.parse_args()
    try:
        errors = list(localization_errors(ROOT))
        errors.extend(rule_field_errors(ROOT))
        errors.extend(native_provenance_errors(ROOT))
        errors.extend(test_count_errors(ROOT))
        errors.extend(readme_errors(ROOT))
        errors.extend(readme_download_errors(ROOT))
        generated = json.loads(args.generated.read_text(encoding="utf-8")) if args.generated else None
        errors.extend(manifest_errors(ROOT, generated))
        errors.extend(repository_errors(ROOT, args.base))
    except (ValueError, OSError, ElementTree.ParseError, subprocess.CalledProcessError) as exc:
        sys.exit(str(exc))
    if errors:
        sys.exit("\n".join(errors))


if __name__ == "__main__":
    main()
