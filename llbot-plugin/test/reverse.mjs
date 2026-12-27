// Two Java clients share this LLBot listener, including across plugin restarts.
import {WebSocket} from 'ws'
import {once} from 'node:events'
import { createTestApp } from '@luckylillia-dev/plugin-sdk/testing'
import assert from 'node:assert/strict'
import { setTimeout as sleep } from 'node:timers/promises'
import * as plugin from '../dist/index.js'

const app = await createTestApp()
let handler
app.ctx.provide('webuiServer')
app.ctx.set('webuiServer', { route(_, h) { handler = h; return () => {} } })
async function waitFor(test) {
  for (let i = 0; i < 280; i++) {
    if (await test()) return
    await sleep(50)
  }
  throw new Error('Timed out waiting for ' + test)
}
try {
  await app.ctx.plugin(plugin,{servers:[0,1].map(i=>({
    id:'s'+i,name:'实例'+i,sid:'qq:123',groups:['g'],mode:'bridge',reverse:true,relay:false,
    url:'ws://127.0.0.1:'+process.env.TEST_PORT+'/v1',secret:process.env['SECRET_'+i]
  }))})
  const dashboard=async()=> (await (await handler.fetch(new Request('http://localhost/api/mcsqbot'))).json()).data
  await waitFor(async()=> (await dashboard()).servers.every(row=>row.state==='在线'))
  const invalid=new WebSocket('ws://127.0.0.1:'+process.env.TEST_PORT+'/v1')
  await once(invalid,'message')
  invalid.send(JSON.stringify({type:'reverse',id:'s0',nonce:crypto.randomUUID(),proof:'0'.repeat(64)}))
  assert.equal((await once(invalid,'close'))[0],1008)
  assert.ok((await dashboard()).servers.every(row=>row.state==='在线'))
  const sync=async revisions=>{
    const res=await handler.fetch(new Request('http://localhost/api/mcsqbot/sync-instances',{
      method:'POST',headers:{'content-type':'application/json'},
      body:JSON.stringify({source:'s0',targets:['s1'],whitelist:false,keywords:true,revisions})
    }))
    const result=await res.json()
    assert.equal(result.success,true,result.message)
    assert.ok(!result.data[0].error,result.data[0].error)
    return result.data[0]
  }
  const preview=await sync()
  await sync({s1:preview.revision})
  await waitFor(async()=> (await dashboard()).servers.every(row=>row.status?.settings?.['relay.events.deaths']))
  const bot=app.bot({platform:'qq',selfId:'123'})
  assert.match((await bot.receive('/mc switch s1',{guildId:'g',userId:'u'})).join(''),/实例1/)
} finally { await app.dispose() }
