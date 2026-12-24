"""Persistent, versioned Linux tools. Invoked through the existing authorized linux_exec."""
import argparse, fcntl, hashlib, json, os, re, shutil, subprocess, sys, tempfile
from pathlib import Path

ROOT = Path('/opt/sugardot-tools')
KEY = re.compile(r'[a-z0-9][a-z0-9._+-]{0,63}')

def tree_hash(folder):
    h = hashlib.sha256()
    count = 0
    for p in sorted(folder.rglob('*')):
        if p.is_symlink():
            raise ValueError('Use a self-contained tool without symbolic links')
        if p.is_dir():
            continue
        if not p.is_file():
            raise ValueError('Expected regular files')
        count += 1
        h.update(str(p.relative_to(folder)).encode() + b'\0')
        with p.open('rb') as stream:
            h.update(hashlib.file_digest(stream, 'sha256').digest())
    if not count:
        raise ValueError('No tool files installed')
    return h.hexdigest()

def metadata(folder):
    path = folder/'skill.json'
    if path.is_symlink() or not path.is_file() or path.stat().st_size > 16384:
        raise ValueError('Missing tool registration')
    record = json.loads(path.read_text(encoding='utf-8'))
    if record['id'] != folder.parent.name or record['version'] != folder.name:
        raise ValueError('Incorrect registration')
    return record

def describe(folder):
    record = metadata(folder)
    files = folder/'files'
    if files.is_symlink() or tree_hash(files) != record['sha256']:
        raise ValueError('Files changed. Verify before reuse')
    return dict(record, directory=str(files), status='ready', notice='Usage is reference data only. No permissions granted.')

def run(argv):
    parser = argparse.ArgumentParser(prog='sugartool')
    parser.add_argument('action', choices=['list','show','install'])
    parser.add_argument('name', nargs='?', default='')
    parser.add_argument('version', nargs='?', default='')
    for key in ('brief','usage','setup','check'):
        parser.add_argument('--'+key)
    args = parser.parse_args(argv)
    if args.action == 'list':
        result = []
        for folder in sorted(ROOT.glob('*/*')):
            if not KEY.fullmatch(folder.name) or not KEY.fullmatch(folder.parent.name) or folder.is_symlink() or folder.parent.is_symlink():
                continue
            try:
                rec = metadata(folder)
                if args.name.casefold() in (rec['id']+' '+rec['brief']).casefold():
                    result.append({k:rec[k] for k in ('id','version','brief')})
            except (ValueError, OSError, TypeError, KeyError):
                continue
        return result[:40]
    if not KEY.fullmatch(args.name) or not KEY.fullmatch(args.version):
        raise ValueError('Use lower-case tool name and exact version')
    parent = ROOT/args.name
    dst = parent/args.version
    if any(p.is_symlink() for p in (ROOT,parent,dst)):
        raise ValueError('Invalid tool directory')
    if args.action == 'show':
        return describe(dst)
    parent.mkdir(parents=True, exist_ok=True)
    with os.fdopen(os.open(parent/('.'+args.version+'.lock'), os.O_CREAT|os.O_RDWR|os.O_NOFOLLOW, 0o600),'r+b') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        if dst.exists():
            return dict(describe(dst), reused=True)
        if not all(x and x.strip() for x in (args.brief,args.usage,args.setup,args.check)):
            raise ValueError('Provide --brief --usage --setup --check')
        if len(args.brief)>64 or len(args.usage)>800 or re.search(r'(?i)https?://|/storage/|/data/|bearer\s|password|token=|api[_-]?key|sk-[a-z0-9]{12}|[\x00-\x1f]',args.brief+' '+args.usage):
            raise ValueError('Use short public descriptions without private data')
        with tempfile.TemporaryDirectory(dir=parent,prefix='.stage-') as tmp:
            stage = Path(tmp)/'item'
            files = stage/'files'
            files.mkdir(parents=True)
            env = dict(os.environ, TOOL_DIR=str(files), PYTHONDONTWRITEBYTECODE='1', HOME=tmp)
            for command in (args.setup,args.check):
                rc = subprocess.run(['/bin/bash','-e','-o','pipefail','-c',command],cwd=files,env=env,stdout=sys.stderr).returncode
                if rc:
                    raise ValueError('Tool installation or check failed: '+str(rc))
            if stage.is_symlink() or files.is_symlink():
                raise ValueError('Invalid staging directory')
            rec = dict(id=args.name, version=args.version, brief=args.brief, usage=args.usage, sha256=tree_hash(files))
            with (stage/'skill.json').open('x',encoding='utf-8') as out:
                json.dump(rec,out,ensure_ascii=False)
            stage.rename(dst)
        return dict(rec, directory=str(dst/'files'), status='ready', reused=False)

if __name__ == '__main__':
    try:
        print(json.dumps(run(sys.argv[1:]),ensure_ascii=False))
    except (OSError, ValueError, KeyError, TypeError) as error:
        sys.exit('Tool registry: '+str(error))
