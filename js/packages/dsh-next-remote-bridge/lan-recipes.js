// Recipes take relative files or a single question. No command line or URL comes from the phone.
import { spawn } from 'node:child_process'
import { constants, createReadStream } from 'node:fs'
import { access, copyFile, mkdir, mkdtemp, open, realpath, rm, stat, unlink } from 'node:fs/promises'
import { randomUUID } from 'node:crypto'
import { crc32 } from 'node:zlib'
import path from 'node:path'
import { tmpdir } from 'node:os'
import { resolveFile } from './lan-files.js'
import { checkNode, insideRoot } from './previews.js'

const maxBytes = 512 * 1024 * 1024
const windows = process.platform === 'win32'
const id = /^[a-zA-Z0-9_.:/-]{1,128}$/
const secret = /(?:\b(?:sk-|ghp_|github_pat_)[\w-]{10,}|Bearer\s+\S+|(?:api[_-]?key|password|secret|token)\s*[:=]\s*\S+)/i

async function locate(name, root) {
  const binary = windows ? name+'.exe' : name
  const env = process.env
  const candidates = (env.PATH || '').split(path.delimiter).filter(p=>path.isAbsolute(p)).map(p=>path.join(p,binary))
  if(name==='ffmpeg' && env.SUGARDOT_FFMPEG) candidates.unshift(env.SUGARDOT_FFMPEG)
  if(name!=='ffmpeg' && env.JAVA_HOME) candidates.unshift(path.join(env.JAVA_HOME,'bin',binary))
  for(const file of candidates) {
    if(!path.isAbsolute(file) || file.startsWith('\\\\')) continue
    try {
      const resolved = await realpath(file)
      if (insideRoot(root,resolved) || !(await stat(resolved)).isFile()) continue
      await access(resolved,constants.X_OK)
      return resolved
    } catch {}
  }
}

function modelConfig() {
  const name=process.env.SUGARDOT_MODEL_ID
  if (!name || !id.test(name)) return null
  try {
    const url=new URL(process.env.SUGARDOT_MODEL_URL || 'http://127.0.0.1:11434/v1')
    if(url.protocol!=='http:' || url.hostname!=='127.0.0.1' || !url.port ||
      url.username || url.password || url.search || url.hash || !/^\/(?:[a-zA-Z0-9_-]+\/)*v1\/?$/.test(url.pathname)) return null
    url.pathname=url.pathname.replace(/\/?$/, '/chat/completions')
    return {url,name}
  } catch {return null}
}

async function ask(config, prompt, signal) {
  const headers={'content-type':'application/json'}
  const key=process.env.SUGARDOT_MODEL_KEY
  if(key)headers.authorization='Bearer '+key
  const response=await fetch(config.url,{method:'POST',redirect:'error',headers,signal,body:JSON.stringify({
    model:config.name,messages:[{role:'user',content:prompt}],stream:false,max_tokens:1200
  })})
  if(!response.ok) {await response.body?.cancel();throw Error('model')}
  let size=0
  const data=[]
  for await(const bytes of response.body){
    size+=bytes.length
    if(size>256*1024)throw Error('model')
    data.push(bytes)
  }
  const answer=JSON.parse(Buffer.concat(data).toString('utf8'))?.choices?.[0]?.message?.content
  if(typeof answer!=='string'||!answer.trim()||secret.test(answer)||(key && answer.includes(key)))throw Error('model')
  return {reply:answer.trim().slice(0,6000)}
}

// Only explicitly installed programs. Don't pass through startup flags, provider variables or secrets.
async function run(exe,args,cwd,signal,progress) {
  signal.throwIfAborted()
  const env={}
  for (const key of ['SystemRoot','WINDIR','TEMP','TMP','LANG']) if(process.env[key]) env[key]=process.env[key]
  const child=spawn(exe,args,{cwd,env,signal,windowsHide:true,shell:false,stdio:['ignore','pipe','ignore']})
  let failed=false
  child.on('error',()=>{failed=true})
  child.stdout.on('data',buf=>{
    const frame=buf.toString().match(/(?:^|\n)frame=(\d+)/)
    if(frame)progress(Math.min(85,40+Math.floor(Number(frame[1])/10)))
  })
  const code=await new Promise(resolve=>child.once('close',resolve))
  signal.throwIfAborted()
  if(failed||code!==0)throw Error('process')
}

