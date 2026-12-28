import {readFile,writeFile,rename,realpath,lstat,mkdir} from 'node:fs/promises'
import path from 'node:path'
import {randomUUID,createHash} from 'node:crypto'
import os from 'node:os'

const check=v=>{if(!v) throw Error('Unsafe or modified configuration')}
const object=v=>v&&typeof v==='object'&&!Array.isArray(v)
const hash=s=>createHash('sha256').update(s).digest('hex')
const optional=async f=>readFile(f,'utf8').catch(e=>{if(e.code!=='ENOENT')throw e;return null})
async function checked(file) {
  const stat=await lstat(file).catch(e=>{if(e.code!=='ENOENT')throw e})
  if(stat)check(stat.isFile()&&!stat.isSymbolicLink()&&stat.nlink===1&&stat.size<2000000&&path.relative(file,await realpath(file))==='')
  return optional(file)
}
// A Windows profile can use DOS short names. Normalize only actual directory
// components, and do not accept junctions or other link-based redirects.
async function configurationParent(parent) {
  const resolved=await realpath(parent)
  if(path.relative(parent,resolved)==='') {
    check(!(await lstat(parent)).isSymbolicLink())
    return resolved
  }
  check(process.platform==='win32'&&path.isAbsolute(parent))
  const root=path.parse(parent).root
  check(path.relative(root,path.parse(resolved).root)==='')
  const parts=parent.slice(root.length).split(path.sep)
  const full=resolved.slice(root.length).split(path.sep)
  check(parts.length===full.length)
  let cursor=root
  for(const [i,part] of parts.entries()) {
    check(part.toLowerCase()===full[i].toLowerCase()||/^[^~.]{1,6}~\d+(?:\.[^.]{1,3})?$/.test(part))
    cursor=path.join(cursor,part)
    const stat=await lstat(cursor)
    check(stat.isDirectory()&&!stat.isSymbolicLink())
  }
  check(path.relative(resolved,await realpath(parent))==='')
  return resolved
}
// Only strict JSON profiles. Never rewrite a foreign server definition or an edited backup.
export async function manageClient(target,op,config,user=os.homedir(),app=process.env.APPDATA) {
  const files=new Map([['Cursor',path.join(user,'.cursor','mcp.json')],['Gemini',path.join(user,'.gemini','settings.json')]])
  if(app)files.set('ClaudeDesktop',path.join(app,'Claude','claude_desktop_config.json'))
  const candidate=files.get(target);check(candidate&&['install','remove','restore'].includes(op))
  const file=path.join(await configurationParent(path.dirname(candidate)),path.basename(candidate))
  const before=await checked(file), doc=JSON.parse((before??'{}').replace(/^\uFEFF/,''))
  check(object(doc)&&(!Object.hasOwn(doc,'mcpServers')||object(doc.mcpServers)))
  doc.mcpServers??={}
  const old=doc.mcpServers.sugardot
  const backup=file+'.sugardot-backup'
  const prev=await checked(backup)
  if(old!==undefined)check(object(old)&&old.env?.SUGARDOT_MANAGED==='bridge-v1'&&old.args?.[1]==='--stdio')
  let next
  if(op==='restore') {
    const saved=JSON.parse(prev??'null');check(saved&&saved.after===hash(before??'')&&typeof saved.before==='string')
    next=saved.before
  } else {
    if(op==='remove'){check(old);delete doc.mcpServers.sugardot}
    else doc.mcpServers.sugardot=config
    next=JSON.stringify(doc,null,2)+'\n'
    if(next===before)return {updated:false}
    if(prev!==null)check(JSON.parse(prev).managed==='SugarDot-v1')
    const temp=backup+'.'+randomUUID()
    await writeFile(temp,JSON.stringify({managed:'SugarDot-v1',before:before??'{}',after:hash(next)}),{flag:'wx',mode:0o600})
    check(await checked(backup)===prev);await rename(temp,backup)
  }
  const tmp=file+'.'+randomUUID()
  await writeFile(tmp,next,{flag:'wx',mode:0o600});check(await checked(file)===before)
  await rename(tmp,file);check(await checked(file)===next)
  return {updated:true}
}
