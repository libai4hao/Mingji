#!/usr/bin/env python3
"""Validate a tagged release and verify the final signed APK before creating a draft.

Reused from Droidance. `identity --tag vX.Y.Z --output DIR` checks that the tag is v + the Gradle
versionName on a clean checkout with a higher versionCode than every earlier release, and writes the
English notes from the changelog and Chinese notes from RELEASE_NOTES_ZH. `verify-apk` then checks the signed APK's package,
version, alignment and signing certificate, and writes release.json, the manifest the app reads to
offer the update (size, SHA-256 and both languages' notes), next to the APK. It also copies the pages
a person uses for a hand download from docs/download-pages.json, so the manifest carries the address
of the package actually uploaded rather than one frozen into the build; `sync-pages` writes the same
pages into the manifest already committed to docs/ after a package is uploaded. `verify-published`
re-checks the APK and manifest assets of a published release before they are copied to the mirror branch.
"""
from pathlib import Path
import argparse
import hashlib
import json
import os
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
GRADLE = "code/app/build.gradle.kts"
DOWNLOAD_PAGES = "docs/download-pages.json"
DOCS_MANIFEST = "docs/release.json"
SEMVER = re.compile(r'(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?')


def valid_version(value):
    match = SEMVER.fullmatch(value)
    return bool(match) and not any(part.isdigit() and len(part) > 1 and part.startswith('0')
                                   for part in (match[4] or '').split('.'))


def run(*args, cwd=ROOT):
    return subprocess.check_output(args, cwd=cwd, text=True, encoding='utf-8').strip()


def build_identity(source):
    def field(pattern):
        matches = re.findall(pattern, source, re.MULTILINE)
        if len(matches) != 1:
            raise ValueError('Release identity must have one authoritative Gradle value')
        return matches[0]
    version = field(r'^\s*versionName = "([^"]+)"')
    if not valid_version(version):
        raise ValueError('versionName must use SemVer without build metadata')
    code = int(field(r'^\s*versionCode = ([0-9]+)\s*$'))
    if not 0 < code <= 2100000000:
        raise ValueError('versionCode is outside the Android release range')
    return dict(version_name=version, version_code=code,
                package=field(r'^\s*applicationId = "([^"]+)"'),
                min_sdk=int(field(r'^\s*minSdk = ([0-9]+)\s*$')))


def tagged_identity(tag, root=ROOT):
    expected = build_identity((root / GRADLE).read_text(encoding='utf-8'))
    if tag != 'v' + expected['version_name']:
        raise ValueError('Tag must be v followed by the exact Gradle versionName')
    commit = run('git', 'rev-parse', 'HEAD', cwd=root)
    if run('git', 'rev-parse', f'refs/tags/{tag}^{{commit}}', cwd=root) != commit:
        raise ValueError('Checked-out commit does not match the existing release tag')
    if run('git', 'status', '--porcelain', '--untracked-files=normal', cwd=root):
        raise ValueError('Release source must be clean')
    for other in run('git', 'tag', '--list', 'v*', cwd=root).splitlines():
        if other == tag or not valid_version(other[1:]):
            continue
        previous = build_identity(run('git', 'show', f'{other}:{GRADLE}', cwd=root))
        if expected['version_code'] <= previous['version_code']:
            raise ValueError(f'versionCode must exceed reserved release {other}')
    notes = changelog_entry(root / 'CHANGELOG.md', expected['version_name'])
    return dict(expected, tag=tag, commit=commit, prerelease='-' in expected['version_name']), notes


def changelog_entry(path, version):
    entry = re.search(r'^## \[' + re.escape(version) + r'\][^\n]*\n(.*?)(?=^## |\Z)',
                      path.read_text(encoding='utf-8'), re.MULTILINE | re.DOTALL)
    if not entry or not entry[1].strip():
        raise ValueError(f'{path.name} needs a nonempty entry for this public version')
    return entry[1].strip()


def check_release_body(body):
    """The release page carries a Chinese list first and an English one second, each three to five bullets."""
    blocks = re.split(r"\n\s*\n", body.strip())
    if len(blocks) != 2:
        raise ValueError("Release body needs Chinese and English bullet lists separated by a blank line")
    for block, language in zip(blocks, ("Chinese", "English")):
        lines = block.splitlines()
        if not 3 <= len(lines) <= 5 or any(not re.fullmatch(r"[-*+]\s+\S.*", line) for line in lines):
            raise ValueError(f"{language} release notes need three to five bullets without a heading")
        if bool(re.search(r"[\u3400-\u9fff]", block)) != (language == "Chinese"):
            raise ValueError("Release body needs Chinese first and English second")


