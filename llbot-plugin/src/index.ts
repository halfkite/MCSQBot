import { Schema, h, type Context, type Session } from '@luckylillia-dev/plugin-sdk'
import { DatabaseSync } from 'node:sqlite'
import { join } from 'node:path'
import { createHash, randomUUID } from 'node:crypto'
import { BotPanel } from './panel.js'
import { listenReverse, Connection, discoveryKey, discoverMcsm, prepareTargets, type Settings, type Target, type Output, type MenuCard } from './connection.js'

import { readFileSync } from 'node:fs'
const version=JSON.parse(readFileSync(new URL('../package.json',import.meta.url),'utf8')).version
export const name = 'mcsqbot'
export const inject = ['bots', 'commands', 'webuiServer']
export interface Config { servers: Target[] }
export const Config: Schema<Config> = Schema.object({
  servers: Schema.array(Schema.object({
    enabled: Schema.boolean().default(true).description('启用配置'),
    reverse: Schema.boolean().default(false).description('反向桥接，LLBot 监听共用端口'),
    reconnect: Schema.boolean().default(true).description('桥接自动重连'),
    id: Schema.string().required().description('服务器 ID，与桥接端 server.id 一致'),
    name: Schema.string().required().description('显示名称'),
    sid: Schema.string().default('').description('官机填 AppID 或 qq:AppID，个人号填 ntqq:QQ号'),
    groups: Schema.array(Schema.string()).default([]).description('允许的群标识，官机填群 OpenID，个人号填群号'),
    mode: Schema.union(['bridge', 'rcon'] as const).default('bridge').description('连接方式'),
    url: Schema.string().default('ws://127.0.0.1:8778/v1').description('桥接地址'),
    secret: Schema.string().role('secret').default('').description('桥接专用密钥或 RCON 密码'),
    host: Schema.string().default('127.0.0.1').description('RCON 主机'),
    port: Schema.number().default(25575).description('RCON 端口'),
    log: Schema.string().default('').description('直连模式下本机 latest.log 路径，可留空'),
    registerOfficial: Schema.boolean().default(true).description('自动同步 QQ 官机群指令面板'),
    relay: Schema.boolean().default(false).description('启用双向聊天和主动通知，受平台权限限制'),
    launch: Schema.object({
      enabled: Schema.boolean().default(false).description('允许 LLBot 管理服务器进程'),
      method: Schema.union(['script','command','mcsm'] as const).default('script').description('启动方式'),
      startCommand: Schema.string().default('').description('启动命令名称，留空使用启动加配置名称'),
      script: Schema.string().default('').description('启动脚本路径，例如 D:/Minecraft/Survival/start.bat'),
      command: Schema.string().default('').description('直接启动命令，与 script 二选一'),
      workingDirectory: Schema.string().default('').description('直接命令的工作目录，可留空'),
      mcsm: Schema.object({
        panelUrl: Schema.string().default('').description('MCSManager 地址'),
        apiKey: Schema.string().role('secret').default('').description('MCSManager API Key'),
        daemonId: Schema.string().default('').description('MCSManager 节点 ID'),
        instanceUuid: Schema.string().default('').description('MCSManager 实例 UUID')
      }).default({panelUrl:'',apiKey:'',daemonId:'',instanceUuid:''}).description('MCSManager 实例')
    }).default({enabled:false,method:'script',startCommand:'',script:'',command:'',workingDirectory:'',mcsm:{panelUrl:'',apiKey:'',daemonId:'',instanceUuid:''}}).description('服务器启动管理')
  })).default([]).description('Minecraft 服务器')
})

const buttons = [
  ['刷新状态','/mc'], ['在线玩家','/mc list'], ['白名单查询','/mc 白名单查询'],
  ['切换服务器','/mc switch'], ['指令菜单','/mc help'], ['服务器列表','/mc servers']
]
function choices(s: Session, text: string, options: [string,string][]) {
  if (!s.bot.features.includes('message.button')) return [h.text(text)]
  const parts = [h.text(text)]
  for (let i = 0; i < Math.min(10,options.length); i += 2)
    parts.push(h('button-group',{},options.slice(i,i+2).map(([label,command]) =>
      h('button', {type:'input',text:command}, label))))
  return parts
}
const groupKey = (s: Session) => JSON.stringify([s.bot.sid, s.guildId, s.userId])
const textOf = (markup: string) => h.parse(markup).map(el =>
  el.type === 'text' ? String(el.attrs.content) : ({img:'[图片]',image:'[图片]',face:'[表情]',file:'[文件]'} as Record<string,string>)[el.type] ?? '[消息]').join('').trim()

