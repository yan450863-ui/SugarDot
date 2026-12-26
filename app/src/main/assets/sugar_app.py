"""Small, explicit project operations for the authorized Linux workspace."""
import hashlib
from html.parser import HTMLParser
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from urllib.parse import unquote, urlsplit
import zipfile


MANIFEST = 'sugarapp.json'
LIMIT = 16 * 1024 * 1024
HELP = ('sugarapp doctor | inspect <folder> | git <folder> status|diff|log|branches|init | init <id> [blank|ledger|web|python|node] [--git] | '
        'check <folder> | venv <folder> | snapshot <id> <message> | pack <id> <x.y.z>')


def require(condition, msg):
    if not condition:
        sys.exit(msg)


def report(**values):
    print(json.dumps(values, ensure_ascii=False))


def doctor():
    commands = ('bash', 'git', 'python3', 'pip3', 'node', 'npm', 'pnpm', 'corepack', 'gcc', 'g++',
                'make', 'go', 'java', 'javac', 'gradle', 'aapt2', 'd8', 'zipalign', 'apksigner')
    tools = {name: bool(shutil.which(name)) for name in commands}
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    platforms = bool(sdk and any(f.is_file() for f in Path(sdk).glob('platforms/*/android.jar')))
    report(tools=tools, androidPlatformJar=platforms, python=sys.version.split()[0],
           templates=['web', 'node', 'python', 'blank', 'ledger'],
           builtInPackage=['offline-html-zip', 'static-web-zip', 'source-zip'], apkBuild='not verified',
           scope='Linux environment only. Tool presence does not prove a working build.')


def inspect(folder):
    markers = {'android': ('AndroidManifest.xml', 'app/src/main/AndroidManifest.xml'),
               'gradle': ('gradlew', 'build.gradle', 'build.gradle.kts', 'settings.gradle.kts'),
               'node': ('package.json',), 'python': ('pyproject.toml', 'requirements.txt', 'main.py', 'setup.py'),
               'web': ('index.html',), 'go': ('go.mod',), 'rust': ('Cargo.toml',),
               'cmake': ('CMakeLists.txt',), 'flutter': ('pubspec.yaml',)}
    types = [kind for kind, files in markers.items() if any((folder / f).is_file() for f in files)]
    managers = [m for lock, m in [('pnpm-lock.yaml', 'pnpm'), ('package-lock.json', 'npm'),
                                  ('yarn.lock', 'yarn')] if (folder / lock).is_file()]
    scripts = []
    package = folder / 'package.json'
    if 'node' in types and not package.is_symlink():
        require(package.stat().st_size <= 1024 * 1024, 'package.json too large')
        meta = json.loads(package.read_text(encoding='utf-8-sig'))
        require(isinstance(meta, dict) and isinstance(meta.get('scripts', {}), dict), 'Invalid package.json')
        scripts = sorted(set(meta.get('scripts', {})) & {'start', 'dev', 'test', 'check', 'build', 'lint'})
    report(types=types, lockManagers=managers, scripts=scripts, git=(folder / '.git').exists(),
           manifest=(folder / MANIFEST).is_file(), venv=(folder / '.venv/pyvenv.cfg').is_file())


