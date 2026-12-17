"""Test on the Linux build machine. On the deployment host only verify inputs and headroom."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time

BACKEND = Path(__file__).resolve().parents[1]
LIVE = Path('/srv/twogether-alpha')
MIB = 1024 * 1024
# 144 MiB maximum migration container plus 176 MiB for Docker, the proxy and other services.
MIN_AVAILABLE = 320 * MIB
MAX_FULL_PSI = 2.0


def require_test_host():
    if LIVE.is_dir() or Path('/srv/couple/pb_data').is_dir():
        raise SystemExit('生产主机禁止运行回归测试。请在构建机使用相同的 PocketBase 二进制。')


def fingerprint(backend, binary):
    def digest(path):
        with path.open('rb') as stream:
            return hashlib.file_digest(stream, 'sha256').hexdigest()

    files = {}
    for folder in ('pb_hooks', 'pb_migrations'):
        paths = sorted((backend / folder).glob('*.js'))
        if not paths:
            raise ValueError(f'缺少 {folder}')
        for path in paths:
            files[path.relative_to(backend).as_posix()] = digest(path)
    for name in ('deploy/couple.example.com.conf', 'deploy/ota_release.py', 'deploy/compose.alpha.yml'):
        files[name] = digest(backend / name)
    return {'pocketbase': digest(binary), 'files': files}


def certify(binary, nginx, receipt):
    require_test_host()
    if not sys.platform.startswith('linux'):
        raise SystemExit('请在 Linux 或 WSL 运行。')
    if receipt.exists() and set(json.loads(receipt.read_text(encoding="utf-8"))) != {"pocketbase", "files"}:
        raise ValueError('请指定单独的验证清单文件')
    receipt.unlink(missing_ok=True)
    inputs = fingerprint(BACKEND, binary)
    env = dict(os.environ, COUPLE_TEST_NGINX=str(nginx.resolve(strict=True)))
    tests = BACKEND / 'tests'
    subprocess.run([sys.executable, str(tests / 'run.py'), str(binary)], env=env, check=True)
    subprocess.run([sys.executable, '-m', 'unittest', 'ota_release_test', 'release_guard_test'],
                   cwd=tests, check=True)
    if inputs != fingerprint(BACKEND, binary):
        raise ValueError('测试期间发布文件发生变化')
    receipt.write_text(json.dumps(inputs, sort_keys=True) + '\n', encoding='utf-8')
    print('构建机验证通过。')


def verify(backend, binary, receipt):
    if json.loads(receipt.read_text(encoding='utf-8')) != fingerprint(backend, binary):
        raise ValueError('部署文件或 PocketBase 与测试版本不一致')


def read_memory(proc=Path('/proc')):
    line = next(s for s in (proc / 'meminfo').read_text().splitlines() if s.startswith('MemAvailable:'))
    full = next(s for s in (proc / 'pressure/memory').read_text().splitlines() if s.startswith('full '))
    return int(line.split()[1]) * 1024, float(dict(x.split('=') for x in full.split()[1:])['avg10'])


def check_memory(available, pressure):
    print(f'MemAvailable={available // MIB} MiB, memory.full.avg10={pressure:.2f}%', flush=True)
    if available < MIN_AVAILABLE or not 0 <= pressure < MAX_FULL_PSI:
        raise ValueError('可用内存低于 320 MiB 或内存完全停顿占比达到 2%')


def check_space(free, data_bytes):
    if free < 2 * data_bytes + 512 * MIB:
        raise ValueError('磁盘空间不足以保留两份数据副本和 512 MiB 余量')


def resources(data):
    size = int(subprocess.check_output(['du', '-sb', '--', str(data)], text=True).split()[0])
    check_space(shutil.disk_usage(data).free, size)
    for i in range(3):
        if i:
            time.sleep(1)
        check_memory(*read_memory())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['certify', 'check', 'resources'])
    parser.add_argument('--backend', type=Path, default=BACKEND)
    parser.add_argument('--binary', type=Path)
    parser.add_argument('--nginx', type=Path)
    parser.add_argument('--receipt', type=Path, default=Path('tested-inputs.json'))
    parser.add_argument('--data', type=Path, default=LIVE / 'pb_data')
    args = parser.parse_args()
    binary = (args.binary or args.backend / 'pocketbase').resolve()
    if args.action == 'certify':
        if not args.nginx or args.backend != BACKEND:
            parser.error('certify 需要 --nginx 并使用当前源码目录')
        certify(binary, args.nginx, args.receipt)
    else:
        if args.action == 'check':
            verify(args.backend, binary, args.receipt)
        resources(args.data)


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, StopIteration, subprocess.CalledProcessError) as exc:
        sys.exit(f'发布检查未通过：{exc}')