export async function sendMenu(s:Session, card:MenuCard, prefix:string) {
  const rich = s.bot.platform==='qq' && s.bot.features.includes('message.markdown') && s.bot.features.includes('message.button')
  const buttons = card.buttons.slice(0,10).map(b => {
    // Keep menu commands in the plugin namespace, including custom game prefixes.
    if (/^\/mc (switch(?: [\w-]+)?|servers)$/.test(b.command)) return b
    if (!b.command.startsWith(prefix)) throw Error('菜单前缀不匹配')
    const command = '/mc '+b.command.slice(prefix.length)
    return {...b,command}
  })
  const fallback = [card.title,card.body,...buttons.map(b=>b.label+'  '+b.command)].join('\n')
  if (rich) {
    const parts=[h('markdown',{},h.text('**'+card.title+'**\n'+card.body))]
    for (let i=0;i<buttons.length;i+=2) parts.push(h('button-group',{},buttons.slice(i,i+2).map(b=>
      h('button',{type:'input',text:b.command,action:{type:2,data:b.command,enter:!b.fill,permission:{type:2}}},b.label))))
    try { await s.send(parts); return }
    catch { /* The account may advertise Markdown without permission to send a custom card. */ }
  }
  await s.send(h.text(fallback))
}

export function helpCard(s:Session, bridge:boolean) {
  const items:[string,string,boolean?][] = [
    ['在线玩家','/mc list'],['服务器状态','/mc'],['服务器列表','/mc servers'],['切换服务器','/mc switch']
  ]
  if (bridge) items.push(['绑定白名单','/mc 白名单绑定 ',true],['白名单查询','/mc 白名单查询'],
    ['解除绑定','/mc 白名单解绑 ',true],['关键词列表','/mc 关键词列表'],['快捷指令','/mc 指令预设列表'],['帮助图片','/mc 帮助图片'])
  const guide = '查询与切服\n/mc list · /mc players [页码] · /mc servers\n/mc switch <服务器 ID>' +
    (bridge ? '\n白名单与指令\n/mc 白名单绑定 <QQ号> <游戏ID>\n/mc 白名单查询 · /mc 白名单解绑 <游戏ID>\n/mc 指令 <预设名> · /mc 关键词列表 · /mc 帮助图片'
      : '\n直连支持在线查询和聊天')
  if (s.bot.platform!=='qq' || !s.bot.features.includes('message.markdown') || !s.bot.features.includes('message.button'))
    return [h.text('Minecraft 服务器助手\n'+guide)]
  const parts=[h('markdown',{},h.text('**Minecraft 服务器助手**\n'+guide+'\n再次发送 /mc help 刷新菜单'))]
  for(let i=0;i<items.length;i+=2) {
    parts.push(h('button-group',{},items.slice(i,i+2).map(([label,text,fill])=>
      h('button',{type:'input',text,action:{type:2,data:text,enter:!fill,permission:{type:2}}},label))))
  }
  return parts
}

function statusCard(link: Connection, s: Session) {
  const stat = link.status
  const lines = [link.target.name + ' · ' + link.state]
  if (stat) {
    lines.push(stat.fake == null ? '在线 ' + stat.online + '/' + stat.max :
      '真人 ' + (stat.online - stat.fake) + '　假人 ' + stat.fake)
    if (stat.tps != null) lines.push('TPS ' + stat.tps.toFixed(1) + '　MSPT ' + (stat.mspt?.toFixed(2) ?? '—') + ' ms')
  }
  const rich = s.bot.platform === 'qq' && s.bot.features.includes('message.markdown')
  const parts = [rich ? h('markdown', {}, h.text('**Minecraft 服务器状态**\n' + lines.join('\n'))) : h.text(lines.join('\n'))]
  const actions = stat?.officialPanel ? buttons.filter(([label]) =>
    label==='刷新状态' || label==='在线玩家' || label==='指令菜单' && stat.officialPanel?.some(i=>i.name===stat.helpName)) : buttons
  if (s.bot.platform === 'qq' && s.bot.features.includes('message.button')) {
    for (let i = 0; i < actions.length; i += 2)
      parts.push(h('button-group', {}, actions.slice(i,i+2).map(([label,text]) =>
        h('button',{type:'input',text,action:{type:2,data:text,enter:true,permission:{type:2}}},label))))
  } else parts.push(h.text('\n'+actions.map(([,text])=>text).join(' · ')))
  return parts
}