def init(folder, mode, git):
    require(mode in ('web', 'node', 'python', 'blank', 'ledger'), HELP)
    require(not folder.exists(), 'Project exists. Edit existing files or choose another ID.')
    if git:
        require(shutil.which('git'), 'Git unavailable')
        require(not any((parent / '.git').exists() for parent in folder.resolve().parents), 'Already inside another repository')
    name = folder.name
    if mode in ('blank', 'ledger'):
        files = {'index.html': LEDGER if mode == 'ledger' else '<!doctype html><html lang="zh"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>我的应用</title><main>开始制作</main></html>'}
    elif mode == 'web':
        files = {'index.html': '<!doctype html><html lang="zh"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>我的应用</title><link rel="stylesheet" href="style.css"></head><body><main><button id="counter">点击计数 · 0</button></main><script src="app.js"></script></body></html>',
                 'style.css': 'body{margin:0;font:16px system-ui}main{display:grid;min-height:100vh;place-items:center}button{padding:1em 2em;border:none;border-radius:2em;background:#265ec1;color:white;font:inherit}',
                 'app.js': "const button = document.querySelector('#counter');\nlet count = 0;\nbutton.onclick = () => { button.textContent = '点击计数 · ' + (++count); };\n"}
    elif mode == 'python':
        files = {'main.py': 'def main():\n    print("Hello, SugarDot!")\n\n\nif __name__ == "__main__":\n    main()\n', 'requirements.txt': ''}
    else:
        files = {'package.json': json.dumps({'name': name, 'private': True, 'version': '0.1.0',
                 'scripts': {'start': 'node index.js', 'test': 'node --test'}}, indent=2),
                 'index.js': "console.log('Hello, SugarDot!');\n"}
    folder.mkdir()
    for path, text in files.items():
        (folder / path).write_text(text.replace('__APP_ID__', name), encoding='utf8')
    kind = 'inline' if mode in ('blank', 'ledger') else mode
    (folder / MANIFEST).write_text(json.dumps({'kind': kind, 'files': list(files)}, indent=2), encoding='utf8')
    (folder / '.gitignore').write_text('node_modules/\n.venv/\n__pycache__/\n.env*\n*.zip\n*.pem\n*.jks\n', encoding='utf8')
    (folder / 'README.md').write_text(f'# {name}\n在 {MANIFEST} 的 files 中列出要交付的文件。保留存储键，升级前备份。\n'
        f'在上级目录执行 sugarapp check {name}，测试通过后执行 sugarapp pack {name} 1.0.0。\n', encoding='utf8')
    if git:
        git_operation(folder, 'init', quiet=True)
    report(created=name, kind=kind, files=list(files), git=git)


def read_files(folder):
    manifest = folder / MANIFEST
    require(not manifest.is_symlink(), 'Invalid manifest')
    spec = {'kind': 'inline', 'files': ['index.html']}
    if manifest.exists():
        require(manifest.is_file() and manifest.stat().st_size <= 65536, 'Invalid manifest')
        spec = json.loads(manifest.read_text(encoding='utf-8-sig'))
    require(isinstance(spec, dict), 'Invalid manifest')
    kind, paths = spec.get('kind'), spec.get('files')
    require(kind in ('inline', 'web', 'python', 'node') and isinstance(paths, list) and 0 < len(paths) <= 512, 'Invalid project kind or file count')
    data, seen, total = {}, set(), 0
    for name in paths:
        require(isinstance(name, str) and re.fullmatch(r'[\w -][\w ./+-]{0,239}', name), 'Invalid file name')
        path = folder
        for part in name.split('/'):
            require(part and not part.startswith('.') and part == part.strip(' .') and part.lower() not in ('node_modules', '__pycache__'), 'Unsafe file name: ' + name)
            path /= part
            require(not path.is_symlink(), 'Symlink excluded: ' + name)
        require(name.casefold() not in seen and not name.lower().endswith(('.zip','.jks','.keystore','.pem','.key','.p12','.env')), 'Duplicate or private file: ' + name)
        seen.add(name.casefold())
        require(path.is_file(), 'Missing file: ' + name)
        total += path.stat().st_size
        require(total <= LIMIT, 'Project exceeds 16 MiB')
        data[name] = path.read_bytes()
    require(kind != 'inline' or list(data) == ['index.html'], 'Use web kind for multiple files')
    return kind, data


class References(HTMLParser):
    def __init__(self, data):
        super().__init__()
        self.data = data

    def handle_starttag(self, tag, attrs):
        for key, value in attrs:
            if key not in ('src', 'poster') and not (tag == 'link' and key == 'href'):
                continue
            value = (value or '').strip()
            if value.lower().startswith('data:'):
                continue
            url = urlsplit(value)
            path = unquote(url.path).removeprefix('./')
            require(not url.scheme and not url.netloc and path in self.data, 'Missing or external resource: ' + path[:160])


