import sys,json,zipfile,hashlib,re,html
from pathlib import Path

def require(condition,msg):
    if not condition: sys.exit(msg)

def doctor():
    # Discover executables without launching project scripts or installing packages.
    import os, shutil
    commands = ('bash', 'git', 'python3', 'node', 'npm', 'gcc', 'g++', 'make', 'go',
                'java', 'javac', 'gradle', 'aapt2', 'd8', 'zipalign', 'apksigner')
    tools = {name: bool(shutil.which(name)) for name in commands}
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    platforms = bool(sdk and any(f.is_file() for f in Path(sdk).glob('platforms/*/android.jar')))
    print(json.dumps(dict(tools=tools, androidPlatformJar=platforms,
        builtInPackage='single HTML file in ZIP', apkBuild='not verified',
        scope='Linux environment only, executable presence does not prove a working build')))

def build():
    args=sys.argv[1:]
    if args == ['doctor']:
        doctor()
        return
    require(len(args)>=2,'sugarapp doctor | sugarapp init slug [ledger|blank] | sugarapp check slug | sugarapp pack slug 1.0.0')
    action,name=args[:2]
    require(re.fullmatch('[a-z][a-z0-9-]{1,39}',name),'Invalid project ID')
    folder=Path(name)
    require(not folder.is_symlink(),'Choose a regular project directory')
    page=folder/'index.html'
    if action=='init':
        mode=args[2] if len(args)>2 else 'blank'
        require(mode in ('ledger','blank'),'Unknown template')
        require(not folder.exists(),'Project exists. Edit index.html or select a new ID.')
        folder.mkdir()
        source=LEDGER if mode=='ledger' else '<!doctype html><html lang="zh"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>我的应用</title><main>开始制作</main></html>'
        page.write_text(source.replace('__APP_ID__',name),encoding='utf8')
        (folder/'README.md').write_text('编辑 index.html，内联样式和脚本。保留存储键和项目名。用 sugarapp check '+name+' 检查，再用 sugarapp pack '+name+' 1.0.0 打包。升级时增加版本号，先备份数据。',encoding='utf8')
        print('Created',page);return
    require(action in ('check','pack') and page.is_file() and not page.is_symlink(),'Missing project index.html')
    require(0<page.stat().st_size<=4*1024*1024,'Page must be 1 byte to 4 MiB')
    raw=page.read_bytes();text=raw.decode('utf8')
    require(re.search(r'<title>[^<]+</title>',text,re.I) and '</html>' in text.lower(),'Missing title or closing html tag')
    require(not re.search(r'<(?:script|img|link|iframe|source|audio|video)\b[^>]*\s(?:src|href)\s*=\s*["\x27]?(?!["\x27]?data:)',text,re.I),'Use self-contained inline resources')
    if action=='check':print('HTML structure checked only. Test interactions and persistence separately.');return
    require(len(args)==3 and re.fullmatch(r'\d{1,5}\.\d{1,5}\.\d{1,5}',args[2]),'Expected x.y.z')
    archive=folder/(name+'-'+args[2]+'.zip')
    with zipfile.ZipFile(archive,'x',zipfile.ZIP_DEFLATED) as z:z.writestr('index.html',raw)
    with zipfile.ZipFile(archive) as z:require(z.read('index.html')==raw,'Archive verification failed')
    print(json.dumps(dict(file=str(archive),version=args[2],sha256=hashlib.sha256(archive.read_bytes()).hexdigest(),format='offline-html-zip',verified='archive bytes only',androidApk=False)))

