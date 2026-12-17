import argparse
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shlex
import shutil
import subprocess
import sys
import tempfile


APP_ID = 'app.couplespace.twogether'
OTA_ROOT = '/srv/twogether-alpha/ota'
REMOTE_SCRIPT = '/srv/twogether-alpha/ota_release.py'
MAX_VERSION = 2_100_000_000
CHUNK = 1024 * 1024


def digest(value):
    return isinstance(value, str) and re.fullmatch(r'[0-9a-f]{64}', value)


def version(value):
    return type(value) is int and 0 < value <= MAX_VERSION


def inspect_apk(apk, android_sdk):
    tools = Path(android_sdk) / 'build-tools'
    build_tools = max((path for path in tools.iterdir() if path.is_dir() and re.fullmatch(r'\d+\.\d+\.\d+', path.name)),
                      key=lambda path: tuple(map(int, path.name.split('.'))), default=None)
    if build_tools is None:
        raise ValueError('Android SDK 缺少 Build Tools')
    aapt = build_tools / ('aapt.exe' if os.name == 'nt' else 'aapt')
    java = Path(os.environ['JAVA_HOME']) / 'bin' / ('java.exe' if os.name == 'nt' else 'java') if 'JAVA_HOME' in os.environ else 'java'
    metadata = subprocess.check_output([aapt, 'dump', 'badging', apk], encoding='utf-8')
    details = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", metadata, re.MULTILINE)
    if not details or details.group(1) != APP_ID or not version(int(details.group(2))):
        raise ValueError('APK 包名或版本号不匹配')
    certificate = subprocess.check_output(
        [java, '-jar', build_tools / 'lib/apksigner.jar', 'verify', '--print-certs', apk], encoding='utf-8'
    )
    signers = re.findall(r'^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$', certificate, re.MULTILINE)
    if len(signers) != 1:
        raise ValueError('APK 必须使用单一 Alpha 签名证书')
    with apk.open('rb') as stream:
        sha256 = hashlib.file_digest(stream, 'sha256').hexdigest()
    return dict(packageName=APP_ID, versionCode=int(details.group(2)), versionName=details.group(3),
                signerSha256=signers[0], sizeBytes=apk.stat().st_size, sha256=sha256)