def check(kind, data):
    require({'inline': 'index.html', 'web': 'index.html', 'node': 'package.json', 'python': 'main.py'}[kind] in data, 'Missing project entry')
    if 'index.html' in data:
        require(len(data['index.html']) <= 4 * 1024 * 1024, 'Page exceeds 4 MiB')
        text = data['index.html'].decode('utf8')
        require(re.search(r'<title>[^<]+</title>', text, re.I) and '</html>' in text.lower(), 'Missing title or closing html tag')
        parser = References(data)
        parser.feed(text)
        parser.close()
    module = False
    if kind == 'node':
        meta = json.loads(data['package.json'])
        require(isinstance(meta, dict), 'Invalid package.json')
        module = meta.get('type') == 'module'
    for name, raw in data.items():
        if name.endswith('.py'):
            compile(raw, name, 'exec')
        elif name.endswith('.json'):
            json.loads(raw)
        elif name.endswith(('.js', '.mjs', '.cjs')):
            require(shutil.which('node'), 'Node.js required for syntax check')
            args = ['node', '--check']
            if name.endswith('.mjs') or (module and name.endswith('.js')):
                args.append('--input-type=module')
            result = subprocess.run(args, input=raw, timeout=20)
            require(result.returncode == 0, 'JavaScript syntax check failed: ' + name)


def git_root(folder):
    require(not {'GIT_DIR', 'GIT_WORK_TREE', 'GIT_INDEX_FILE', 'GIT_COMMON_DIR'}.intersection(os.environ), 'Use the local Git repository')
    gitdir = folder / '.git'
    require(gitdir.is_dir() and not gitdir.is_symlink(), 'No local repository here. Select the project root.')
    top = subprocess.check_output(['git', 'rev-parse', '--show-toplevel'], cwd=folder).strip()
    require(Path(os.fsdecode(top)).resolve() == folder.resolve(), 'Unexpected Git root')


def git_operation(folder, operation, quiet=False):
    if operation == 'init':
        require(not (folder / '.git').is_symlink() and not (folder / '.git').exists(), 'Repository already exists')
        require(not any((parent / '.git').exists() for parent in folder.resolve().parents), 'Already inside another repository')
        subprocess.run(['git', 'init', '-q', '--initial-branch=main'], cwd=folder, check=True)
        if not quiet:
            report(repository=str(folder), initialized=True)
        return
    git_root(folder)
    commands = {
        'status': [['status', '--short', '--branch', '--untracked-files=normal']],
        'branches': [['branch', '--list', '--no-color']],
        'log': [['log', '-12', '--oneline', '--decorate', '--no-color']],
        'diff': [['diff', '--no-ext-diff', '--no-textconv', '--stat'],
                 ['diff', '--cached', '--no-ext-diff', '--no-textconv', '--stat']],
    }
    require(operation in commands, HELP)
    for cmd in commands[operation]:
        if operation == 'diff':
            print('Staged:' if '--cached' in cmd else 'Unstaged:', flush=True)
        subprocess.run(['git', '--no-pager', '--no-optional-locks', '-c', 'core.quotePath=false', *cmd],
                       cwd=folder, check=True)


def snapshot(folder, data, message):
    require(message.strip() and len(message) <= 160, 'Provide a short snapshot message')
    git_root(folder)
    require((folder / MANIFEST).is_file(), 'A sugarapp.json manifest is required for a managed snapshot')
    paths = [MANIFEST, *data]
    for extra in ('README.md', '.gitignore'):
        if (folder / extra).is_file() and not (folder / extra).is_symlink():
            paths.append(extra)
    def git(*args):
        return subprocess.check_output(['git', '--literal-pathspecs', '-c', 'user.name=SugarDot',
            '-c', 'user.email=sugardot@localhost', '-c', 'commit.gpgsign=false', *args], cwd=folder).strip()
    require(not git('diff', '--cached', '--name-only'), 'Commit or unstage existing staged changes first')
    git('add', '--', *paths)
    if git('diff', '--cached', '--name-only'):
        git('commit', '-q', '-m', message, '--', *paths)
        report(commit=git('rev-parse', 'HEAD').decode(), scope='listed files only')
    else:
        report(changed=False)


