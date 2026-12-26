"""Explicit local version actions. Read raw blobs, never run checkout filters."""
from pathlib import Path
import os
import re
import shutil
import subprocess
import sys
import tempfile


def git(*args):
    return subprocess.check_output(['git', '--no-pager', '--git-dir=.git', '-c', 'core.hooksPath=/dev/null',
                                    '-c', 'core.fsmonitor=false', *args], stderr=subprocess.DEVNULL)


def main(oid, action, name, location):
    if not re.fullmatch(r'[0-9a-f]{40}([0-9a-f]{24})?', oid) or not re.fullmatch('[a-zA-Z0-9][a-zA-Z0-9_-]{0,47}', name):
        sys.exit('名称或版本号无效')
    if git('cat-file', '-t', oid).strip() != b'commit':
        sys.exit('该版本不存在')
    if action == 'branch':
        ref = 'refs/heads/' + name
        if Path('.git/HEAD').read_bytes().strip() == b'ref: ' + ref.encode():
            sys.exit('分支名已被使用')
        try:
            git('update-ref', '--no-deref', ref, oid, '0' * len(oid))
        except subprocess.CalledProcessError:
            sys.exit('无法创建分支，请检查名称是否重复或仓库是否可写')
        if git('rev-parse', '--verify', ref).strip() != oid.encode():
            sys.exit('分支回读失败，请刷新确认')
        print('已创建分支 ' + name)
        return
    if action != 'restore' or location not in ('inside', 'sibling'):
        sys.exit('无效操作')
    parent = Path('..' if location == 'sibling' else '.')
    target = parent / name
    if os.path.lexists(target):
        sys.exit('目录已存在，请更换名称')
    entries = git('ls-tree', '-rlz', oid).split(bytes([0]))
    files = []
    total = 0
    for row in filter(None, entries):
        meta, raw = row.split(b'\t', 1)
        mode, kind, blob, size = meta.split()
        path = raw.decode('utf8')
        if mode not in (b'100644', b'100755') or any(p.lower() in ('', '.', '..', '.git') for p in path.split('/')):
            sys.exit('该版本包含链接、子模块或特殊路径，未恢复')
        total += int(size)
        if total > 64 * 1024 * 1024 or len(files) >= 4096:
            sys.exit('副本超过 64 MiB 或 4096 个文件')
        files.append((path, blob, int(size), mode))
    if shutil.disk_usage(parent).free < total + 8388608:
        sys.exit('可用空间不足')
    with tempfile.TemporaryDirectory(dir=parent, prefix='.sugar-copy-') as tmp:
        stage = Path(tmp) / 'files'
        stage.mkdir()
        with subprocess.Popen(['git', '--git-dir=.git', 'cat-file', '--batch'], stdin=subprocess.PIPE,
                              stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as proc:
            for path, blob, size, mode in files:
                proc.stdin.write(blob + b'\n')
                proc.stdin.flush()
                if proc.stdout.readline().split() != [blob, b'blob', str(size).encode()]:
                    sys.exit('版本对象读取失败')
                dest = stage / path
                dest.parent.mkdir(parents=True, exist_ok=True)
                with dest.open('xb') as out:
                    remaining = size
                    while remaining:
                        block = proc.stdout.read(min(remaining, 65536))
                        if not block:
                            sys.exit('文件不完整，已停止')
                        out.write(block)
                        remaining -= len(block)
                if proc.stdout.read(1) != b'\n':
                    sys.exit('文件校验失败')
                if mode == b'100755':
                    dest.chmod(0o755)
            proc.stdin.close()
        if proc.returncode or os.path.lexists(target):
            sys.exit('读取失败或目录已存在，未恢复')
        stage.rename(target)
    print('已恢复 ' + str(len(files)) + ' 个文件到 ' + name)


if __name__ == '__main__':
    try:
        main(*sys.argv[1:])
    except (OSError, ValueError, subprocess.CalledProcessError):
        sys.exit('无法完成操作，请确认仓库可读写并刷新')