def load_download_pages(root=ROOT):
    """The hand-download pages, from the one file a person edits after uploading a package.

    A share link belongs to the file it was uploaded with, so this list cannot live in the APK: it is
    read here and carried in the manifest, which is republished whenever a new package goes up.
    """
    path = root / DOWNLOAD_PAGES
    if not path.exists():
        return []
    data = json.loads(path.read_text(encoding='utf-8'))
    pages = data.get('pages') if isinstance(data, dict) else None
    if not isinstance(pages, list):
        raise ValueError(f'{DOWNLOAD_PAGES} needs a "pages" list')
    seen, clean = set(), []
    for entry in pages:
        if not isinstance(entry, dict):
            raise ValueError(f'{DOWNLOAD_PAGES}: every page must be an object')
        page_id = str(entry.get('id', '')).strip()
        name = str(entry.get('name', '')).strip()
        url = str(entry.get('url', '')).strip()
        if not page_id or not name or not url.startswith('https://'):
            raise ValueError(f'{DOWNLOAD_PAGES}: a page needs id, name and an https url: {entry!r}')
        if page_id in seen:
            raise ValueError(f'{DOWNLOAD_PAGES}: duplicate page id {page_id}')
        seen.add(page_id)
        page = dict(id=page_id, name=name, url=url)
        if entry.get('enabled') is False:
            page['enabled'] = False
        clean.append(page)
    return clean


def download_notice(root=ROOT):
    """A fixed footer for every release page: where to fetch by hand, and what switching signs costs.

    Releases are written from the tagged tree, so the pages in docs/download-pages.json at that tag
    are the ones for the package just uploaded. README and the release page therefore point at the
    same place, and a reader never has to open a JSON file to find a domestic download link.
    """
    pages = load_download_pages(root)
    zh = ["", "---", "", "**手动下载与升级提示**", ""]
    en = ["", "**Manual download and signing note**", ""]
    if pages:
        zh.append("- 国内网络下载慢时，可在手动下载页获取当前安装包：" +
                  " · ".join(f"[{page['name']}]({page['url']})" for page in pages))
        en.append("- If GitHub is slow or unreachable, fetch the current package from the manual download page: " +
                  " · ".join(f"[{page['name']}]({page['url']})" for page in pages))
    zh.append("- 本包是明迹（Mingji）的个人构建，使用独立包名与独立自签证书，与上游官方包及旧版包名不同、签名不同，均不能互相覆盖安装或升级；切换前请先在应用内导出记录，卸载重装会丢失本机监测数据和已卸载应用的安装包备份（想保留的请先在「应用 › 已卸载」恢复），导出文件请自行保管。")
    en.append("- This is a personal build of Mingji, signed with an independent certificate under its own package name. It shares neither package name nor signing key with the upstream official build or earlier builds, so none can install over or upgrade to another. Before switching, export your records from the app: uninstalling loses the local monitoring data and the install-file backups of apps deleted from Mingji (restore any you still want under Apps › Uninstalled first), while exported files stay where you saved them.")
    return "\n".join(zh + en) + "\n"


def verify_published(tag, manifest, apk, trusted=None):
    """The APK and manifest published with a release must still be the pair verify-apk wrote.

    The publish workflow copies these very bytes to the mirror branch and docs/; a hand-replaced
    asset or a manifest naming another tag, APK or size has to stop here, before anything is mirrored.
    With [trusted] (the manifest already on main) the app identity in it -- package name and signing
    certificate -- also has to match, so replacing both release assets together cannot change who
    signs the update the mirror serves.
    """
    data = json.loads(manifest.read_text(encoding='utf-8'))
    if trusted is not None:
        anchor = json.loads(trusted.read_text(encoding='utf-8'))
        for key in ('package', 'signing_certificate_sha256'):
            expected = anchor.get(key)
            if not expected or data.get(key) != expected:
                raise ValueError(f'Manifest {key} {data.get(key)!r} does not match the published identity {expected!r}')
    version = tag[1:] if tag.startswith('v') else ''
    if not version or data.get('tag') != tag or data.get('version_name') != version:
        raise ValueError(f'Manifest is for {data.get("tag")!r}, not {tag!r}')
    if data.get('apk') != apk.name:
        raise ValueError(f'Manifest names APK {data.get("apk")!r}, not {apk.name!r}')
    size = apk.stat().st_size
    if data.get('size_bytes') != size:
        raise ValueError(f'APK size {size} does not match the manifest size_bytes {data.get("size_bytes")!r}')
    digest = file_digest(apk)
    if data.get('sha256') != digest:
        raise ValueError(f'APK SHA-256 {digest} does not match the manifest sha256 {data.get("sha256")!r}')
    return data


def file_digest(path):
    hasher = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            hasher.update(chunk)
    return hasher.hexdigest()


def signer_digests(report):
    """Every signer certificate SHA-256 printed by apksigner, old or scheme-qualified form."""
    pattern = re.compile(
        r'^(?:Signer #[0-9]+ |V[0-9]+(?:\.[0-9]+)? Signer: )certificate SHA-256 digest: ([0-9a-fA-F]+)$',
        re.MULTILINE)
    return {digest.lower() for digest in pattern.findall(report)}