LEDGER='<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>青禾记账</title><style>\n*{box-sizing:border-box}body{margin:auto;max-width:540px;background:#f5f5ed;color:#163f35;font:16px system-ui;padding:22px 18px}header,section,li{display:flex;align-items:center;justify-content:space-between;gap:8px}h1{font-size:23px}h2{font-size:17px;margin-top:26px}section{background:#124e44;color:white;padding:22px;border-radius:24px;margin:12px 0 22px}strong{display:block;font-size:30px;margin:5px 0 16px;overflow-wrap:anywhere}small{opacity:.85}#pie{flex:none;width:88px;height:88px;border-radius:50%;border:8px solid #ffffff21}form{display:grid;grid-template-columns:1fr 1fr;gap:10px}input,button,select{font:inherit;padding:12px;border-radius:13px;border:1px solid #d7e1d7;background:white;min-width:0;color:inherit}button{cursor:pointer}form button{background:#d0ec80;border:none;font-weight:bold}ul{padding:0}li{background:white;padding:14px;border-radius:14px;margin-bottom:7px}li span{flex:1;overflow-wrap:anywhere}li button{border:none;padding:5px;color:#8d493a}#msg{color:#914126}#month{width:158px}</style></head><body>\n<header><h1>青禾记账</h1><input aria-label="统计月份" id="month" type="month"></header><section><div>本月结余<strong id="balance"></strong><small id="totals"></small></div><div id="pie" role="img" aria-label="浅绿代表收入，橙色代表支出"></div></section>\n<form id="entry"><select id="kind" aria-label="收支"><option value="-1">支出</option><option value="1">收入</option></select><input id="date" aria-label="日期" required type="date"><input id="amount" aria-label="金额" placeholder="金额 ¥" inputmode="decimal" required><input id="memo" placeholder="备注" maxlength="40" aria-label="备注"><button type="submit" style="grid-column:1/-1">记一笔</button></form><p role="status" id="msg"></p><h2>当月明细</h2><ul id="rows"></ul><small>账单仅保存在当前浏览器或应用的本地存储中。</small>\n<script>\nconst by=id=>document.getElementById(id),key=\'sugar.__APP_ID__.ledger.1\',today=new Date(Date.now()-new Date().getTimezoneOffset()*60000).toISOString().slice(0,10);\nby(\'month\').value=today.slice(0,7);by(\'date\').value=today;\nlet data=[],last=null;\nfunction read(){last=localStorage.getItem(key);const v=JSON.parse(last??\'[]\');if(!Array.isArray(v)||v.some(x=>!Number.isSafeInteger(x.c)||typeof x.d!==\'string\'||typeof x.m!==\'string\'))throw Error();data=v}\nfunction save(next){try{if(localStorage.getItem(key)!==last)throw Error();const raw=JSON.stringify(next);localStorage.setItem(key,raw);last=raw;data=next;by(\'msg\').textContent=\'\';return true}catch{by(\'msg\').textContent=\'未保存，请检查存储空间或刷新后重试。\';return false}}\nfunction draw(){let inc=0,out=0;const list=by(\'rows\');list.replaceChildren();for(const x of data.filter(x=>x.d.startsWith(by(\'month\').value)).sort((a,b)=>b.d.localeCompare(a.d))){if(x.c>0)inc+=x.c;else out-=x.c;const li=document.createElement(\'li\'),label=document.createElement(\'span\'),del=document.createElement(\'button\');label.textContent=x.d.slice(5)+\'  \'+x.m;del.textContent=\'删除\';del.onclick=()=>{if(confirm(\'删除这笔账单？\')&&save(data.filter(y=>y!==x)))draw()};li.append(label,(x.c>0?\'+\':\'\')+(x.c/100).toFixed(2),del);list.append(li)}if(!list.children.length)list.textContent=\'这个月还没有账单\';by(\'balance\').textContent=\'¥\'+((inc-out)/100).toFixed(2);by(\'totals\').textContent=\'收入 \'+(inc/100).toFixed(2)+\' · 支出 \'+(out/100).toFixed(2);by(\'pie\').style.background=inc+out?\'conic-gradient(#d0ec80 \'+100*inc/(inc+out)+\'%,#f5a976 0)\':\'#ffffff22\'}\nby(\'entry\').onsubmit=e=>{e.preventDefault();const a=by(\'amount\').value.trim(),d=by(\'date\').value;if(!/^\\d{1,9}(\\.\\d{1,2})?$/.test(a)||Number(a)<=0||!d){by(\'msg\').textContent=\'请填写日期和有效金额，最多两位小数。\';return}if(save([{c:Math.round(Number(a)*100)*Number(by(\'kind\').value),d,m:by(\'memo\').value},...data])){by(\'month\').value=d.slice(0,7);by(\'amount\').value=\'\';by(\'memo\').value=\'\';draw()}};\nby(\'month\').onchange=draw;try{read();draw()}catch{by(\'entry\').hidden=true;by(\'entry\').onsubmit=e=>e.preventDefault();by(\'msg\').textContent=\'无法读取账单，已暂停写入以保护原数据。\'}\n</script></body></html>'
if __name__=="__main__": build()