const compact=(s:string)=>s.replace(/\s+/g,'')
function startNames(t:Target) {
  const custom=compact(t.launch?.startCommand??'')
  if (!custom) return ['启动'+compact(t.name)]
  return custom.startsWith('启动')?[custom]:[custom,'启动'+custom]
}

export async function handleControl(available:Connection[],current:Connection,input:string,explicit:boolean,s:Session) {
  const text=compact(input).replace(/^\//,'')
  if (!text) return false
  const reply=async (message:string)=>{await s.send(h.text(message));return true}
  const names=available.filter(c=>startNames(c.target).includes(text))
  const stop=['关闭','关闭服务器','关服'].includes(text)
  const restart=['重启','重启服务器','重启生存'].includes(text)
  const start=['启动','启动服务器','开服'].includes(text)
  if(!names.length&&!stop&&!restart&&!start){
    if((explicit||s.stripped.atSelf)&&/^(启动|开服|重启|关闭|关服)/.test(text)){
      const hints=available.filter(c=>c.target.launch?.enabled).map(c=>startNames(c.target).at(-1))
      return reply(hints.length?'未匹配到快捷指令。可用启动指令：'+hints.join('、')+'。关闭或重启请用 /mc 关闭、/mc 重启。':'当前群没有启用快捷启动的服务器')
    }
    return false
  }
  if(!explicit&&!s.stripped.atSelf&&!names.length&&start) return false
  if(names.length&&(stop||restart)) return reply('启动指令与关闭或重启指令重名，请修改启动命令')
  if(names.length>1) return reply('启动指令重复，请在启动管理中为各服设置不同指令')
  const link=names[0]??current
  const t=link.target
  const action=names.length||start?'启动':stop?'关闭':'重启'
  if(!t.launch?.enabled) return reply(t.name+' · 未启用快捷启动、关闭和重启')
  if(!s.event.member?.roles?.some(r=>['admin','owner','管理员','群主'].includes(r.name??'')))
    return reply('仅群管理员或群主可以'+action+'服务器，当前未识别到管理权限')
  let result:string
  try {
    if(action==='启动') result=await link.launch()??'已提交启动请求，等待服务器连接'
    else {
      if(action==='关闭') await link.stopProcess()
      else await link.restartProcess()
      result='已提交'+action+'请求'+(action==='关闭'?'':'，等待服务器连接')
    }
  } catch(e) {
    result=action+'失败：'+(e instanceof Error?e.message:'请检查启动管理配置和插件日志')
  }
  return reply(t.name+' · '+result)
}

// Only game-side settings explicitly listed here can be copied between instances.
const sharedFields = [
  'relay.chat.gameToQq','relay.chat.qqToGame','relay.chat.requireBinding','relay.filters.ignorePatterns',
  'relay.events.achievements','relay.events.deaths','relay.events.playerJoin','relay.events.playerLeave',
  'relay.events.fakePlayerJoin','relay.events.fakePlayerLeave','relay.events.serverStart','relay.events.serverStop',
  'relay.events.botDisconnect','relay.players.joinCooldownSeconds','relay.players.leaveDelaySeconds',
  'relay.players.fakeDetection','relay.players.fakePrefix','relay.filters.deathIgnorePatterns',
  'commands.prefix','commands.requireMention','commands.registerOfficial',
  'commands.builtin.help.name','commands.builtin.list.name','commands.builtin.list.enabled','commands.builtin.help.enabled'
]
const whitelistFields = ['whitelist.enabled','whitelist.syncVanilla','whitelist.unbindOnGroupLeave',
  'whitelist.maxBindingsPerQq','commands.builtin.unbind.enabled','commands.builtin.queryBindings.enabled']

async function readRules(link:Connection) {
  const {document,revision}=await link.manage('keywords.read',{}) as {
    document:{rules:{keyword:string,match:string,reply:string}[],adminOnly:boolean,allowGroupAdd:boolean}, revision:string
  }
  if(!revision || !Array.isArray(document.rules)) throw new Error('关键词规则读取失败')
  return {revision, rules:document.rules.map(({keyword,match,reply})=>({keyword,match,reply})),
    adminOnly:document.adminOnly,allowGroupAdd:document.allowGroupAdd}
}

export async function syncInstances(links:Connection[], body:{
  source:string, targets:string[], whitelist:boolean, keywords:boolean, revisions?:Record<string,string>
}) {
  const source=links.find(c=>c.target.id===body.source && c.target.mode==='bridge')
  const settings=source?.status?.settings
  if (!source || !settings || !source.status?.management) throw new Error('来源服离线或未授权配置管理')
  if (!Array.isArray(body.targets) || !body.targets.length || body.targets.length>links.length ||
      new Set(body.targets).size!==body.targets.length || body.targets.includes(body.source) ||
      typeof body.whitelist!=='boolean' || typeof body.keywords!=='boolean')
    throw new Error('请重新选择目标服和同步范围')
  const fields=[...sharedFields,...(body.whitelist?whitelistFields:[]),...(body.keywords?['keywords.enabled']:[])]
  const incoming=body.keywords ? await readRules(source) : undefined
  const results=await Promise.all(body.targets.map(async id=>{
    const dest=links.find(c=>c.target.id===id && c.target.mode==='bridge')
    const base=dest?.status?.settings
    let partial=''
    try {
      if(!dest || !base || !dest.status?.management) throw new Error('目标服离线或未授权配置管理')
      const changes:Settings={}
      for(const field of fields) {
        if(!Object.hasOwn(settings,field) || !Object.hasOwn(base,field)) throw new Error('两端配置项不兼容，请检查 Mod 版本')
        if(JSON.stringify(settings[field])!==JSON.stringify(base[field])) changes[field]=settings[field]
      }
      const current=incoming ? await readRules(dest) : undefined
      const replace=!!incoming && JSON.stringify(current?.rules)!==JSON.stringify(incoming.rules)
      const revision=createHash('sha256').update(JSON.stringify([body.source,id,body.whitelist,base,changes,
        incoming?.revision,current?.revision])).digest('hex')
      if(body.revisions!==undefined) {
        if(body.revisions?.[id]!==revision) throw new Error('配置已变化，请重新预览')
        if(Object.keys(changes).length) {
          await dest.configure(base,changes)
          partial='功能设置已保存，'
        }
        if(replace && current && incoming) await dest.manage('keywords.save',{revision:current.revision,
          document:{rules:incoming.rules,adminOnly:current.adminOnly,allowGroupAdd:current.allowGroupAdd}})
      }
      return {id,revision,fields:Object.keys(changes),replace,oldCount:current?.rules.length,newCount:incoming?.rules.length}
    } catch(e) {return {id,error:partial+(e instanceof Error?e.message:'请求失败')}}
  }))
  return results
}

export function apply(ctx: Context, config: Config) {
  const entries = prepareTargets(config.servers)
  let disposed = false
  let db: DatabaseSync | undefined
  const log = ctx.logger('mcsqbot')
  const history: string[] = []
  const report = (line: string) => {
    history.unshift(new Date().toISOString() + ' ' + line)
    history.length = Math.min(50, history.length)
    log.warn(line)
  }
  const storage = ctx.storage.dir().then(dir => {
    if (disposed) return
    db = new DatabaseSync(join(dir, 'routes.sqlite'))
    db.exec('CREATE TABLE IF NOT EXISTS routes (member TEXT PRIMARY KEY, server TEXT NOT NULL)')
  }).catch(() => report('无法打开路由数据库，当前选择只在本次运行有效'))
  const selected = new Map<string, string>()
  const pending = new Map<string, {session:Session, server:string, expires:number}>()
  const issued = new Map<string,{hash:string,expires:number}>()
  const codeHash = (code:string) => createHash('sha256').update(code).digest('hex')
  const delivered = new Set<string>()
  const prune = setInterval(() => {
    for (const [key,item] of issued) if (item.expires <= Date.now()) issued.delete(key)
    for (const [id, item] of pending) if (item.expires < Date.now()) pending.delete(id)
  }, 15000)
  const output = async (t: Target, data: Output) => {
    if (disposed) return
    if (data.type === 'reply' || data.type === 'image' || data.type === 'menu') {
      const item = data.id && pending.get(data.id)
      if (!item || item.expires < Date.now() || item.server !== t.id || item.session.guildId !== data.group) return
      if (data.type === 'menu' && data.card && item.session.bot.platform==='qq') {
        const link = links.find(c=>c.target.id===item.server)
        if (link) await sendMenu(item.session,data.card,link.prefix)
      } else if (data.type === 'image' && data.png) await item.session.send(h.image(Buffer.from(data.png, 'base64'), 'image/png'))
      else if (data.text) await item.session.send(h.text(data.text))
      return
    }
    const bot = ctx.bots.get(t.sid)
    if (!t.relay || !bot || !bot.features.includes('message.proactive') || !data.text) return
    for (const group of t.groups) {
      if (!data.groups?.includes(group)) continue
      const key = JSON.stringify([t.sid, group, data.id])
      if (data.id && delivered.has(key)) continue
      if (data.id) delivered.add(key)
      if (delivered.size > 4096) delivered.delete(delivered.values().next().value!)
      await bot.sendMessage(group, h.text(data.text))
    }
  }
  const rows = entries.map(({target, errors}) => ({
    target, errors, link: errors.length || target.enabled === false ? undefined : new Connection(target,
      data => output(target, data), line => report(target.id + ' · ' + line))
  }))
  const links = rows.flatMap(row => row.link ? [row.link] : [])
  const stopListeners=listenReverse(links,report)
  const panels=new Map<string,BotPanel>()
  for (const {target:{sid}} of rows) if (sid.startsWith('qq:') && !panels.has(sid))
    panels.set(sid,new BotPanel(rows.filter(r=>r.target.sid===sid),()=>ctx.bots.get(sid)))
  const syncTimer=setInterval(()=>{ for (const panel of panels.values()) void panel.poll() }, 4000)
  ctx.effect(() => () => {
    clearInterval(syncTimer)
    for (const panel of panels.values()) panel.close()
    disposed = true
    clearInterval(prune)
    links.forEach(c => c.close())
    stopListeners()
    pending.clear()
    db?.close()
  })

  const matches = (s: Session) => !s.guildId || s.isDirect || !s.userId || s.userId === s.selfId
    || s.channelId !== s.guildId ? [] : links.filter(c => c.target.sid === s.bot.sid && c.target.groups.includes(s.guildId!))
  async function route(s: Session, input: string, explicit: boolean) {
    const available = matches(s)
    if (!available.length) return false
    await storage
    if (disposed) return false
    const key = groupKey(s)
    const choice = selected.get(key) ?? db?.prepare('SELECT server FROM routes WHERE member=?').get(key)?.server
    let link = available.find(c => c.target.id === choice) ?? available[0]
    const say = (text: string) => s.send(h.text(text))
    const [cmd, ...args] = input.trim().split(/\s+/)
    const binding = explicit ? cmd : cmd.startsWith(link.prefix) ? cmd.slice(link.prefix.length) : ''
    if (binding === '绑定群' || binding === '绑定群管理') {
      const kind = binding==='绑定群' ? 'group' : 'admin'
      const bridges = available.filter(c=>c.target.mode==='bridge')
      const usage = '请指定服务器 ID，例如 /mc '+binding+' '+(bridges[0]?.target.id??'server-1')+' '+(kind==='group'?'群号':'QQ号')+' 绑定码'
      if (args.length!==2 && args.length!==3) { await say('用法：'+usage); return true }
      const requested = args.length===3 ? args.shift() : undefined
      const hash = codeHash(args[1])
      const matchesCode = bridges.filter(c=>{
        const record=issued.get(c.target.id+':'+kind)
        return record && record.expires>Date.now() && record.hash===hash
      })
      const target=requested ? bridges.find(c=>c.target.id===requested)
        : matchesCode.length===1 ? matchesCode[0] : bridges.length===1 ? bridges[0]
        : bridges.find(c=>c.target.id===choice)
      if (!target || (matchesCode.length && !matchesCode.includes(target))) {
        await say('请核对绑定码对应的服务器 ID 和本群授权。用法：'+usage)
        return true
      }
      link=target
      input=(explicit?'':link.prefix)+binding+' '+args.join(' ')
    } else if (await handleControl(available,link,input,explicit,s)) return true
    const t = link.target
    const official = s.bot.platform==='qq'
    const menus = official && Array.isArray(link.status?.officialPanel)
    const raw = !explicit && cmd.startsWith('/') ? cmd.slice(1) : ''
    if (raw && official && panels.get(t.sid)?.conflict(raw)) return false
    if (raw && menus && link.prefix==='/') {
      const st = link.status!
      const known = [st.helpName,st.listName,st.queryName,st.unbindName,'白名单帮助','白名单绑定','绑定群','绑定群管理',
        '关键词列表','关键词添加','关键词删除','指令','指令执行','指令预设列表','指令预设添加','指令预设删除','确认操作']
      if (!known.some(n=>n?.toLowerCase()===raw.toLowerCase())) return false
    }
    if (official && t.mode==='rcon' && (raw==='help' || explicit && cmd==='help')) {
      await sendMenu(s,{title:t.name,body:'直连服务器 · 在线查询与聊天',buttons:[
        {label:'在线玩家',command:'/list',fill:false},
        ...(available.length>1?[{label:'切换服务器',command:'/mc switch',fill:false}]:[])
      ]},'/')
      return true
    }
    if (official && t.mode==='rcon' && (raw==='list' || explicit && cmd==='list')) {
      await link.refresh()
      const stat=link.status
      if (!stat) await say(t.name+' · '+link.state)
      else await sendMenu(s,{title:t.name,body:'在线 '+stat.online+'/'+stat.max+'\n'+
        (stat.players?.map(player=>player.name).join('、')||'暂无玩家'),buttons:[
          {label:'刷新状态',command:'/list',fill:false},
          ...(available.length>1?[{label:'切换服务器',command:'/mc switch',fill:false}]:[]),
          {label:'返回帮助',command:'/help',fill:false}
        ]},'/')
      return true
    }
    if (explicit && ['', 'status', '状态'].includes(cmd)) {
      await link.refresh()
      if (link.status?.groups && !link.status.groups.includes(s.guildId!)) await say('当前群尚未在游戏端绑定')
      else if (link.status?.listEnabled === false) await say('在线玩家查询已关闭')
      else if (link.status?.requireMention && !s.stripped.atSelf) await say('请 @机器人 后查询')
      else if (link.status?.adminOnly) await say('本服限制状态查询，请使用 /mc list 验证管理员权限')
      else await s.send(statusCard(link, s))
      return true
    }
    if (explicit && ['servers','switch','服务器列表','切换服务器'].includes(cmd)) {
      const next = available.find(c => c.target.id === args[0])
      if (next && ['switch','切换服务器'].includes(cmd)) {
        selected.set(key, next.target.id)
        db?.prepare('INSERT OR REPLACE INTO routes VALUES (?,?)').run(key,next.target.id)
        await say('已切换到 ' + next.target.name)
      } else if (menus || official && t.mode==='rcon') {
        await sendMenu(s,{title:'选择服务器',body:available.map(c=>
          (link===c?'✓ ':'')+c.target.name+' · '+c.state+' · '+c.target.id).join('\n')+'\n/mc switch <服务器 ID>',
          buttons:available.slice(0,10).map(c=>({label:c.target.name,command:'/mc switch '+c.target.id,fill:false}))},link.prefix)
      } else await s.send(choices(s, available.map(c =>
        (link === c ? '✓ ' : '') + c.target.id + ' · ' + c.target.name + ' · ' + c.state).join('\n')
        + '\n/mc switch <服务器 ID>',available.map(c => [c.target.name,'/mc switch ' + c.target.id])))
      return true
    }
    if (!menus && ((explicit && cmd === 'help') || (!explicit && input===link.prefix+'help' && official))) {
      await s.send(helpCard(s,t.mode==='bridge'))
      return true
    }
    const command = explicit || input.startsWith(link.prefix)
    const keywordsOnly = !command && !t.relay
    if (keywordsOnly && !link.status?.keywordsEnabled) return false
    if (!link.status) {
      if (command) await say(t.name + ' · ' + link.state)
      return command
    }
    const enrollment = input.startsWith((explicit ? '' : link.prefix) + '绑定群 ')
    if (link.status.groups && !link.status.groups.includes(s.guildId!) && !enrollment) {
      if (command) await say('当前群尚未在游戏端绑定')
      return command
    }
    if (explicit && (cmd === 'players' || cmd === '玩家分页')) {
      if (link.status.listEnabled === false) {
        await say('在线玩家查询已关闭')
        return true
      }
      if (link.status.adminOnly || (link.status.requireMention && !s.stripped.atSelf)) {
        await say('请 @机器人 并使用 /mc list 验证查询权限')
        return true
      }
      const players = link.status.players ?? []
      const pages = Math.max(1,Math.ceil(players.length / 10))
      const page = Number(args[0] ?? 1)
      if (!Number.isInteger(page) || page < 1 || page > pages) {
        await say('页码范围 1–' + pages)
        return true
      }
      const options: [string,string][] = []
      if (page > 1) options.push(['上一页','/mc players ' + (page-1)])
      if (page < pages) options.push(['下一页','/mc players ' + (page+1)])
      const names = players.slice((page-1)*10,page*10).map(p => p.name + (p.fake ? ' · 假人' : ''))
      await s.send(choices(s,t.name + '　' + page + '/' + pages + '\n' +
        (names.join('\n') || '暂无玩家') + (pages>1?'\n/mc players <页码>':''),options))
      return true
    }
    if (t.mode === 'rcon') {
      if (command) {
        if (['list','/list','在线玩家'].includes(cmd)) await say('在线 ' + link.status.online + ' 人\n' +
          (link.status.players?.map(p => p.name).join('、') || '暂无玩家'))
        else if (explicit) await say('直连仅支持状态、在线查询和聊天。')
        else return false
      } else {
        try { await link.chat(s.event.user?.name || s.userId!, input) }
        catch { report(t.id + ' · RCON 聊天发送失败') }
      }
      return command
    }
    const action = menus && explicit && cmd==='help' ? (link.status.helpName || 'help')+input.slice(cmd.length)
      : menus && explicit && cmd==='list' ? (link.status.listName || 'list')+input.slice(cmd.length)
      : input === '帮助图片' ? link.status.helpName || 'help'
      : ['在线玩家','list'].includes(input) ? link.status.listName || 'list'
      : input === '白名单查询' ? link.status.queryName || input : input
    const routed = action.startsWith('白名单解绑 ') ? (link.status.unbindName || '白名单解绑')+action.slice('白名单解绑'.length) : action
    const text = explicit ? link.prefix + routed : input
    if (text.length > 4096 || !text.trim()) return false
    const id = createHash('sha256').update(JSON.stringify([key,s.messageId || randomUUID()])).digest('hex')
    if (pending.has(id)) return command
    if (pending.size >= 2048) pending.delete(pending.keys().next().value!)
    pending.set(id,{session:s,server:t.id,expires:Date.now()+120000})
    if (!link.send({type:'message', id, group:s.guildId, sender:s.userId,
      nickname:(s.event.member?.nick || s.event.user?.name || s.userId!).trim().slice(0,80) || '群成员',
      text, keywordsOnly, commandsOnly:explicit || !t.relay, mentioned:s.stripped.atSelf,
      officialMenu:menus && command && !(explicit && input==='帮助图片'), multiServer:available.length>1})) {
      pending.delete(id)
      if (command) await say('桥接连接不可用')
    }
    return command
  }
  ctx.command('mc [action:text]','Minecraft 服务器状态与管理').action(async ({session,next}, action = '') => {
    if (!await route(session, textOf(action), true)) await next()
  })
  ctx.on('bot/message', async (s, next) => {
    const text = textOf(s.stripped.content)
    if (!text || /^\/?mc(?:\s|$)/i.test(text) || !await route(s, text, false)) await next()
  })
  ctx.on('bot/event', s => {
    if (s.type !== 'guild-member-removed') return
    const user = s.event.member?.user?.id ?? s.event.user?.id
    if (!user || user === s.selfId) return
    for (const link of links) if (link.target.sid === s.bot.sid && link.target.groups.includes(s.guildId ?? ''))
      link.send({type:'leave',id:randomUUID(),group:s.guildId,sender:user})
  })
  ctx.webuiServer.route('/api/mcsqbot', {async fetch(request) {
    const path = new URL(request.url).pathname
    if (request.method==='POST' && path.endsWith('/mcsm-discover')) {
      if (request.headers.get('content-type')?.split(';')[0]!=='application/json') return new Response(null,{status:415})
      const body = await request.json() as {server?:unknown,panelUrl?:unknown,apiKey?:unknown}
      try {
        if (typeof body.panelUrl !== 'string' || typeof body.apiKey !== 'string') throw new Error('请填写 MCSManager 地址和 API Key')
        return Response.json({success:true,data:await discoverMcsm(body.panelUrl,discoveryKey(config.servers,body.server,body.panelUrl,body.apiKey))},{headers:{'Cache-Control':'no-store'}})
      } catch (e) { return Response.json({success:false,message:e instanceof Error?e.message:'MCSManager 请求失败'}) }
    }
    if (request.method==='POST' && path.endsWith('/sync-instances')) {
      if (request.headers.get('content-type')?.split(';')[0]!=='application/json') return new Response(null,{status:415})
      try {
        const data=await syncInstances(links,await request.json())
        return Response.json({success:true,data},{headers:{'Cache-Control':'no-store'}})
      } catch(e) {return Response.json({success:false,message:e instanceof Error?e.message:'同步失败'})}
    }
    if (request.method==='POST' && path.endsWith('/sync-panel')) {
      if (request.headers.get('content-type')?.split(';')[0]!=='application/json') return new Response(null,{status:415})
      const body = await request.json()
      const row = rows.find(r=>r.target.id===body?.server)
      const panel = row && panels.get(row.target.sid)
      if (!panel) return Response.json({success:false,message:'仅支持官方机器人'})
      await panel.poll(true)
      return Response.json({success:true,data:panel.state})
    }
    if (request.method === 'POST' && (path.endsWith('/configure') || path.endsWith('/check') || path.endsWith('/manage'))) {
      if (request.headers.get('content-type')?.split(';')[0] !== 'application/json') return new Response(null,{status:415})
      const body = await request.json()
      const link = links.find(c => c.target.id === body?.server)
      if (!link) return Response.json({success:false,message:'请先启用并保存连接'})
      try {
        if (path.endsWith('/manage')) {
          if(typeof body.action!=='string'|| !/^(group\.(issue|cancel)|admin\.(issue|cancel|list|remove)|keywords\.(read|save|test))$/.test(body.action))
            return Response.json({success:false,message:'不支持该操作'})
          const data=await link.manage(body.action,body.params??{})
          const [kind,verb]=body.action.split('.')
          const key=link.target.id+':'+kind
          if (verb==='cancel') issued.delete(key)
          if (verb==='issue' && data && typeof data==='object' && 'code' in data && typeof data.code==='string'
              && 'ttl' in data && typeof data.ttl==='number')
            issued.set(key,{hash:codeHash(data.code),expires:Date.now()+data.ttl})
          return Response.json({success:true,data},{headers:{'Cache-Control':'no-store'}})
        }
        if (path.endsWith('/check')) await link.check()
        else {
          await link.configure(body.base,body.changes)
          history.unshift(new Date().toISOString() + ' ' + link.target.id + ' · 已保存游戏端配置')
          history.length = Math.min(history.length,50)
        }
        return Response.json({success:true,data:link.status ?? null})
      } catch (e) {
        return Response.json({success:false,message:e instanceof Error ? e.message : '请求失败'})
      }
    }
    if (new URL(request.url).pathname.endsWith('/bindings') && request.method === 'POST') {
      if (request.headers.get('content-type')?.split(';')[0] !== 'application/json') return new Response(null,{status:415})
      const body = await request.json()
      const link = links.find(c => c.target.id === body?.server)
      if (!link) return new Response(null,{status:404})
      try {
        const items = await link.bindings(body.remove)
        link.refresh().catch(() => report(link.target.id + ' · 白名单刷新失败'))
        return Response.json({success:true,data:items},{headers:{'Cache-Control':'no-store'}})
      } catch (e) {
        return Response.json({success:false,message:e instanceof Error ? e.message : '白名单请求失败'})
      }
    }
    if (request.method !== 'GET') return new Response(null, {status:405})
    const servers = rows.map(({target:t,errors,link}) => ({
      id:t.id, name:t.name, mode:t.mode, sid:t.sid, groups:t.groups, relay:t.relay, errors,
      state:t.enabled === false ? '已停用' : link?.state ?? '配置待完善', status:link?.status,
      panelState:panels.get(t.sid)?.state, botConnected: !!ctx.bots.get(t.sid)
    }))
    return Response.json({success:true,data:{servers,history,version}},{headers:{'Cache-Control':'no-store'}})
  }})
  links.forEach(link => link.start())
}