def pack(folder, version, kind, data):
    require(re.fullmatch(r'\d{1,5}\.\d{1,5}\.\d{1,5}', version), 'Expected x.y.z')
    archive = folder / f'{folder.name}-{version}.zip'
    fmt = {'inline': 'offline-html-zip', 'web': 'static-web-zip'}.get(kind, 'source-zip')
    if fmt == 'source-zip':
        data[MANIFEST] = (folder / MANIFEST).read_bytes()
    with zipfile.ZipFile(archive, 'x', zipfile.ZIP_DEFLATED) as z:
        for name, raw in data.items():
            z.writestr(name, raw)
    with zipfile.ZipFile(archive) as z:
        require(z.namelist() == list(data) and all(z.read(k) == v for k, v in data.items()), 'Archive verification failed')
    report(file=str(archive), version=version, sha256=hashlib.sha256(archive.read_bytes()).hexdigest(),
           format=fmt, androidApk=False, files=len(data), verified='archive bytes only')


def build():
    args = sys.argv[1:]
    if args == ['doctor']:
        return doctor()
    require(len(args) >= 2, HELP)
    action, name, *rest = args
    folder = Path(name)
    require(re.fullmatch('[a-z][a-z0-9-]{1,39}', name) or
            (action in ('inspect', 'git') and (name == '.' or re.fullmatch(r'[\w -][\w .-]{0,127}', name))), 'Invalid project ID')
    require(not folder.is_symlink(), 'Choose a regular project directory')
    if action == 'init':
        git = rest[-1:] == ['--git']
        if git:
            rest.pop()
        require(len(rest) <= 1, HELP)
        return init(folder, rest[0] if rest else 'blank', git)
    require(folder.is_dir(), 'Missing project folder')
    if action == 'git' and len(rest) == 1:
        return git_operation(folder, rest[0])
    if action == 'inspect' and not rest:
        return inspect(folder)
    if action == 'venv' and not rest:
        target = folder / '.venv'
        require(not target.exists() and not target.is_symlink(), 'Environment already exists')
        subprocess.run([sys.executable, '-I', '-m', 'venv', '--copies', str(target)], check=True)
        return report(environment=str(target), python=str(target / 'bin/python'))
    require((action == 'check' and not rest) or (action in ('pack', 'snapshot') and len(rest) == 1), HELP)
    kind, data = read_files(folder)
    check(kind, data)
    if action == 'check':
        return report(kind=kind, files=len(data), verified='structure and standalone source syntax only')
    if action == 'snapshot':
        return snapshot(folder, data, rest[0])
    return pack(folder, rest[0], kind, data)