def verify_apk(apk, expected, sdk, certificate):
    analyzer = sdk / 'cmdline-tools/latest/bin/apkanalyzer'
    tools = sorted((sdk / 'build-tools').iterdir())[-1]
    actual = {key: run(str(analyzer), 'manifest', command, str(apk)) for key, command in (
        ('package', 'application-id'), ('version_name', 'version-name'),
        ('version_code', 'version-code'), ('min_sdk', 'min-sdk'))}
    for key in actual:
        if actual[key] != str(expected[key]):
            raise ValueError(f'Final APK {key} does not match the tagged release')
    run(str(tools / 'zipalign'), '-c', '-P', '16', '4', str(apk))
    report = run(str(tools / 'apksigner'), 'verify', '--verbose', '--print-certs', str(apk))
    signers = signer_digests(report)
    fingerprint = certificate.replace(':', '').lower()
    if not re.fullmatch('[a-f0-9]{64}', fingerprint) or signers != {fingerprint}:
        raise ValueError('Final APK signing certificate does not match the distribution identity')
    digest = file_digest(apk)
    return dict(expected, apk=apk.name, size_bytes=apk.stat().st_size, sha256=digest,
                signing_certificate_sha256=fingerprint)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    identity = sub.add_parser('identity')
    identity.add_argument('--tag', required=True)
    identity.add_argument('--output', type=Path, required=True)
    verify = sub.add_parser('verify-apk')
    verify.add_argument('--identity', type=Path, required=True)
    verify.add_argument('--apk', type=Path, required=True)
    verify.add_argument('--sdk', type=Path, required=True)
    verify.add_argument('--certificate', required=True)
    sub.add_parser('check-body')
    sub.add_parser('notice')
    published = sub.add_parser('verify-published')
    published.add_argument('--tag', required=True)
    published.add_argument('--manifest', type=Path, required=True)
    published.add_argument('--apk', type=Path, required=True)
    published.add_argument('--trusted', type=Path, help='published manifest whose package and signing identity must not change')
    sync = sub.add_parser('sync-pages')
    sync.add_argument('--manifest', type=Path, default=ROOT / DOCS_MANIFEST)
    args = parser.parse_args()
    if args.command == 'check-body':
        check_release_body(sys.stdin.read())
        print('Release body has Chinese then English bullets')
    elif args.command == 'notice':
        sys.stdout.write(download_notice())
    elif args.command == 'verify-published':
        verify_published(args.tag, args.manifest, args.apk, args.trusted)
        print('Published APK and manifest describe the same release')
    elif args.command == 'sync-pages':
        manifest_path = args.manifest.resolve()
        manifest = json.loads(manifest_path.read_text(encoding='utf-8'))
        pages = load_download_pages()
        if pages:
            manifest['download_pages'] = pages
        else:
            manifest.pop('download_pages', None)
        manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + '\n', encoding='utf-8')
        print(f'Wrote {len(pages)} download page(s) into {manifest_path.name} for {manifest.get("version_name")}')
    elif args.command == 'identity':
        data, notes = tagged_identity(args.tag)
        notes_zh = os.environ.get('RELEASE_NOTES_ZH', '').strip()
        if not notes_zh:
            parser.error('RELEASE_NOTES_ZH must contain Chinese update notes')
        args.output.mkdir(parents=True, exist_ok=True)
        (args.output / 'identity.json').write_text(json.dumps(data, indent=2) + '\n')
        (args.output / 'notes.md').write_text(notes + '\n', encoding='utf-8')
        (args.output / 'notes.zh.md').write_text(notes_zh + '\n', encoding='utf-8')
        print('Tagged source identity and increasing versionCode verified')
    else:
        expected = json.loads(args.identity.read_text(encoding='utf-8'))
        tagged, notes = tagged_identity(expected['tag'])
        if expected != tagged:
            raise ValueError('Prepared identity no longer matches the tagged source')
        notes_zh = args.identity.with_name('notes.zh.md').read_text(encoding='utf-8').strip()
        if not notes_zh:
            parser.error('Prepared Chinese update notes are empty')
        metadata = verify_apk(args.apk, expected, args.sdk, args.certificate)
        metadata['release_notes'] = {'en': notes, 'zh': notes_zh}
        pages = load_download_pages()
        if pages:
            metadata['download_pages'] = pages
        args.apk.with_suffix('.apk.sha256').write_text(f"{metadata['sha256']}  {args.apk.name}\n")
        (args.apk.parent / 'release.json').write_text(json.dumps(metadata, indent=2, ensure_ascii=False) + '\n')
        print('Final APK identity, alignment, signing certificate and SHA-256 verified')


if __name__ == '__main__':
    main()
