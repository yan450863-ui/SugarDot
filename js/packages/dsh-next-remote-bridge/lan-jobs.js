import { randomUUID, createHash } from 'node:crypto'
import { localRecipes } from './lan-recipes.js'

const label=value=>typeof value==='string' && /^[A-Za-z0-9_-]{1,48}$/.test(value)
const roomId=value=>typeof value==='string' && /^[a-f0-9-]{36}$/.test(value)
const active=job=>job.state==='running' || job.state==='stopping'

// A service epoch belongs to a single shared root. A disconnected SSH channel only loses
// its response. Revoking the phone or stopping the share also terminates unfinished work.
export async function lanJobs(root, paired, recipes) {
  const runner=recipes??await localRecipes(root)
  const epoch=randomUUID()
  const jobs=new Map()
  let closed=false
  function info(){return {epoch,available:runner.available,model:runner.model}}
  function view(job) {
    return {request:job.request,kind:job.kind,state:job.state,progress:job.progress,created:job.created,
      code:job.code,...job.result}
  }
  function cancel(job,reason) {
    if(!active(job))return
    job.state='stopping'
    job.controller.abort(reason)
  }
  function revoke(owner) {
    for(const [key,job] of jobs)if(job.owner===owner){
      cancel(job,'revoked')
      jobs.delete(key)
    }
  }
  async function stop(){
    closed=true
    const work=[...jobs.values()]
    for(const job of work)cancel(job,'stopped')
    await Promise.allSettled(work.map(job=>job.finish))
    jobs.clear()
  }
  function dispatch(owner,op,args,valid) {
    if(closed||!valid()||!paired(owner))return {error:'disconnected'}
    if(!roomId(args?.room) || args.epoch!==epoch)return {error:'stale'}
    const {request,room,kind,paths,prompt}=args
    const mine=job=>job.owner===owner && job.room===room
    if(op==='status' && request===undefined){
      const entries=[...jobs.values()].filter(mine).reverse()
      return {jobs:entries.slice(0,12).map(job=>{
        const receipt=view(job)
        delete receipt.reply
        return receipt
      })}
    }
    if(!label(request))return {error:'invalid'}
    const key=JSON.stringify([owner,room,request])
    const old=jobs.get(key)
    if(op==='status'||op==='cancel'){
      if(!old)return {error:'missing'}
      if(op==='cancel')cancel(old,'cancelled')
      return view(old)
    }
    if(op!=='start' || Object.keys(args).some(x=>!['epoch','room','request','kind','paths','prompt'].includes(x)) ||
      !runner.accepts({kind,paths,prompt}))return {error:'invalid'}
    const signature=createHash('sha256').update(JSON.stringify([kind,paths,prompt])).digest('hex')
    if(old)return old.signature===signature?view(old):{error:'conflict'}
    const items=[...jobs.values()]
    if(items.filter(active).length>=2||items.some(job=>mine(job)&&active(job)))return {error:'busy'}
    if(items.length>=512||items.filter(job=>job.owner===owner).length>=128)return {error:'limit'}
    const controller=new AbortController()
    const job={owner,room,request,kind,signature,state:'running',progress:0,created:Date.now(),controller}
    jobs.set(key,job)
    const timer=setTimeout(()=>cancel(job,'timeout'),kind==='ask_model'?120000:600000)
    timer.unref()
    job.finish=Promise.resolve().then(()=>runner.execute({kind,paths,prompt},controller.signal,
      p=>{job.progress=Math.max(job.progress,Math.min(99,Math.trunc(p)))}))
      .then(result=>{
        job.result=result
        job.state='done'
        job.progress=100
      },error=>{
        job.state=controller.signal.aborted?'cancelled':'failed'
        job.code=controller.signal.aborted?controller.signal.reason:
          kind==='ask_model'?'model_unavailable':
          ['size','changed','process'].includes(error?.message)?error.message:'invalid_input'
      }).finally(()=>clearTimeout(timer))
    return view(job)
  }
  return {info,dispatch,revoke,stop}
}
