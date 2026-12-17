#!/usr/bin/env python3
"""Create an encrypted, versioned migration bundle; verify before restoring on a clean host."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import tarfile
import tempfile

FILES = ("index/catalog.db", "config/storage.env", "config/wrap.key",
         "release/twogether-storage", "release/twogether-storage.service")

def digest(p):
    with p.open('rb') as src:
        return hashlib.file_digest(src, 'sha256').hexdigest()

def inspect(root):
    root = root.resolve()
    m = json.loads((root/'manifest.json').read_text())
    version = m.get('format')
    names = FILES + (('auth/drive.json',) if version == 1 else ())
    if version not in (1, 2) or set(m.get('sha256', {})) != set(names):
        raise ValueError('Unsupported bundle')
    for name in names:
        p = root/name
        if p.resolve() != p or digest(p) != m['sha256'][name]:
            raise ValueError('Checksum mismatch: ' + name)
    settings = dict(line.split('=', 1) for line in (root/'config/storage.env').read_text().splitlines()
                    if line.strip() and not line.startswith('#') and '=' in line)
    if version == 1 and not json.loads((root/'auth/drive.json').read_text()).get('access_token'):
        raise ValueError('No drive access')
    db = sqlite3.connect((root/'index/catalog.db').as_uri()+'?mode=ro&immutable=1', uri=True)
    try:
        if db.execute('pragma integrity_check').fetchall() != [('ok',)]:
            raise ValueError('Invalid SQLite snapshot')
        binding = dict(db.execute('select k,v from settings'))
        if binding['key'] != m['sha256']['config/wrap.key'] or binding['provider'] != 'tianyi-personal:'+settings['MEDIA_FOLDER']:
            raise ValueError('Catalog key or destination mismatch')
        if version == 2:
            if db.execute('PRAGMA user_version').fetchone() not in ((2,), (3,)) or db.execute('PRAGMA foreign_key_check').fetchone():
                raise ValueError('Invalid replica schema')
            if not db.execute('select 1 from accounts where namespace=?', (binding['active'],)).fetchone():
                raise ValueError('Missing active account')
            if db.execute('select 1 from accounts where generation<1 or sealed is null or length(sealed)<=28').fetchone():
                raise ValueError('Missing encrypted grant')
        print('Verified snapshot, objects:', db.execute('select count(*) from objects').fetchone()[0])
    finally:
        db.close()

def backup(out, recipient):
    out = out.resolve()
    if out.exists():
        raise FileExistsError('Choose a new destination')
    state = Path('/var/lib/twogether-storage')
    config = Path('/etc/twogether-storage')
    binary = Path('/srv/twogether-storage/current/twogether-storage').resolve(strict=True)
    sources = [state/'index/catalog.db', config/'storage.env',
               config/'wrap.key', binary, Path('/etc/systemd/system/twogether-storage.service')]
    with tempfile.TemporaryDirectory(dir='/run') as scratch:
        root = Path(scratch)
        for i,(name, src) in enumerate(zip(FILES,sources)):
            target = root/name
            target.parent.mkdir(exist_ok=True)
            if i == 0:
                a = sqlite3.connect(src.as_uri()+'?mode=ro',uri=True)
                b = sqlite3.connect(target)
                try:
                    a.backup(b,pages=128)
                    b.execute('PRAGMA journal_mode=DELETE')
                finally:
                    a.close()
                    b.close()
            else:
                target.write_bytes(src.read_bytes())
        hashes = {name:digest(root/name) for name in FILES}
        (root/'manifest.json').write_text(json.dumps({'format':2,'sha256':hashes},sort_keys=True))
        inspect(root)
        with tempfile.NamedTemporaryFile(dir=out.parent) as enc:
            with subprocess.Popen(['age','-R',str(recipient)],stdin=subprocess.PIPE,stdout=enc) as proc:
                with proc.stdin, tarfile.open(fileobj=proc.stdin,mode='w|') as tar:
                    for name in FILES+('manifest.json',):
                        tar.add(root/name,arcname=name,recursive=False)
                if proc.wait():
                    raise RuntimeError('Encryption failed')
            enc.flush()
            os.fsync(enc.fileno())
            os.link(enc.name,out)
    print('Encrypted SHA-256',digest(out))

if __name__ == '__main__':
    os.umask(0o077)
    parser=argparse.ArgumentParser()
    sub=parser.add_subparsers(dest='action',required=True)
    b=sub.add_parser('backup')
    b.add_argument('recipient_file',type=Path)
    b.add_argument('output',type=Path)
    sub.add_parser('verify').add_argument('directory',type=Path)
    args=parser.parse_args()
    if args.action=='backup':
        backup(args.output,args.recipient_file)
    else:
        inspect(args.directory)
