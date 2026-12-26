# Build an offline i386 Debian initramfs from SHA-256 pinned Debian binary packages.
# Python 3.10+, stdlib only. Never runs package maintainer scripts or extracts symlinks onto host.
from pathlib import Path
import gzip, hashlib, io, json, tarfile, sys, urllib.request
ROOT=Path(__file__).resolve().parent
CACHE=Path(sys.argv[1]) if len(sys.argv)>1 else ROOT/'cache'
CACHE.mkdir(exist_ok=True,parents=True)
def read(name,url,digest):
    target=CACHE/name
    if not target.exists():
        print('Downloading',name,flush=True)
        with urllib.request.urlopen(url,timeout=180) as r: data=r.read()
    else: data=target.read_bytes()
    if hashlib.sha256(data).hexdigest()!=digest: raise ValueError('Hash mismatch: '+name)
    if not target.exists():target.write_bytes(data)
    return data

def payload(archive):
    assert archive[:8]==b'!<arch>\n'; i=8
    while i+60<=len(archive):
        size=int(archive[i+48:i+58]);name=archive[i:i+16].strip();i+=60
        if name.startswith(b'data.tar.'):return tarfile.open(fileobj=io.BytesIO(archive[i:i+size]),mode='r:*')
        i+=size+(size&1)
    raise ValueError('Debian data archive missing')

entries={}
def put(name,data=b'',mode=0o40755,dev=(0,0)):
    if not name or name=='.':return
    if '/' in name:
        parent=name.rsplit('/',1)[0]
        if parent not in entries:put(parent)
    entries[name]=(data,mode,dev)

def link(name,to):put(name,to.encode(),0o120777)

def image():
    buf=bytearray()
    def padded(b):buf.extend(b);buf.extend(b'\0'*(-len(buf)%4))
    put('TRAILER!!!',mode=0)
    for i,(name,(data,mode,dev)) in enumerate(entries.items(),1):
        raw=name.encode()+b'\0';h=(i,mode,0,0,1,0,len(data),0,0,*dev,len(raw),0)
        padded(b'070701'+b''.join(b'%08x'%v for v in h)+raw);padded(data)
    return bytes(buf)

for pkg,meta in json.loads((ROOT/'debs.json').read_text()).items():
    with payload(read(pkg+'.deb','https://deb.debian.org/debian/'+meta['file'],meta['sha256'])) as t:
        for m in t:
            n=m.name.removeprefix('./')
            if n.startswith('boot/vmlinuz-'):kernel=t.extractfile(m).read();continue
            if pkg.startswith(('linux-image-', 'base-files')) and not n.startswith(('usr/share/doc/','usr/share/common-licenses/')):continue
            if not (n.startswith(('lib/','usr/lib/','etc/','usr/share/common-licenses/','usr/share/doc/','usr/share/zoneinfo/')) or n in ('bin/dash','bin/busybox','bin/bash','usr/bin/python3.11')):continue
            if n.startswith('usr/share/doc/') and not n.endswith('/copyright'):continue
            if m.issym():link(n,m.linkname)
            elif m.isfile():put(n,t.extractfile(m).read(),0o100000|m.mode&0o777)
for d in 'proc sys dev tmp root work run usr/bin usr/sbin sbin'.split():put(d)
put('dev/console',mode=0o20600,dev=(5,1));put('dev/null',mode=0o20666,dev=(1,3));put('dev/ttyS0',mode=0o20600,dev=(4,64))
link('bin/sh','dash');link('usr/bin/python3','python3.11');link('usr/bin/python','python3.11')
put('etc/os-release',b'PRETTY_NAME="Debian GNU/Linux 12 (bookworm) - SugarDot minimal"\nID=debian\nVERSION_ID="12"\n',0o100644)
put('etc/passwd',b'root:x:0:0:root:/root:/bin/sh\n',0o100644);put('etc/group',b'root:x:0:\n',0o100644)
put('init',(ROOT/'init.sh').read_bytes().replace(b'\r\n',b'\n'),0o100755)
raw=image();print(len(kernel),len(raw),flush=True)

rawdir=ROOT.parent/'entry/src/main/resources/rawfile/guest'
rawdir.mkdir(parents=True,exist_ok=True)
assets=json.loads((ROOT/'assets.json').read_text())
for fname,origin in [('bios.bin','seabios.bin'),('vga.bin','vgabios.bin')]:
    (rawdir/fname).write_bytes(read(fname,'https://raw.githubusercontent.com/copy/v86/b8a39b11dd2076870699e6cac053556271b9bfab/bios/'+origin,assets[fname]))
with tarfile.open(fileobj=io.BytesIO(read('v86.tgz','https://registry.npmjs.org/v86/-/v86-0.5.494.tgz',assets['v86.tgz'])),mode='r:gz') as archive:
    (ROOT/'libv86.js').write_bytes(archive.extractfile('package/build/libv86.js').read())
    (rawdir/'cpu.wasm').write_bytes(archive.extractfile('package/build/v86.wasm').read())
(rawdir/'kernel.bin').write_bytes(kernel)
# Match the original Windows gzip header on other build hosts as well.
compressed = bytearray(gzip.compress(raw, compresslevel=2, mtime=0))
compressed[9] = 10
(rawdir/'initrd.gz').write_bytes(compressed)
print('Debian guest written to',rawdir)

outputs=['bios.bin','vga.bin','kernel.bin','initrd.gz','cpu.wasm']
expected = json.loads((ROOT/'guest-sha256.json').read_text())
for name in outputs:
    if hashlib.sha256((rawdir/name).read_bytes()).hexdigest() != expected[name]:
        raise ValueError('Unexpected guest output: ' + name)
