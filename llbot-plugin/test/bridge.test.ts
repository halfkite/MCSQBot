import { createTestApp, type TestApp } from '@luckylillia-dev/plugin-sdk/testing'
import type { FetchHandler } from '@luckylillia-dev/plugin-sdk'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { once } from 'node:events'
import { randomInt } from 'node:crypto'
import { WebSocketServer, WebSocket } from 'ws'
import * as plugin from '../src/index.js'
import { prepareTargets, parseList, type Target } from '../src/connection.js'

let app: TestApp
let second: WebSocketServer
let server: WebSocketServer
let events: any[]
let api: FetchHandler
let t: Target
let peer: WebSocket
const group = {guildId:'101',userId:'200'}
beforeEach(async () => {
  events = []
  app = await createTestApp()
  app.ctx.provide('webuiServer')
  app.ctx.set('webuiServer', {route(_path: string, handler: FetchHandler) { api = handler; return () => {} }})
  // Restrict loopback tests to the IANA dynamic range accepted by the host WebSocket API.
  const start = randomInt(49152, 65536)
  for (let n = 0; n < 16384; n++) {
    server = new WebSocketServer({host:'127.0.0.1', port:49152+(start-49152+n)%16384})
    try { await once(server, 'listening'); break }
    catch (e) {
      if (!['EADDRINUSE','EACCES'].includes((e as NodeJS.ErrnoException).code ?? '')) throw e
      server.close()
    }
  }
  const address = server.address() as {port:number}
  t = {id:'s1',name:'生存服',mode:'bridge',sid:'qq:123',groups:['101'],relay:true,
    url:'ws://127.0.0.1:' + address.port + '/v1', secret:'test-only-1234567890123456789',host:'127.0.0.1',port:25575,log:''}
  second = new WebSocketServer({host:'127.0.0.1',port:0})
  await once(second,'listening')
  const url2='ws://127.0.0.1:'+(second.address() as {port:number}).port+'/v1'
  for(const endpoint of [server,second]) endpoint.on('connection', ws => {
    ws.on('message', data => {
      const e = JSON.parse(data.toString())
      events.push({...e,endpoint:endpoint===server?'s1':'s2'})
      if (e.type==='manage') ws.send(JSON.stringify({type:'managed',id:e.id,result:{code:'issued-code',ttl:300000}}))
      if (e.type === 'auth') {
        if (e.secret === t.secret) peer = ws
        ws.send(JSON.stringify({type:'ready',id:e.secret === t.secret ? t.id : 's2',version:1,prefix:'/'}))
      }
      if (e.type === 'status') ws.send(JSON.stringify({type:'status',management:true,online:5,fake:1,tps:20,mspt:8.2,max:20,players:[{name:"Steve"}]}))
      if (e.type === 'message') ws.send(JSON.stringify({type:'reply',id:e.id,text:'收到 ' + e.text,group:e.group}))
    })
  })
  await app.ctx.plugin(plugin,{servers:[{...t,sid:'123'}, {...t,id:'s2',url:url2,name:'创造服',secret:t.secret + '-2'},
    {...t,id:'bad',sid:'',groups:[],url:'bad-url',secret:'short'}]})
  await vi.waitFor(async () => {
    const res = await api.fetch(new Request('http://localhost/api/mcsqbot'))
    const body = await res.text()
    expect(body).not.toContain(t.secret)
    const rows = JSON.parse(body).data.servers
    expect(rows.map((s: any)=>s.state)).toEqual(['在线','在线','配置待完善'])
    expect(rows[0].sid).toBe('qq:123')
    expect(rows[2].errors).toHaveLength(4)
    expect(server.clients.size+second.clients.size).toBe(2)
  },{timeout:2000})
})
afterEach(async () => {
  await app.dispose()
  for (const ws of server.clients) ws.terminate()
  server.close()
  for(const ws of second.clients) ws.terminate()
  second.close()
})
it('renders fallback and button status only for the configured account and group', async () => {
  const bot = app.bot({platform:'qq',selfId:'123'})
  expect((await bot.receive('/mc',group)).join('')).toContain('真人 4')
  expect(await bot.receive('/mc',{...group,guildId:'102'})).toEqual([])
  expect(await bot.receive('/mc')).toEqual([])
  expect(await app.bot({platform:'qq',selfId:'456'}).receive('/mc',group)).toEqual([])
})
it('only renders clickable Markdown help for capable official QQ sessions', async () => {
  const bot=app.bot({platform:'qq',selfId:'123',features:['message.markdown','message.button']})
  const result=(await bot.receive('/mc help',group)).join('')
  expect(result).toContain('markdown')
  expect(result).toContain('button-group')
  expect(result).toContain('绑定白名单')
  for (const [platform,features] of [['ntqq',['message.markdown','message.button']],['qq',[]]] as const) {
    const parts=plugin.helpCard({bot:{platform,features}} as any,true).join('')
    expect(parts).toContain('/mc list')
    expect(parts).not.toContain('<markdown')
    expect(parts).not.toContain('<button')
  }
})
it('passes the caller and matches replies to their session', async () => {
  const bot = app.bot({platform:'qq',selfId:'123',features:['message.button','message.markdown']})
  const result = (await bot.receive('<at id="123"/> /mc',group)).join('')
  expect(result).toContain('button-group')
  expect((await bot.receive('/mc players 1',group)).join('')).toContain('Steve')
  expect((await bot.receive('/mc players 0',group)).join('')).toContain('页码范围')
  expect((await bot.receive('/mc switch',group)).join('')).toContain('/mc switch s1')
  await bot.receive('<at id="123"/> /mc list',group)
  await vi.waitFor(() => expect(bot.sent.at(-1)?.content).toContain('收到 /list'))
  expect(events.find(e=>e.type==='message')).toMatchObject({group:'101',sender:'200',mentioned:true})
  await bot.emit('guild-member-removed',{guild:{id:'101'},user:{id:'200'}})
  await vi.waitFor(() => expect(events.some(e=>e.type==='leave' && e.sender==='200')).toBe(true))
})
it('filters group broadcasts, deduplicates repeats and releases the socket', async () => {
  const bot = app.bot({platform:'qq',selfId:'123',features:['message.proactive']})
  for (let i=0;i<2;i++) peer.send(JSON.stringify({type:'game',groups:['101','102'],text:'Hello',id:'same'}))
  await vi.waitFor(() => expect(bot.sent).toEqual([{channelId:'101',content:'Hello'}]))
  await app.dispose()
  await vi.waitFor(() => expect(server.clients.size+second.clients.size).toBe(0))
})
it('rejects ambiguous targets and parses vanilla direct status', () => {
  expect(prepareTargets([t,t]).every(row => row.errors.length === 1)).toBe(true)
  expect(prepareTargets([{...t,secret:'short'}])[0].errors[0]).toContain('密钥')
  expect(parseList('There are 2 of a max of 10 players online: A, B')).toMatchObject({online:2,max:10,players:[{name:'A'},{name:'B'}]})
  expect(() => parseList('unknown command')).toThrow()
})