def sync_directory(path):
    fd = os.open(path, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


@contextmanager
def locked(root):
    import fcntl
    with (root / 'publish.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        yield root / 'state' / 'current.json'


def write_manifest(manifest, value):
    fd, name = tempfile.mkstemp(dir=manifest.parent)
    temporary = Path(name)
    try:
        with os.fdopen(fd, 'w', encoding='utf-8') as stream:
            json.dump(value, stream)
            stream.flush()
            os.fchmod(stream.fileno(), 0o644)
            os.fsync(stream.fileno())
        temporary.replace(manifest)
        sync_directory(manifest.parent)
    finally:
        temporary.unlink(missing_ok=True)


def init(root, floor, signer):
    if not version(floor) or not digest(signer):
        raise ValueError('请填写已分发的最高版本号和原 Alpha 签名证书 SHA-256')
    root.mkdir(mode=0o755, parents=True, exist_ok=True)
    with locked(root) as manifest:
        if manifest.exists():
            raise ValueError('发布目录已初始化')
        for directory in (manifest.parent, root / 'apk'):
            directory.mkdir(exist_ok=True)
            directory.chmod(0o755)
        write_manifest(manifest, dict(highestVersionCode=floor, signerSha256=signer, release=None))


def read_manifest(path):
    value = json.loads(path.read_text(encoding='utf-8'))
    if not isinstance(value, dict) or not version(value.get('highestVersionCode')) or not digest(value.get('signerSha256')):
        raise ValueError('发布清单无效')
    return value


def publishable_state(manifest, code, signer):
    state = read_manifest(manifest)
    if code <= state['highestVersionCode'] or signer != state['signerSha256']:
        raise ValueError('版本号必须递增，且 APK 签名必须匹配原 Alpha 证书')
    return state


def receive(root, upload):
    header = json.loads(upload.readline(16384))
    if not isinstance(header, dict):
        raise ValueError('上传清单无效')
    code, name, size, sha256, notes = (header.get(key) for key in
                                       ('versionCode', 'versionName', 'sizeBytes', 'sha256', 'notes'))
    if (header.get('packageName') != APP_ID or not version(code) or type(size) is not int or
            not 0 < size <= 2**53 - 1 or not digest(sha256) or
            not isinstance(name, str) or not 1 <= len(name.strip()) <= 100 or
            not isinstance(notes, str) or not 1 <= len(notes.strip()) <= 1000):
        raise ValueError('上传清单无效')
    signer = header.get('signerSha256')
    publishable_state(root / 'state' / 'current.json', code, signer)
    apks = root / 'apk'
    expected = apks / str(code) / f'{sha256}.apk'
    fd, name_on_disk = tempfile.mkstemp(prefix='.upload-', dir=apks)
    temporary = Path(name_on_disk)
    try:
        actual = hashlib.sha256()
        remaining = size
        with os.fdopen(fd, 'wb') as stream:
            while remaining:
                chunk = upload.read(min(CHUNK, remaining))
                if not chunk:
                    raise ValueError('APK 上传未完成')
                remaining -= len(chunk)
                actual.update(chunk)
                stream.write(chunk)
            if upload.read(1) or actual.hexdigest() != sha256:
                raise ValueError('APK 字节数或 SHA-256 不匹配')
            stream.flush()
            os.fchmod(stream.fileno(), 0o644)
            os.fsync(stream.fileno())
        with locked(root) as manifest:
            state = publishable_state(manifest, code, signer)
            expected.parent.mkdir(exist_ok=True)
            expected.parent.chmod(0o755)
            if any(path != expected for path in expected.parent.iterdir()):
                raise ValueError('该版本号已保留给另一份 APK')
            if expected.exists():
                with expected.open('rb') as stream:
                    if expected.stat().st_size != size or hashlib.file_digest(stream, 'sha256').hexdigest() != sha256:
                        raise ValueError('已保留的 APK 校验失败')
            else:
                os.link(temporary, expected)
            sync_directory(expected.parent)
            sync_directory(apks)
            release = dict(versionCode=code, versionName=name, sizeBytes=size, sha256=sha256, notes=notes)
            write_manifest(manifest, state | dict(highestVersionCode=code, release=release))
    finally:
        temporary.unlink(missing_ok=True)
    print(f'已发布 {name}（{code}）')


def withdraw(root, code):
    with locked(root) as manifest:
        state = read_manifest(manifest)
        if not state.get('release') or state['release']['versionCode'] != code:
            raise ValueError('当前发布版本与指定版本号不匹配')
        write_manifest(manifest, state | dict(release=None))
    print(f'已撤回 {code}')


def publish(args):
    notes = args.notes_file.read_text(encoding='utf-8-sig').strip()
    if not 1 <= len(notes) <= 1000:
        raise ValueError('更新内容须为 1 至 1000 字符')
    with tempfile.TemporaryDirectory(prefix='twogether-ota-') as directory:
        apk = Path(directory) / 'update.apk'
        shutil.copyfile(args.apk, apk)
        header = inspect_apk(apk, args.sdk) | {'notes': notes}
        command = shlex.join(('python3', str(args.remote_script), 'receive', str(args.root)))
        ssh = ['ssh', '-o', 'BatchMode=yes', '-o', 'ConnectTimeout=10', '-o', 'ServerAliveInterval=15']
        with subprocess.Popen([*ssh, '--', args.host, command], stdin=subprocess.PIPE) as process:
            try:
                with process.stdin as stream, apk.open('rb') as package:
                    stream.write(json.dumps(header).encode() + b'\n')
                    shutil.copyfileobj(package, stream, CHUNK)
            except BrokenPipeError:
                if process.wait() == 0:
                    raise
            if process.wait() != 0:
                raise ValueError('远端未完成发布')


def main():
    parser = argparse.ArgumentParser(description='维护「靠近点」Alpha OTA 版本')
    commands = parser.add_subparsers(dest='action', required=True)
    for name in ('inspect', 'publish'):
        command = commands.add_parser(name)
        command.add_argument('apk', type=Path)
        command.add_argument('--sdk', default=os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT'),
                             required=not (os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')))
    command = commands.choices['publish']
    command.add_argument('--notes-file', type=Path, required=True)
    command.add_argument('--host', required=True)
    command.add_argument('--remote-script', type=PurePosixPath, default=REMOTE_SCRIPT)
    command.add_argument('--root', type=PurePosixPath, default=OTA_ROOT)
    for name in ('init', 'receive', 'withdraw'):
        command = commands.add_parser(name)
        command.add_argument('root', type=Path)
    commands.choices['init'].add_argument('version_code', type=int)
    commands.choices['init'].add_argument('signer_sha256')
    commands.choices['withdraw'].add_argument('version_code', type=int)
    args = parser.parse_args()
    try:
        if args.action == 'inspect':
            print(json.dumps(inspect_apk(args.apk, args.sdk), ensure_ascii=False))
        elif args.action == 'publish':
            publish(args)
        elif args.action == 'init':
            init(args.root, args.version_code, args.signer_sha256.lower())
        elif args.action == 'receive':
            receive(args.root, sys.stdin.buffer)
        else:
            withdraw(args.root, args.version_code)
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        parser.exit(1, f'{error}\n')


if __name__ == '__main__':
    main()
