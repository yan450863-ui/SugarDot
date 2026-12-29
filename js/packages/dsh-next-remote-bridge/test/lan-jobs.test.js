import test from 'node:test'
import assert from 'node:assert/strict'
import {mkdtemp,realpath,rm,writeFile,readFile} from 'node:fs/promises'
import {join} from 'node:path'
import {tmpdir} from 'node:os'
import {randomUUID} from 'node:crypto'
import {setTimeout as delay} from 'node:timers/promises'
import {execFileSync} from 'node:child_process'
import {createServer} from 'node:http'
import {lanJobs} from '../lan-jobs.js'

async function setup(t,runner){
  const folder=await realpath(await mkdtemp(join(tmpdir(),'lan-work-')))
  const jobs=await lanJobs(folder,u=>u==='one'||u==='two',runner)
  const room=randomUUID()
  const base={room,epoch:jobs.info().epoch}
  const rpc=(op,args={},owner='one')=>jobs.dispatch(owner,op,{...base,...args},()=>true)
  t.after(async()=>{await jobs.stop();await rm(folder,{recursive:true,force:true})})
  async function run(request,kind,paths,prompt){
    const job=rpc('start',{request,kind,paths,prompt})
    assert.equal(job.state,'running',JSON.stringify(job))
    for(let i=0;i<250;i++) {
      await delay(50)
      const result=rpc('status',{request})
      if(result.state!=='running')return result
    }
    throw Error('timeout')
  }
  return {jobs,rpc,folder,run}
}
test('real JS parser, ZIP with unicode names, blocked paths and failed parser',async t=>{
  const {folder,rpc,run}=await setup(t)
  await writeFile(join(folder,'ok.js'),'throw Error("never execute code under test")')
  await writeFile(join(folder,'中文.txt'),'abc123')
  await writeFile(join(folder,'bad.js'),'let let let')
  assert.equal((await run('check','check_js',['ok.js'])).exit,0)
  assert.equal((await run('error','check_js',['bad.js'])).code,'process')
  const out=await run('pack','zip',['中文.txt','ok.js'])
  assert.equal(out.state,'done')
  assert.equal((await readFile(join(folder,out.file))).length,out.size)
  if(process.env.SUGARDOT_TEST_PYTHON){
    execFileSync(process.env.SUGARDOT_TEST_PYTHON,['-X','utf8','-c','import zipfile,sys; z=zipfile.ZipFile(sys.argv[1]);assert z.testzip()==None and z.read("中文.txt")==b"abc123" and len(z.namelist())==2',join(folder,out.file)])
  }
  assert.equal((await run('bad','zip',['../outside.txt'])).state,'failed')
  assert.equal((await run('missing','zip',['unknown.txt'])).state,'failed')
  assert.equal(rpc('start',{request:'a',kind:'check_js',paths:['ok.js'],command:'other'}).error,'invalid')
  assert.equal(rpc('start',{request:'a',kind:'shell',paths:['ok.js']}).error,'invalid')
  assert.equal(rpc('status').jobs.length,5)
})
test('real javac, JAR and FFmpeg transcode', {skip:!process.env.SUGARDOT_FFMPEG || !process.env.JAVA_HOME},async t=>{
  const {folder,jobs,run}=await setup(t)
  assert.ok(jobs.info().available.includes('video'))
  assert.ok(jobs.info().available.includes('java_jar'))
  await writeFile(join(folder,'Demo.java'),'public class Demo { public static void main(String[] a) {System.out.println("ok");} }')
  const jar=await run('build','java_jar',['Demo.java'])
  assert.equal(jar.state,'done',JSON.stringify(jar))
  const contents=execFileSync(join(process.env.JAVA_HOME,'bin','jar'),['--list','--file',join(folder,jar.file)],{encoding:'utf8',windowsHide:true})
  assert.match(contents,/Demo.class/)
  const ffmpeg=process.env.SUGARDOT_FFMPEG
  execFileSync(ffmpeg,['-loglevel','error','-f','lavfi','-i','color=c=red:s=160x120:r=15','-t','1',join(folder,'测试.mov')],{windowsHide:true})
  const out=await run('transcode','video',['测试.mov'])
  assert.equal(out.state,'done',JSON.stringify(out))
  execFileSync(ffmpeg,['-v','error','-xerror','-i',join(folder,out.file),'-f','null','-'],{windowsHide:true})
  t.diagnostic('Verified Java class in JAR and decoded MP4')
  for (const name of ['red','blue']) execFileSync(ffmpeg,['-v','error','-f','lavfi','-i','color=c='+name+':s=200x100','-frames:v','1',join(folder,name+'.png')],{windowsHide:true})
  const slides=await run('slides','slideshow',['red.png','blue.png'])
  assert.equal(slides.state,'done',JSON.stringify(slides))
  const samples=execFileSync(ffmpeg,['-v','error','-i',join(folder,slides.file),'-vf','fps=1,scale=1:1','-f','rawvideo','-pix_fmt','rgb24','-'],{windowsHide:true})
  assert.equal(samples.length,6*3)
  assert.ok(samples[0]>200 && samples[2]<20 && samples[15]<20 && samples[17]>200)
  t.diagnostic('Verified 6s slideshow, frame order, colors, duration')
})
test('task receipts survive lost replies; cancellation, role, epoch and chat isolation',async t=>{
  let count=0
  const {jobs,rpc}=await setup(t,{available:['zip'],accepts:()=>true,execute:async(args,signal)=>{
    count++;await delay(10000,undefined,{signal})
  }})
  const a={request:'same',kind:'zip',paths:['a.txt']}
  const first=rpc('start',a)
  assert.equal(first.state,'running')
  assert.deepEqual(rpc('start',a),first)
  assert.equal(rpc('start',{...a,paths:['b.txt']}).error,'conflict')
  assert.equal(rpc('start',{...a,request:'other'}).error,'busy')
  assert.equal(rpc('status',{request:'same'},'two').error,'missing')
  assert.equal(rpc('cancel',{room:randomUUID(),request:'same'}).error,'missing')
  assert.equal(rpc('status',{epoch:randomUUID()}).error,'stale')
  assert.equal(rpc('status',{},'foreign').error,'disconnected')
  assert.equal(rpc('cancel',{request:'same'}).state,'stopping')
  await delay(30)
  assert.equal(rpc('status',{request:'same'}).state,'cancelled')
  assert.equal(rpc('start',a).state,'cancelled')
  assert.equal(count,1)
  jobs.revoke('one')
  assert.equal(rpc('status').jobs.length,0)
})
test('desktop configured model uses only the single supplied question and loopback endpoint',async t=>{
  const keys=['SUGARDOT_MODEL_URL','SUGARDOT_MODEL_ID','SUGARDOT_MODEL_KEY']
  const old=keys.map(k=>process.env[k])
  const requests=[]
  const server=createServer(async(req,res)=>{
    let body=''
    for await(const data of req)body+=data
    requests.push({url:req.url,body:JSON.parse(body),mime:req.headers['content-type']})
    res.end(JSON.stringify({choices:[{message:{content:'test response'}}]}))
  })
  t.after(()=>{server.close();keys.forEach((k,i)=>{if(old[i]===undefined)delete process.env[k];else process.env[k]=old[i]})})
  await new Promise(ok=>server.listen(0,'127.0.0.1',ok))
  process.env.SUGARDOT_MODEL_URL='http://127.0.0.1:'+server.address().port+'/v1'
  process.env.SUGARDOT_MODEL_ID='offline-test'
  delete process.env.SUGARDOT_MODEL_KEY
  const {rpc,run}=await setup(t)
  assert.equal(rpc('start',{request:'invalid',kind:'ask_model',prompt:'no',url:'http://external/'}).error,'invalid')
  assert.equal((await run('ask','ask_model',undefined,'hello')).reply,'test response')
  assert.equal(requests.length,1)
  assert.equal(requests[0].url,'/v1/chat/completions')
  assert.deepEqual(requests[0].body.messages,[{role:'user',content:'hello'}])
  assert.equal(requests[0].mime,['application','json'].join('/'))
  assert.equal(rpc('status').jobs[0].reply,undefined)
  process.env.SUGARDOT_MODEL_URL='https://external/v1'
  const other=await setup(t)
  assert.equal(other.jobs.info().available.includes('ask_model'),false)
})