async function writeAll(handle,buffer) {
  let n=0
  while(n<buffer.length){
    const {bytesWritten}=await handle.write(buffer,n,buffer.length-n)
    if(!bytesWritten)throw Error('io')
    n+=bytesWritten
  }
}

// Uncompressed, UTF-8 ZIP. Inputs have already been snapshotted in private storage.
async function archive(entries,out,signal,progress) {
  const file=await open(out,'wx')
  const directory=[]
  let offset=0
  try {
    for(const [i,entry] of entries.entries()){
      const name=Buffer.from(entry.name)
      const local=Buffer.alloc(30)
      local.writeUInt32LE(0x04034b50)
      local.writeUInt16LE(20,4)
      local.writeUInt16LE(0x808,6)
      local.writeUInt16LE(33,12)
      local.writeUInt16LE(name.length,26)
      await writeAll(file,local);await writeAll(file,name)
      let crc=0,size=0
      for await(const block of createReadStream(entry.path,{signal})){
        crc=crc32(block,crc);size+=block.length
        await writeAll(file,block)
      }
      const descriptor=Buffer.alloc(16)
      descriptor.writeUInt32LE(0x08074b50)
      descriptor.writeUInt32LE(crc,4)
      descriptor.writeUInt32LE(size,8)
      descriptor.writeUInt32LE(size,12)
      await writeAll(file,descriptor)
      const central=Buffer.alloc(46)
      central.writeUInt32LE(0x02014b50)
      central.writeUInt16LE(20,4)
      local.copy(central,6,4,26)
      descriptor.copy(central,16,4,16)
      central.writeUInt16LE(name.length,28)
      central.writeUInt32LE(offset,42)
      directory.push(central,name)
      offset+=30+name.length+size+16
      progress(35+Math.floor(55*(i+1)/entries.length))
    }
    const table=Buffer.concat(directory)
    const end=Buffer.alloc(22)
    end.writeUInt32LE(0x06054b50)
    end.writeUInt16LE(entries.length,8)
    end.writeUInt16LE(entries.length,10)
    end.writeUInt32LE(table.length,12)
    end.writeUInt32LE(offset,16)
    await writeAll(file,table);await writeAll(file,end)
  }finally{await file.close()}
}

async function snapshot(root,relative,dir,index,signal,remaining) {
  const {target,info}=await resolveFile(root,relative)
  if(info.size>remaining)throw Error('size')
  const same=s=>s.dev===info.dev && s.ino===info.ino && s.nlink===1 && s.size===info.size &&
    s.mtimeMs===info.mtimeMs && s.ctimeMs===info.ctimeMs
  const src=await open(target,'r')
  try {
    if(!same(await src.stat()))throw Error('changed')
    const location=path.join(dir,String(index))
    await mkdir(location)
    const dest=path.join(location,path.basename(target))
    const file=await open(dest,'wx')
    try {
      let n=0
      for await(const bytes of src.createReadStream({signal,autoClose:false})){
        n+=bytes.length
        if(n>info.size)throw Error('changed')
        await writeAll(file,bytes)
      }
      if(n!==info.size || !same(await src.stat()) || !same(await checkNode(root,target,false)))throw Error('changed')
      return {path:dest,name:relative,size:n}
    }finally{await file.close()}
  }finally{await src.close()}
}

async function publish(root,out,name,signal) {
  const base=path.join(root,'SugarDot-Output')
  const size=(await stat(out)).size
  if(size<=0 || size>maxBytes)throw Error('size')
  await checkNode(root,root,true)
  await mkdir(base).catch(e=>{if(e.code!=='EEXIST')throw e})
  await checkNode(root,base,true)
  const dst=path.join(base,randomUUID())
  await mkdir(dst)
  const target=path.join(dst,name)
  await checkNode(root,dst,true)
  signal.throwIfAborted()
  await copyFile(out,target,constants.COPYFILE_EXCL)
  try {
    if((await checkNode(root,target,false)).size!==size)throw Error('changed')
    signal.throwIfAborted()
    return {file:path.relative(root,target).split(path.sep).join('/'),size}
  }catch(e){
    await checkNode(root,dst,true).then(()=>unlink(target)).catch(()=>{})
    throw e
  }
}