it('handles an official AppID, never silently converts an NTQQ SID or opens a blank group', () => {
  const [official, personal, invalid, empty] = prepareTargets([
    {...t,id:'q',sid:' 123456 ',groups:[' g ','g']},
    {...t,id:'nt',sid:'ntqq:123456'},
    {...t,id:'err',sid:'qq:'},
    {...t,id:'empty',groups:['   ']}
  ])
  expect(official.errors).toEqual([])
  expect(official.target).toMatchObject({sid:'qq:123456',groups:['g']})
  expect(personal.target.sid).toBe('ntqq:123456')
  expect(invalid.errors).toHaveLength(1)
  expect(invalid.errors[0]).toContain('SID')
  expect(empty.errors).toHaveLength(1)
  expect(empty.errors[0]).toContain('群标识')
})

it('isolates the selected server by group member and respects disabled lists', async () => {
  const bot = app.bot({platform:'qq',selfId:'123'})
  expect((await bot.receive('/mc switch s2',group)).join('')).toContain('已切换到 创造服')
  expect((await bot.receive('/mc',group)).join('')).toContain('创造服')
  const other = {...group,userId:'another'}
  expect((await bot.receive('/mc',other)).join('')).toContain('生存服')
  peer.send(JSON.stringify({type:'status',online:1,listEnabled:false,players:[{name:'Steve'}]}))
  await vi.waitFor(async () => {
    const output = (await bot.receive('/mc players',other)).join('')
    expect(output).toContain('在线玩家查询已关闭')
    expect(output).not.toContain('Steve')
  })
})

