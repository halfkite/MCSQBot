// Started by BridgeSocketTest against a real Java WebSocket listener on loopback.
import { createTestApp } from '@luckylillia-dev/plugin-sdk/testing'
import assert from 'node:assert/strict'
import { setTimeout as sleep } from 'node:timers/promises'
import * as plugin from '../dist/index.js'

const app = await createTestApp()
let handler
app.ctx.provide('webuiServer')
app.ctx.set('webuiServer', { route(_, h) { handler = h; return () => {} } })
async function waitFor(test) {
  for (let i = 0; i < 120; i++) {
    if (await test()) return
    await sleep(50)
  }
  throw new Error('Timed out waiting for ' + test)
}
try {
  await app.ctx.plugin(plugin, { servers: [
    {id:'server-1',name:'互联验证',sid:'qq:123',groups:['g'],mode:'bridge',relay:false,
      url:'ws://127.0.0.1:' + process.env.TEST_PORT + '/v1',secret:process.env.TEST_SECRET}
  ]})
  const bot = app.bot({platform:'qq',selfId:'123',features:['message.markdown','message.button']})
  const account = {guildId:'g',userId:'user'}
  await waitFor(async () => {
    const res = await handler.fetch(new Request('http://localhost/api/mcsqbot'))
    const {data} = await res.json()
    if (data.history.length) console.warn(data.history[0])
    return data.servers[0].state === '在线'
  })
  const dashboard = await (await handler.fetch(new Request('http://localhost/api/mcsqbot'))).json()
  const base = dashboard.data.servers[0].status.settings
  const save = async () => (await handler.fetch(new Request('http://localhost/api/mcsqbot/configure',{
    method:'POST',headers:{'Content-Type':'application/json'},
    body:JSON.stringify({server:'server-1',base,changes:{'relay.events.deaths':false,'keywords.enabled':true}})
  }))).json()
  const saved = await save()
  assert.equal(saved.success,true)
  assert.equal(saved.data.settings['relay.events.deaths'],false)
  assert.equal((await save()).success,false)
  assert.match((await bot.receive('/mc',account)).join(''),/假人 1/)
  async function manage(action,params={}) {
    return (await handler.fetch(new Request('http://localhost/api/mcsqbot/manage',{
      method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({server:'server-1',action,params})
    }))).json()
  }
  assert.equal((await manage('admin.issue')).success,false)
  const groupCode = (await manage('group.issue')).data
  assert.equal(groupCode.ttl,300000)
  assert.ok(groupCode.code.length>0)
  assert.ok(!(await (await handler.fetch(new Request('http://localhost/api/mcsqbot'))).text()).includes(groupCode.code))
  assert.equal((await manage('group.cancel')).success,true)
  const {revision,document}= (await manage('keywords.read')).data
  document.rules=[{keyword:'^来自',match:'regex',reply:'第一行\n第二行'},{keyword:'群聊',match:'contains',reply:'second'}]
  const test=await manage('keywords.test',{document,text:'来自群聊'})
  assert.equal(test.data.reply,'第一行\n第二行')
  assert.equal((await manage('keywords.save',{revision,document})).success,true)
  assert.equal((await manage('keywords.save',{revision,document})).success,false)
  assert.deepEqual((await manage('keywords.read')).data.document,document)
  await bot.receive('来自群聊',account)
  await waitFor(()=>bot.sent.some(item=>item.content.includes('第二行')))
  for (const command of ['/help','/mc help 绑定']) {
    const start=bot.sent.length
    await bot.receive(command,account)
    await waitFor(() => bot.sent.length > start)
    const menu=bot.sent.at(-1).content
    assert.match(menu,/markdown/)
    assert.match(menu,/在线玩家/)
    assert.match(menu,/关键词回复/)
    assert.doesNotMatch(menu,/绑定管理|绑定群|绑定管理员|绑定码|help 绑定|白名单帮助/)
  }
  await bot.receive('/list',account)
  await waitFor(() => bot.sent.some(item => item.content.includes('查看假人')))
  await bot.receive('/mc list 假人',account)
  await waitFor(() => bot.sent.some(item => item.content.includes('假人 1/1')))
  await bot.receive('/mc 帮助图片',account)
  await waitFor(() => bot.sent.some(item => item.content.includes('image/png')))
  await bot.receive('/mc 白名单查询',account)
  await waitFor(() => bot.sent.some(item => item.content.includes('白名单绑定模块未启用')))
} finally {
  await app.dispose()
}