export async function localRecipes(root) {
  const [media,javac,jar]=await Promise.all(['ffmpeg','javac','jar'].map(name=>locate(name,root)))
  const model=modelConfig()
  const available=['zip','check_js']
  if(media)available.push('video','slideshow')
  if(javac && jar)available.push('java_jar')
  if(model)available.push('ask_model')
  function accepts({kind,paths,prompt}) {
    if(!available.includes(kind))return false
    if(kind==='ask_model')return paths===undefined && typeof prompt==='string' && prompt.trim().length>0 &&
      prompt.length<=4000 && !secret.test(prompt)
    if(!Array.isArray(paths)||paths.length<1||paths.length>24||prompt!==undefined ||
        paths.some(p=>typeof p!=='string'||!p||p.length>2048)||new Set(paths.map(p=>p.toLowerCase())).size!==paths.length)return false
    if(kind==='java_jar')return paths.every(p=>p.endsWith('.java'))
    if(kind==='check_js')return paths.length===1 && /\.js$/i.test(paths[0])
    if(kind==='video')return paths.length===1 && /\.(mp4|mov|m4v|webm|mkv)$/i.test(paths[0])
    if(kind==='slideshow')return paths.length<=12 && paths.every(p=>/\.(png|jpe?g|webp)$/i.test(p))
    return kind==='zip'
  }
  async function execute({kind,paths,prompt},signal,progress){
    signal.throwIfAborted()
    if(kind==='ask_model')return ask(model,prompt,signal)
    const stage=await mkdtemp(path.join(tmpdir(),'sugardot-job-'))
    try {
      let remaining=maxBytes-256*1024
      const files=[]
      for(const [index,relative] of paths.entries()){
        signal.throwIfAborted()
        const input=await snapshot(root,relative,stage,index,signal,remaining)
        files.push(input);remaining-=input.size
        progress(Math.floor(30*(index+1)/paths.length))
      }
      const input=files[0].path
      if(kind==='check_js') {
        await run(process.execPath,['--check',input],stage,signal,progress)
        return {exit:0}
      }
      const name=({zip:'files.zip',java_jar:'app.jar',video:'video.mp4',slideshow:'video.mp4'})[kind]
      const out=path.join(stage,name)
      if(kind==='zip')await archive(files,out,signal,progress)
      if(kind==='java_jar'){
        const classes=path.join(stage,'classes')
        await mkdir(classes)
        await run(javac,['-proc:none','-encoding','UTF-8','-classpath',classes,'-d',classes,...files.map(x=>x.path)],stage,signal,progress)
        progress(75)
        await run(jar,['--create','--file',out,'-C',classes,'.'],stage,signal,progress)
      }
      if(kind==='video'){
        const format=/\.(webm|mkv)$/i.test(input)?'matroska':'mov'
        await run(media,['-nostdin','-v','error','-progress','pipe:1','-protocol_whitelist','file',
          '-f',format,'-i',input,'-map','0:v:0','-map','0:a:0?','-map_metadata','-1','-t','3600',
          '-vf','scale=trunc(iw/2)*2:trunc(ih/2)*2','-threads','2','-c:v','libx264','-preset','veryfast',
          '-pix_fmt','yuv420p','-c:a','aac','-movflags','+faststart',out],stage,signal,progress)
      }
      if(kind==='slideshow'){
        const args=['-nostdin','-v','error','-progress','pipe:1']
        const filters=[]
        const labels=[]
        for (const [i,file] of files.entries()) {
          const ext=path.extname(file.path).toLowerCase()
          const decoder=ext==='.png'?'png':ext==='.webp'?'webp':'mjpeg'
          args.push('-f','image2','-pattern_type','none','-protocol_whitelist','file','-c:v',decoder,
            '-loop','1','-framerate','24','-t','3','-i',file.path)
          filters.push('['+i+':v]scale=1280:720:force_original_aspect_ratio=decrease,pad=1280:720:(ow-iw)/2:(oh-ih)/2,setsar=1,format=yuv420p[v'+i+']')
          labels.push('[v'+i+']')
        }
        filters.push(labels.join('')+'concat=n='+files.length+':v=1:a=0[out]')
        await run(media,[...args,'-filter_complex_threads','2','-filter_complex',filters.join(';'),'-map','[out]',
          '-an','-map_metadata','-1','-c:v','libx264','-threads','2','-preset','veryfast','-movflags','+faststart',out],
          stage,signal,progress)
      }
      progress(95)
      return await publish(root,out,name,signal)
    }finally{await rm(stage,{recursive:true,force:true}).catch(()=>{})}
  }
  return {available,model:model?.name,accepts,execute}
}
