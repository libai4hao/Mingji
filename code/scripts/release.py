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
`sign-manifest` writes the detached ECDSA P-256 signature of release.json with the offline key, and
`verify-manifest` checks such a signature against the public keys built into the app; the signature is
what lets a mirror carry the manifest safely, because the app trusts a manifest only with one.
"""
from pathlib import Path
import argparse
import base64
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
GRADLE = "code/app/build.gradle.kts"
DOWNLOAD_PAGES = "docs/download-pages.json"
DOCS_MANIFEST = "docs/release.json"
MANIFEST_KEYS = "code/app/src/main/assets/update/manifest_keys.json"
MANIFEST_HEADER = "mingji-manifest-v1"
MANIFEST_KEY_ID = "mingji-2026-12"
KEY_ID = re.compile(r"[A-Za-z0-9._-]+")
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


def manifest_bytes(manifest):
    """The bytes a manifest signature covers: [manifest] with CRLF normalized to LF.

    The published manifest and its git blob use LF, but a Windows checkout with autocrlf writes
    CRLF into the working tree. Normalizing here keeps a signature made or checked on either
    platform tied to the published bytes instead of the local line endings.
    """
    return Path(manifest).read_bytes().replace(b"\r\n", b"\n")


def sign_manifest(manifest, signature=None, key=None, key_id=None):
    """Signs the LF-normalized bytes of [manifest] with the offline ECDSA P-256 key and writes the signature file.

    The key is a PKCS#8 PEM file (never committed); the signature is text so it can sit next to the
    manifest in a release asset or a mirror branch: header, key id, Base64 of the DER signature.
    """
    manifest = Path(manifest)
    signature = Path(signature) if signature else manifest.with_name(manifest.name + ".sig")
    key_id = (key_id or os.environ.get("MANIFEST_SIGNING_KEY_ID", "").strip() or MANIFEST_KEY_ID)
    if not KEY_ID.fullmatch(key_id):
        raise ValueError(f"manifest key id {key_id!r} must use letters, digits, dots, dashes or underscores")
    if key is None or not Path(key).is_file():
        raise ValueError("a manifest signing key PEM is required")
    with tempfile.TemporaryDirectory() as tmp:
        raw = Path(tmp) / "signature.der"
        normalized = Path(tmp) / "manifest.json"
        normalized.write_bytes(manifest_bytes(manifest))
        subprocess.run(["openssl", "dgst", "-sha256", "-sign", str(key), "-out", str(raw), str(normalized)],
                       check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
        encoded = base64.b64encode(raw.read_bytes()).decode("ascii")
    signature.write_text(f"{MANIFEST_HEADER}\n{key_id}\n{encoded}\n", encoding="utf-8")
    return key_id


def parse_manifest_signature(text):
    """The key id and raw signature of a signature file; anything malformed is refused."""
    lines = [line.strip() for line in text.splitlines() if line.strip()]
    if len(lines) != 3 or lines[0] != MANIFEST_HEADER:
        raise ValueError("signature is not a mingji manifest signature")
    key_id = lines[1]
    if not KEY_ID.fullmatch(key_id):
        raise ValueError(f"signature names an invalid key id {key_id!r}")
    try:
        raw = base64.b64decode(lines[2], validate=True)
    except ValueError as exc:
        raise ValueError("signature payload is not Base64") from exc
    if not raw:
        raise ValueError("signature payload is empty")
    return key_id, raw


def load_manifest_keys(path):
    """The public keys built into the app, as key id -> Base64 X.509 SubjectPublicKeyInfo."""
    path = Path(path)
    data = json.loads(path.read_text(encoding="utf-8"))
    entries = data.get("keys") if isinstance(data, dict) else None
    if not isinstance(entries, list):
        raise ValueError(f"{path.name} needs a keys list")
    keys = {}
    for entry in entries:
        if not isinstance(entry, dict):
            raise ValueError(f"{path.name}: every key must be an object")
        key_id = str(entry.get("id", "")).strip()
        public_key = str(entry.get("public_key", "")).strip()
        if not KEY_ID.fullmatch(key_id) or not public_key:
            raise ValueError(f"{path.name}: a key needs an id and a public_key")
        if key_id in keys:
            raise ValueError(f"{path.name}: duplicate key id {key_id}")
        keys[key_id] = public_key
    if not keys:
        raise ValueError(f"{path.name}: no trusted manifest key")
    return keys


def verify_manifest(manifest, signature, keys_path):
    """Verifies a manifest's detached signature against the public keys built into the app."""
    key_id, raw = parse_manifest_signature(Path(signature).read_text(encoding="utf-8"))
    keys = load_manifest_keys(keys_path)
    if key_id not in keys:
        raise ValueError(f"manifest is signed with unknown key id {key_id!r}")
    try:
        der = base64.b64decode(keys[key_id], validate=True)
    except ValueError as exc:
        raise ValueError(f"public key {key_id!r} is not Base64") from exc
    body = base64.b64encode(der).decode("ascii")
    pem = "-----BEGIN PUBLIC KEY-----\n" + "\n".join(body[i:i + 64] for i in range(0, len(body), 64)) + \
          "\n-----END PUBLIC KEY-----\n"
    with tempfile.TemporaryDirectory() as tmp:
        public = Path(tmp) / "public.pem"
        signed = Path(tmp) / "signature.der"
        public.write_text(pem, encoding="ascii")
        signed.write_bytes(raw)
        normalized = Path(tmp) / "manifest.json"
        normalized.write_bytes(manifest_bytes(manifest))
        result = subprocess.run(
            ["openssl", "dgst", "-sha256", "-verify", str(public), "-signature", str(signed), str(normalized)],
            capture_output=True, text=True)
        if result.returncode != 0:
            raise ValueError(f"manifest signature does not verify with key {key_id!r}")
    return key_id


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
    sync.add_argument('--key', type=Path, help='offline signing key; required to re-sign when a signature file exists')
    sync.add_argument('--key-id', help=f'signature key id (default: MANIFEST_SIGNING_KEY_ID or {MANIFEST_KEY_ID})')
    sign = sub.add_parser('sign-manifest')
    sign.add_argument('--manifest', type=Path, required=True)
    sign.add_argument('--signature', type=Path, help='signature file to write (default: manifest path + .sig)')
    sign.add_argument('--key', type=Path, required=True, help='offline PKCS#8 PEM signing key')
    sign.add_argument('--key-id', help=f'signature key id (default: MANIFEST_SIGNING_KEY_ID or {MANIFEST_KEY_ID})')
    verify_manifest_parser = sub.add_parser('verify-manifest')
    verify_manifest_parser.add_argument('--manifest', type=Path, required=True)
    verify_manifest_parser.add_argument('--signature', type=Path, required=True)
    verify_manifest_parser.add_argument('--keys', type=Path, default=ROOT / MANIFEST_KEYS)
    args = parser.parse_args()
    if args.command == 'sign-manifest':
        key_id = sign_manifest(args.manifest, args.signature, args.key, args.key_id)
        print(f'Signed manifest with key {key_id}')
    elif args.command == 'verify-manifest':
        key_id = verify_manifest(args.manifest, args.signature, args.keys)
        print(f'Manifest signature verified with key {key_id}')
    elif args.command == 'check-body':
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
        signature_path = manifest_path.with_name(manifest_path.name + '.sig')
        if args.key is not None:
            sign_manifest(manifest_path, signature_path, args.key, args.key_id)
        elif signature_path.exists():
            raise SystemExit(f'{signature_path.name} exists and the manifest changed: pass --key to re-sign it')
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