it('routes binding only to the requested server and strips its ID before delivery', async()=>{
  const bot=app.bot({platform:'qq',selfId:'123'})
  await bot.receive('/mc 绑定群 s2 123456 -testcode',group)
  await vi.waitFor(()=>expect(events.filter(e=>e.type==='message')).toMatchObject([
    {endpoint:'s2',text:'/绑定群 123456 -testcode'}]))
  expect((await bot.receive('/mc',group)).join('')).toContain('生存服')
  expect((await bot.receive('/mc 绑定群 unknown 123456 test',group)).join('')).toContain('服务器')
  expect((await bot.receive('/mc 绑定群 123456 test',group)).join('')).toContain('服务器 ID')
  expect(events.filter(e=>e.type==='message')).toHaveLength(1)
})
it('matches an old style command to the issuing bridge without broadcasting',async()=>{
  const bot=app.bot({platform:'qq',selfId:'123'})
  const res=await api.fetch(new Request('http://localhost/api/mcsqbot/manage',{method:'POST',
    headers:{'content-type':'application/json'},body:JSON.stringify({server:'s2',action:'admin.issue'})}))
  expect((await res.json()).success).toBe(true)
  await bot.receive('/mc 绑定群管理 123456 issued-code',group)
  await vi.waitFor(()=>expect(events.filter(e=>e.type==='message')).toMatchObject([
    {endpoint:'s2',text:'/绑定群管理 123456 issued-code'}]))
})
it('allows different IDs on the same endpoint',()=>{
  expect(prepareTargets([t,{...t,id:'s2'}]).map(r=>r.errors)).toEqual([[],[]])
})

it('previews and selectively applies safe settings to multiple servers without modifying bindings or secrets',async()=>{
  const configure=vi.fn(),manage=vi.fn(async(action:string,params:any)=>{
    if(action==='keywords.read')return {revision:'target',document:{adminOnly:true,allowGroupAdd:false,rules:[]}}
    return {}
  })
  const settings=new Proxy({'relay.events.deaths':true,'whitelist.enabled':true,'keywords.enabled':true,
    'commands.adminOnly':false,'commands.execution.presetsEnabled':true,groups:['other'],'bridge.secret':'private'},{
    getOwnPropertyDescriptor:(target,key)=>Reflect.getOwnPropertyDescriptor(target,key)??{configurable:true,value:false}})
  const make=(id:string,values:any)=>({target:{id,mode:'bridge'},status:{management:true,settings:values},configure,manage})
  const dest=new Proxy({'relay.events.deaths':false,'whitelist.enabled':false,'keywords.enabled':false,
    'commands.adminOnly':true,'commands.execution.presetsEnabled':false,groups:['own'],'bridge.secret':'own'},{
    getOwnPropertyDescriptor:(target,key)=>Reflect.getOwnPropertyDescriptor(target,key)??{configurable:true,value:false}})
  const source={...make('a',settings),manage:vi.fn(async()=>({revision:'source',document:{allowGroupAdd:true,adminOnly:false,
    rules:[{keyword:'hi',match:'exact',reply:'hello'}]}}))}
  const links:any=[source,make('b',dest),make('c',dest)]
  for(const whitelist of [false,true])for(const keywords of [true,false]){
    const body={source:'a',targets:['b','c'],keywords,whitelist}
    vi.clearAllMocks()
    const preview=await plugin.syncInstances(links,body)
    expect(JSON.stringify(preview)).not.toContain('private')
    expect(configure).not.toHaveBeenCalled()
    const revisions=Object.fromEntries(preview.map(r=>[r.id,r.revision!]))
    await plugin.syncInstances(links,{...body,revisions})
    expect(configure).toHaveBeenCalledTimes(2)
    expect(configure.mock.calls[0][1]).toEqual({'relay.events.deaths':true,...(whitelist?{'whitelist.enabled':true}:{}),
      ...(keywords?{'keywords.enabled':true}:{})})
    if(keywords)expect(manage).toHaveBeenCalledWith('keywords.save',{revision:'target',document:{
      allowGroupAdd:false,adminOnly:true,rules:[{keyword:'hi',match:'exact',reply:'hello'}]}})
    else expect(manage).not.toHaveBeenCalled()
    const stale=await plugin.syncInstances(links,{...body,revisions:{}})
    expect(stale.every(r=>r.error)).toBe(true)
    expect(configure).toHaveBeenCalledTimes(2)
  }
})
