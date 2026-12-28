import {createHash,randomUUID} from 'node:crypto'
import {relayPhone} from './collaboration.js'

// The phone supplies a per-chat random handle, never an arbitrary desktop thread ID.
export function peerChannel({scope,allowed,target,dispatch,relay=relayPhone}) {
  const sessions=new Map()
  return async p=>{
    if (!allowed(p?.mode) || !/^[0-9a-f-]{36}$/.test(p?.room??'')) return {error:'locked'}
    const owner=createHash('sha256').update(JSON.stringify([scope,p.room])).digest('hex')
    if(p.mode==='mcp') {
      const response=await relay(owner,p)
      return allowed(p.mode)?response:{error:'locked'}
    }
    if(p.mode!=='native')return {error:'unsupported'}
    const prior=sessions.get(owner)
    if(p.op==='link') {
      for(const [key,value] of sessions)if(value.expires<=Date.now()&&!value.active)sessions.delete(key)
      if(sessions.has(owner)||sessions.size>=32)return {error:'busy'}
      sessions.set(owner,{active:false,expires:Date.now()+3600000})
      return {linked:true,agent:target}
    }
    if(!prior||prior.expires<=Date.now()) {sessions.delete(owner);return {error:'expired'}}
    if(p.op==='close'){sessions.delete(owner);return {closed:true}}
    if(prior.active)return {error:'busy'}
    prior.active=true
    const check=()=>allowed(p.mode)&&sessions.get(owner)===prior&&prior.expires>Date.now()
    try {
      if(p.op==='info')return {linked:true,agent:target,thread:prior.id,expires:prior.expires}
      if(p.op==='read') {
        if(!prior.id)return {running:false,messages:[]}
        const r=await dispatch('read',{id:prior.id})
        if(!check()||r.error)return {error:r.error||'locked'}
        return {running:!!r.running,failure:r.failure,needsApproval:!!r.approval,thread:prior.id,
          messages:(r.messages??[]).filter(m=>m.role==='assistant'&&m.phase!=='commentary').slice(-3).map(m=>({seq:m.seq,text:String(m.text||'').slice(0,4000)}))}
      }
      if(p.op==='cancel') {
        if(!prior.id||target!=='codex')return {error:'unsupported'}
        const r=await dispatch('read',{id:prior.id})
        if(!check()||!r.liveTurn||!r.interruptible||p.task!==prior.last)return {error:'not_pending'}
        return dispatch('interrupt',{id:prior.id,turn:r.liveTurn})
      }
      if(!['task','send'].includes(p.op)||typeof p.text!=='string'||!p.text.trim()||p.text.length>8000||p.text.trimStart().startsWith('/')||!/^[a-zA-Z0-9_-]{1,32}$/.test(p.request??''))return {error:'invalid_request'}
      prior.receipts??=new Map()
      if(prior.receipts.has(p.request)) {
        const old=prior.receipts.get(p.request)
        return old.text===p.text?old.reply:{error:'conflict'}
      }
      if(prior.receipts.size>=64)return {error:'room_full'}
      const receipt={text:p.text,reply:{error:'unknown_check_read'}}
      prior.receipts.set(p.request,receipt)
      if(!prior.id) {
        const created=await dispatch('create',{assistant:target})
        if(!created.id||created.error||!check())return receipt.reply={error:created.error||'locked'}
        prior.id=created.id
      }
      const page=await dispatch('read',{id:prior.id})
      if(!check()||page.running||page.error)return receipt.reply={error:page.error||'busy'}
      const result=await dispatch('send',{id:prior.id,text:p.text,requestId:randomUUID()})
      if(!check())return receipt.reply
      if(result.accepted)prior.last=p.request
      return receipt.reply=result.accepted?{accepted:true,task:p.request,thread:prior.id}:{error:result.error||'unknown_check_read'}
    } finally {prior.active=false}
  }
}