LEDGER='<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>青禾记账</title><style>\n*{box-sizing:border-box}body{margin:auto;max-width:540px;background:#f5f5ed;color:#163f35;font:16px system-ui;padding:22px 18px}header,section,li{display:flex;align-items:center;justify-content:space-between;gap:8px}h1{font-size:23px}h2{font-size:17px;margin-top:26px}section{background:#124e44;color:white;padding:22px;border-radius:24px;margin:12px 0 22px}strong{display:block;font-size:30px;margin:5px 0 16px;overflow-wrap:anywhere}small{opacity:.85}#pie{flex:none;width:88px;height:88px;border-radius:50%;border:8px solid #ffffff21}form{display:grid;grid-template-columns:1fr 1fr;gap:10px}input,button,select{font:inherit;padding:12px;border-radius:13px;border:1px solid #d7e1d7;background:white;min-width:0;color:inherit}button{cursor:pointer}form button{background:#d0ec80;border:none;font-weight:bold}ul{padding:0}li{background:white;padding:14px;border-radius:14px;margin-bottom:7px}li span{flex:1;overflow-wrap:anywhere}li button{border:none;padding:5px;color:#8d493a}#msg{color:#914126}#month{width:158px}</style></head><body>\n<header><h1>青禾记账</h1><input aria-label="统计月份" id="month" type="month"></header><section><div>本月结余<strong id="balance"></strong><small id="totals"></small></div><div id="pie" role="img" aria-label="浅绿代表收入，橙色代表支出"></div></section>\n<form id="entry"><select id="kind" aria-label="收支"><option value="-1">支出</option><option value="1">收入</option></select><input id="date" aria-label="日期" required type="date"><input id="amount" aria-label="金额" placeholder="金额 ¥" inputmode="decimal" required><input id="memo" placeholder="备注" maxlength="40" aria-label="备注"><button type="submit" style="grid-column:1/-1">记一笔</button></form><p role="status" id="msg"></p><h2>当月明细</h2><ul id="rows"></ul><small>账单仅保存在当前浏览器或应用的本地存储中。</small>\n<script>\nconst by=id=>document.getElementById(id),key=\'sugar.__APP_ID__.ledger.1\',today=new Date(Date.now()-new Date().getTimezoneOffset()*60000).toISOString().slice(0,10);\nby(\'month\').value=today.slice(0,7);by(\'date\').value=today;\nlet data=[],last=null;\nfunction read(){last=localStorage.getItem(key);const v=JSON.parse(last??\'[]\');if(!Array.isArray(v)||v.some(x=>!Number.isSafeInteger(x.c)||typeof x.d!==\'string\'||typeof x.m!==\'string\'))throw Error();data=v}\nfunction save(next){try{if(localStorage.getItem(key)!==last)throw Error();const raw=JSON.stringify(next);localStorage.setItem(key,raw);last=raw;data=next;by(\'msg\').textContent=\'\';return true}catch{by(\'msg\').textContent=\'未保存，请检查存储空间或刷新后重试。\';return false}}\nfunction draw(){let inc=0,out=0;const list=by(\'rows\');list.replaceChildren();for(const x of data.filter(x=>x.d.startsWith(by(\'month\').value)).sort((a,b)=>b.d.localeCompare(a.d))){if(x.c>0)inc+=x.c;else out-=x.c;const li=document.createElement(\'li\'),label=document.createElement(\'span\'),del=document.createElement(\'button\');label.textContent=x.d.slice(5)+\'  \'+x.m;del.textContent=\'删除\';del.onclick=()=>{if(confirm(\'删除这笔账单？\')&&save(data.filter(y=>y!==x)))draw()};li.append(label,(x.c>0?\'+\':\'\')+(x.c/100).toFixed(2),del);list.append(li)}if(!list.children.length)list.textContent=\'这个月还没有账单\';by(\'balance\').textContent=\'¥\'+((inc-out)/100).toFixed(2);by(\'totals\').textContent=\'收入 \'+(inc/100).toFixed(2)+\' · 支出 \'+(out/100).toFixed(2);by(\'pie\').style.background=inc+out?\'conic-gradient(#d0ec80 \'+100*inc/(inc+out)+\'%,#f5a976 0)\':\'#ffffff22\'}\nby(\'entry\').onsubmit=e=>{e.preventDefault();const a=by(\'amount\').value.trim(),d=by(\'date\').value;if(!/^\\d{1,9}(\\.\\d{1,2})?$/.test(a)||Number(a)<=0||!d){by(\'msg\').textContent=\'请填写日期和有效金额，最多两位小数。\';return}if(save([{c:Math.round(Number(a)*100)*Number(by(\'kind\').value),d,m:by(\'memo\').value},...data])){by(\'month\').value=d.slice(0,7);by(\'amount\').value=\'\';by(\'memo\').value=\'\';draw()}};\nby(\'month\').onchange=draw;try{read();draw()}catch{by(\'entry\').hidden=true;by(\'entry\').onsubmit=e=>e.preventDefault();by(\'msg\').textContent=\'无法读取账单，已暂停写入以保护原数据。\'}\n</script></body></html>'
if __name__ == '__main__':
    try:
        build()
    except (OSError, ValueError, SyntaxError, subprocess.SubprocessError, zipfile.BadZipFile) as error:
        sys.exit(str(error))
