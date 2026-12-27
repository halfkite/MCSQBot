import { Rcon } from 'rcon-client'
import { statSync } from 'node:fs'
import { open, stat } from 'node:fs/promises'
import { WebSocketServer, type WebSocket as Peer } from 'ws'
import { createHmac, timingSafeEqual, randomUUID } from 'node:crypto'
import { StringDecoder } from 'node:string_decoder'
import { spawn, type ChildProcess } from 'node:child_process'
import { resolve, dirname, basename } from 'node:path'

export interface McsmSpec {panelUrl?: string, apiKey?: string, daemonId?: string, instanceUuid?: string}
export interface Target {
  id: string
  name: string
  sid: string
  groups: string[]
  mode: 'bridge' | 'rcon'
  url: string
  secret: string
  host: string
  port: number
  log: string
  enabled?: boolean
  reverse?: boolean
  reconnect?: boolean
  registerOfficial?: boolean
  relay: boolean
  launch?: {enabled?: boolean, method?: 'script'|'command'|'mcsm', startCommand?: string, script?: string, command?: string, workingDirectory?: string,
    mcsm?: McsmSpec}
}
export interface Binding { name: string, member: string, uuid: string }
export type Settings = Record<string, string | number | boolean | string[]>
export interface PanelItem {type:'command'; name:string; desc:string; only_admin:boolean}
export interface MenuCard {title:string; body:string; buttons:{label:string; command:string; fill:boolean}[]}
export interface Status {
  registerOfficial?: boolean
  officialPanel?: PanelItem[]
  settings?: Settings
  management?: boolean
  manageAdmins?: boolean
  keywordsEnabled?: boolean
  unbindName?: string
  manageConfig?: boolean
  prefix?: string
  manageWhitelist?: boolean
  online: number
  max: number
  fake?: number
  tps?: number
  mspt?: number
  players?: {name: string, fake?: boolean, todayMillis?: number}[]
  requireMention?: boolean
  adminOnly?: boolean
  helpName?: string
  listName?: string
  listEnabled?: boolean
  queryName?: string
  bindingCount?: number
  whitelist?: boolean
  groups?: string[]
}
export interface Output {
  type: 'game' | 'notice' | 'reply' | 'image' | 'menu'
  card?: MenuCard
  id?: string
  group?: string
  groups?: string[]
  text?: string
  png?: string
}

export function prepareTargets(targets: Target[]) {
  const counts = new Map<string, number>()
  const normalized = targets.map(t => {
    const id = t.id?.trim() ?? ''
    counts.set(id, (counts.get(id) ?? 0) + 1)
    const raw = t.sid?.trim() ?? ''
    // Unqualified digits are a QQ official AppID. Never route them to a personal NTQQ account.
    const sid = /^\d+$/.test(raw) ? 'qq:' + raw : raw
    const groups = [...new Set((t.groups ?? []).map(g => g.trim()))]
    return {...t, id, sid, groups}
  })
  return normalized.map(target => {
    const errors: string[] = []
    const { id, sid, groups, mode } = target
    if (!/^[\w-]{1,40}$/.test(id)) errors.push('服务器 ID 需为 1–40 位字母、数字、下划线或短横线')
    else if (counts.get(id)! > 1) errors.push('服务器 ID 重复，请分别设置唯一 ID')
    if (!/^[\w-]+:[^\s:]+$/.test(sid)) errors.push('请填写官机 AppID 或完整 SID，例如 qq:123456')
    if (!groups.length || groups.some(g => !g || g.startsWith('private:')))
      errors.push('请填写允许的群标识，官机使用群 OpenID')
    if (mode === 'bridge') {
      const url = URL.parse(target.url)
      if (!url || !['ws:', 'wss:'].includes(url.protocol) || url.pathname !== '/v1'
          || url.search || url.hash || url.username || url.password) errors.push('桥接地址示例为 ws://127.0.0.1:8778/v1')
      if (target.reverse && url && (url.protocol!=='ws:' || url.port==='0')) errors.push('反向监听请使用 ws://本机地址:端口/v1')
      if (!target.secret || target.secret.trim().length < 24 || target.secret.length > 512)
        errors.push('桥接密钥应为游戏端 bridge.secret，长度为 24–512 个字符')
    } else if (mode !== 'rcon' || !target.host || !Number.isInteger(target.port)
        || target.port < 1 || target.port > 65535 || !target.secret) errors.push('请检查 RCON 地址、端口和密码')
    return {target, errors}
  })
}

export function parseList(text: string): Status {
  const counts = text.match(/(\d+)\D+(\d+)/)
  if (!counts) throw new Error('无法解析 list')
  const names = text.split(/[:：]/).at(-1)!.split(/[,，]\s*/).map(s => s.trim()).filter(Boolean)
  return { online: Number(counts[1]), max: Number(counts[2]), players: names.map(name => ({ name })) }
}

// One listener per local endpoint. Authenticate both peers before sending any bridge data.
export function listenReverse(links:Connection[], report:(text:string)=>void) {
  const endpoints=new Map<string,Connection[]>()
  for(const link of links) {
    if(link.target.mode!=='bridge'||!link.target.reverse) continue
    const url=new URL(link.target.url)
    if(url.hostname==='localhost') url.hostname='127.0.0.1'
    const group=endpoints.get(url.href)??[]
    group.push(link)
    endpoints.set(url.href,group)
    link.state='等待游戏端反向连接'
  }
  const servers:WebSocketServer[]=[]
  for(const [address,group] of endpoints) {
    const url=new URL(address)
    const hub=new WebSocketServer({host:url.hostname.replace(/^\[|\]$/g,''),port:Number(url.port||80),
      path:'/v1',maxPayload:16*1024*1024,perMessageDeflate:false})
    servers.push(hub)
    hub.on('error',()=>{
      for(const link of group) link.state='反向监听失败，请检查本机地址和端口占用'
      report('反向桥接监听失败 · '+group.map(c=>c.target.id).join('、'))
    })
    hub.on('connection',socket=>{
      const challenge=randomUUID()
      const timeout=setTimeout(()=>socket.terminate(),5000)
      socket.once('close',()=>clearTimeout(timeout))
      socket.on('error',()=>socket.terminate())
      socket.once('message',(raw,binary)=>{
        try {
          if(binary || !Buffer.isBuffer(raw) || raw.length>1024) return socket.terminate()
          const {type,id,nonce,proof}=JSON.parse(raw.toString())
          const link=group.find(c=>c.target.id===id)
          if(type!=='reverse' || !link || typeof nonce!=='string'|| !/^[a-f0-9-]{36}$/.test(nonce)
              || typeof proof!=='string'|| !/^[a-f0-9]{64}$/.test(proof)) return socket.close(1008)
          const sign=(role:string)=>createHmac('sha256',link.target.secret)
            .update(['mcsqbot-v1',role,id,challenge,nonce].join(':')).digest()
          if(!timingSafeEqual(sign('mod'),Buffer.from(proof,'hex'))) return socket.close(1008)
          if(!link.accept(socket)) return socket.close(1008,'busy')
          clearTimeout(timeout)
          socket.send(JSON.stringify({type:'accepted',proof:sign('llbot').toString('hex')}))
        } catch { socket.terminate() }
      })
      socket.send(JSON.stringify({type:'challenge',challenge}))
    })
  }
  return ()=>{
    for(const hub of servers) {
      for(const client of hub.clients)client.terminate()
      hub.close()
    }
  }
}

export class Connection {
  status?: Status
  state = '连接中'
  prefix = '/'
  private ws?: WebSocket | Peer
  private closed = false
  private attempts = 0
  private retry?: NodeJS.Timeout
  private timer?: NodeJS.Timeout
  private tail?: NodeJS.Timeout
  private clients = new Set<Rcon>()
  private cursor?: {ino: number, offset: number}
  private decoder = new StringDecoder('utf8')
  private partial = ''
  private lastUpdate = 0
  private operations = new Map<string,(error?:string,result?:unknown)=>void>()
  private configuring = new Map<string,(error?:string)=>void>()
  private management = new Map<string, (items?: Binding[], error?: string) => void>()
  private waiters = new Set<() => void>()
  private process?: ChildProcess

  constructor(readonly target: Target, private output: (data: Output) => Promise<void>,
              private report: (error: string) => void) {}

  start() {
    if (this.target.mode === 'bridge') this.connect()
    else {
      void this.poll()
      if (this.target.log && this.target.relay) void this.readChat()
    }
  }

  accept(ws:Peer) {
    if (this.closed || !this.target.reverse || this.ws && this.ws.readyState!==WebSocket.CLOSED) return false
    this.attach(ws)
    return true
  }

  private connect() {
    if (this.closed) return
    if(this.target.reverse) return
    const ws = new WebSocket(this.target.url)
    ws.onopen = () => ws.send(JSON.stringify({ type: 'auth', secret: this.target.secret }))
    this.attach(ws)
  }

  private attach(ws: WebSocket | Peer) {
    this.ws = ws
    let authenticated = false
    this.lastUpdate = Date.now()
    ws.onmessage = (e:{data:unknown}) => {
      if (this.closed || this.ws !== ws) return
      try {
        if (typeof e.data !== 'string' || e.data.length > 16 * 1024 * 1024) throw new Error()
        const data = JSON.parse(e.data)
        if (data.type === 'ready' && data.version === 1) {
          if (data.id !== this.target.id) {
            this.state = '服务器 ID 不匹配，请改为 ' + String(data.id).slice(0,64)
            ws.close(4001)
            return
          }
          authenticated = true
          this.prefix = data.prefix || '/'
          ws.send(JSON.stringify({ type: 'status' }))
        } else if (!authenticated) {
          ws.close(4002)
        } else if (data.type === 'status') {
          this.lastUpdate = Date.now()
          this.attempts = 0
          this.status = data
          if (data.prefix) this.prefix = data.prefix
          for (const done of this.waiters) done()
          this.state = '在线'
        } else if (data.type === 'managed') {
          this.operations.get(data.id)?.(data.error,data.result)
        } else if (data.type === 'configured') {
          this.configuring.get(data.id)?.(data.error)
        } else if (data.type === 'bindings') {
          this.management.get(data.id)?.(data.items, data.error)
        } else if (['game', 'notice', 'reply', 'image', 'menu'].includes(data.type)) {
          void this.output(data).catch(() => this.report('QQ 发送失败，请检查账号权限及配额'))
        }
      } catch { this.report('桥接数据异常'); ws.close(4002) }
    }
    this.timer = setInterval(() => {
      if (Date.now() - this.lastUpdate > 30000) ws.close(4000)
      else if (ws.readyState === WebSocket.OPEN && this.status) ws.send(JSON.stringify({type:'status'}))
    }, 8000)
    ws.onerror = () => this.report('WebSocket 连接异常，请核对地址、端口和服务端状态，建议使用 8778')
    ws.onclose = (e:{code:number}) => {
      if(this.ws!==ws)return
      clearInterval(this.timer)
      this.status = undefined
      for (const finish of this.operations.values()) finish('连接已断开，请重新核对')
      for (const finish of this.configuring.values()) finish('连接已断开，请核对保存结果')
      if (this.closed) return
      if(this.target.reverse) {this.state='等待游戏端反向连接';return}
      if (e.code !== 4001) this.state = e.code === 1008 ? '鉴权失败或连接被占用，请核对 bridge.secret、端口和其他客户端' : '等待重连'
      if (this.target.reconnect === false) {
        if (this.state === '等待重连') this.state = '已断开'
        return
      }
      this.retry = setTimeout(() => this.connect(), Math.min(30000, 1000 * 2 ** this.attempts++))
    }
  }

  send(data: object) {
    if (this.ws?.readyState !== WebSocket.OPEN || !this.status) return false
    this.ws.send(JSON.stringify(data))
    return true
  }
  async manage(action:string, params:Record<string,unknown>) {
    if (!this.status?.management) throw new Error('请升级游戏端并授权配置管理')
    if (this.operations.size >= 16) throw new Error('当前请求过多，请稍后再试')
    const id=randomUUID()
    const frame={...params,type:'manage',id,action}
    if (Buffer.byteLength(JSON.stringify(frame))>1024*1024) throw new Error('管理请求过大')
    return new Promise<unknown>((resolve,reject)=>{
      const finish=(error?:string,result?:unknown)=>{
        clearTimeout(timer)
        this.operations.delete(id)
        if(error) reject(new Error(error))
        else resolve(result)
      }
      const timer=setTimeout(()=>finish('请求超时，请重新核对'),8000)
      this.operations.set(id,finish)
      if(!this.send(frame)) finish('桥接未连接')
    })
  }
  async configure(base: Settings, changes: Settings) {
    if (!this.status?.settings) throw new Error('请升级游戏端并授权配置管理')
    const id = randomUUID()
    if (Buffer.byteLength(JSON.stringify({id,type:'configure',base,changes})) > 65536)
      throw new Error('配置超过桥接帧大小，请减少条目')
    return new Promise<void>((resolve,reject) => {
      const finish = (error?:string) => {
        this.configuring.delete(id)
        clearTimeout(timer)
        if (error) reject(new Error(error))
        else resolve()
      }
      const timer = setTimeout(()=>finish('请求超时，请核对保存结果'),8000)
      this.configuring.set(id,finish)
      if (!this.send({type:'configure',id,base,changes})) finish('连接已断开')
    })
  }
  async check() {
    if (this.target.mode === 'rcon') {
      this.status = parseList(await this.request('list'))
      this.state = '在线'
    } else if (this.status) await this.refresh()
    else if (!this.ws || this.ws.readyState === WebSocket.CLOSED) {
      clearTimeout(this.retry)
      this.connect()
    }
  }
  async bindings(remove?: Binding) {
    if (!this.status?.whitelist || !this.status.manageWhitelist) throw new Error('游戏端未开放白名单管理')
    const id = randomUUID()
    return new Promise<Binding[]>((resolve,reject) => {
      const timer = setTimeout(() => this.management.get(id)?.(undefined,'请求超时，请重新查询'),5000)
      this.management.set(id, (items,error) => {
        this.management.delete(id)
        clearTimeout(timer)
        if (items) resolve(items)
        else reject(new Error(error ?? '连接已关闭'))
      })
      if (!this.send({type:remove?'unbind':'bindings',id,uuid:remove?.uuid,member:remove?.member}))
        this.management.get(id)?.()
    })
  }
  async refresh() {
    if (!this.status || !this.send({type:'status'})) return
    await new Promise<void>(resolve => {
      const finish = () => { clearTimeout(timer); this.waiters.delete(finish); resolve() }
      const timer = setTimeout(finish, 1800)
      this.waiters.add(finish)
    })
  }

  private async request(command: string) {
    if (this.closed) throw new Error('已卸载')
    const client = new Rcon({host:this.target.host, port:this.target.port, password:this.target.secret, timeout:4000})
    this.clients.add(client)
    client.on('error', () => this.report('RCON 连接异常'))
    const timeout = setTimeout(() => client.socket?.destroy(new Error('RCON timeout')), 8000)
    try {
      await client.connect()
      return await client.send(command)
    } finally {
      clearTimeout(timeout)
      client.socket?.destroy()
      this.clients.delete(client)
    }
  }
  private starting=false
  async launch() {
    const spec = this.target.launch
    if (!spec?.enabled) throw new Error('未配置服务器启动脚本或命令')
    if (spec.method === 'mcsm') {
      if(this.starting) return '正在处理启动请求，请勿重复操作'
      this.starting=true
      try {
        const instance=await instanceDetail(spec.mcsm)
        const name=instance.config?.nickname?.trim()||instance.instanceUuid.slice(-8)
        const label='MCSManager 实例「'+name+'」'
        if(instance.status===3) return label+'已在运行，无需重复启动'
        if(instance.status===2) return label+'正在启动，请稍候'
        if(instance.status===1) return label+'正在停止，请稍后再试'
        if(instance.status===-1) return label+'忙碌，请稍后再试'
        if(instance.status!==0) throw new Error(label+'状态未知，未发送启动请求')
        if(this.closed) throw new Error('插件已重载，请重新发送指令')
        await mcsmAction(spec.mcsm,'open')
        if(!this.status) this.state='等待服务器启动'
        return label+'已收到启动请求，请稍后查看服务器状态'
      } finally { this.starting=false }
    }
    if (this.process && this.process.exitCode === null) throw new Error('服务器启动进程已经运行')
    const script = spec.script?.trim() ?? ''
    const command = spec.command?.trim() ?? ''
    if (spec.method === 'command' && !command || spec.method !== 'command' && !script) throw new Error('请填写 launch.script 或 launch.command')
    const cwd = spec.method==='command'?resolve(spec.workingDirectory?.trim()||process.cwd()):dirname(resolve(script))
    if(spec.method!=='command') {
      let file
      try { file=statSync(resolve(script),{throwIfNoEntry:false}) }
      catch { throw new Error('启动脚本无法访问，请检查文件权限') }
      if(!file?.isFile()) throw new Error('启动脚本不存在或路径不是文件')
    }
    if (spec.method !== 'command') {
      const file = resolve(script)
      if (process.platform === 'win32') this.process = spawn('cmd.exe', ['/d', '/s', '/c', file], {cwd, windowsHide:true})
      else this.process = spawn(file, [], {cwd, detached:false})
    } else this.process = spawn(command, {cwd, shell:true, windowsHide:process.platform==='win32'})
    const child=this.process
    child.stdout?.resume()
    child.stderr?.resume()
    await new Promise<void>((resolve,reject)=>{
      child.once('spawn',resolve)
      child.once('error',e=>{
        if(this.process===child) this.process=undefined
        this.report(this.target.id+' · 启动失败：'+e.message.slice(0,160))
        reject(new Error('无法创建启动进程，请检查路径和运行权限'))
      })
    })
    child.once('exit', code => { if (code !== 0 && !this.closed) this.report(this.target.id + ' · 启动进程退出，代码 ' + String(code)) })
    this.state = '等待服务器启动'
  }
  async stopProcess() {
    if (this.target.launch?.method === 'mcsm') {
      await mcsmAction(this.target.launch.mcsm, 'stop')
      this.state = '正在关闭'
      return
    }
    if (!this.process || this.process.exitCode !== null) throw new Error('启动进程未运行')
    if(!this.process.kill()) throw new Error('发送关闭信号失败')
    this.state = '正在关闭'
  }
  async restartProcess() {
    if (this.target.launch?.method === 'mcsm') {
      await mcsmAction(this.target.launch.mcsm, 'restart')
      this.state = '等待服务器启动'
      return
    }
    if(this.process && this.process.exitCode===null) await this.stopProcess()
    await new Promise(resolve=>setTimeout(resolve,1500))
    if(this.closed) throw new Error('插件已重载，请重新发送指令')
    await this.launch()
  }

  async chat(nick: string, text: string) {
    const message = ('[QQ] ' + nick + '：' + text).replace(/[\p{Cc}§]/gu, ' ').slice(0, 400)
    await this.request('tellraw @a ' + JSON.stringify(message))
  }
  private async poll() {
    try {
      this.status = parseList(await this.request('list'))
      this.state = '在线'
    } catch {
      this.status = undefined
      this.state = 'RCON 不可用'
    }
    if (!this.closed) this.timer = setTimeout(() => void this.poll(), 10000)
  }
  private async readChat() {
    try {
      const file = await stat(this.target.log)
      if (!this.cursor || this.cursor.ino !== file.ino || this.cursor.offset > file.size
          || file.size - this.cursor.offset > 1024 * 1024) {
        this.cursor = {ino:file.ino, offset:file.size}
        this.decoder = new StringDecoder('utf8')
        this.partial = ''
      }
      const len = file.size - this.cursor.offset
      if (!len) return
      const log = await open(this.target.log, 'r')
      const bytes = Buffer.alloc(len)
      try {
        const {bytesRead} = await log.read(bytes, 0, len, this.cursor.offset)
        this.cursor.offset += bytesRead
        const lines = (this.partial + this.decoder.write(bytes.subarray(0, bytesRead))).split(/\r?\n/)
        this.partial = lines.pop()!.slice(-8192)
        for (const line of lines) {
          const match = line.match(/\[Server thread\/INFO\](?: \[[^\]]+\])?: (?:\[Not Secure\] )?<([\w]{1,16})> (.+)$/)
          if (match && !this.closed) await this.output({type:'game', id:randomUUID(), groups:this.target.groups,
            text:'[' + this.target.name + '] <' + match[1] + '> ' + match[2].slice(0,400)})
        }
      } finally { await log.close() }
    } catch { this.report('无法读取或转发游戏日志') }
    finally { if (!this.closed) this.tail = setTimeout(() => void this.readChat(), 1500) }
  }
  close() {
    this.closed = true
    for (const finish of this.operations.values()) finish('插件已卸载')
    for (const finish of this.configuring.values()) finish('插件已卸载')
    for (const cancel of this.management.values()) cancel()
    for (const done of this.waiters) done()
    clearTimeout(this.timer)
    clearTimeout(this.retry)
    clearTimeout(this.tail)
    this.ws?.close()
    this.process?.kill()
    for (const client of this.clients) client.socket?.destroy()
  }
}

export interface McsmInstance {instanceUuid: string, nickname?: string, status?: number, config?: {nickname?: string}}
export interface McsmNode {uuid: string, remarks?: string, available?: boolean, instances?: McsmInstance[]}

export function panelBase(value:string) {
  const url=URL.parse(value.trim())
  if (!url || !['http:','https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash)
    throw new Error('请填写完整的 HTTP(S) 面板地址和端口，不要包含账号、参数或锚点')
  return url.href.replace(/\/+$/, '')
}

export function discoveryKey(servers:Target[],server:unknown,panelUrl:string,entered:string) {
  const base=panelBase(panelUrl)
  if (entered.trim()) return entered.trim()
  const matches=servers.filter(t=>t.id===server)
  const saved=matches.length===1 ? matches[0].launch?.mcsm : undefined
  if (!saved?.apiKey) throw new Error('请填写 MCSManager API Key')
  if (!saved.panelUrl || panelBase(saved.panelUrl)!==base)
    throw new Error('面板地址已变更，请重新填写 API Key')
  return saved.apiKey
}

async function mcsmRequest<T>(panelUrl:string,apiKey:string,path:string,query:Record<string,string>={}) {
  if (!apiKey.trim()) throw new Error('请填写 MCSManager API Key')
  const url=new URL(panelBase(panelUrl)+path)
  url.search=new URLSearchParams({...query,apikey:apiKey.trim()}).toString()
  let response:Response
  try {
    response=await fetch(url,{redirect:'error',headers:{'X-Requested-With':'XMLHttpRequest','Content-Type':'application/json'},signal:AbortSignal.timeout(8000)})
  } catch (e) {
    throw new Error(e instanceof Error && e.name==='TimeoutError'?'MCSManager 请求超时':'无法连接 MCSManager，请核对面板地址、端口和重定向')
  }
  const body=await response.json().catch(()=>null) as {status?:number,data?:T}|null
  const code=response.ok?body?.status:response.status
  if (code===401 || code===403) throw new Error('MCSManager 拒绝访问（'+code+'），请核对 API Key 和账号权限')
  if (code===500) throw new Error(path==='/api/instance'?'面板查询实例失败（500），请检查节点连接和实例配置':'面板操作失败（500），请检查 MCSManager 实例日志')
  if (code!==200 || body?.data==null || body.data===false)
    throw new Error('MCSManager 请求失败（'+(typeof code==='number'?code:'响应格式异常')+'）')
  return body.data
}

export async function discoverMcsm(panelUrl:string,apiKey:string):Promise<McsmNode[]> {
  const nodes=await mcsmRequest<McsmNode[]>(panelUrl,apiKey,'/api/service/remote_services')
  if (!Array.isArray(nodes)) throw new Error('MCSManager 节点列表格式异常')
  // Never forward commands, environment variables or passwords from instance configs.
  const label=(v:unknown)=>typeof v==='string'?v.slice(0,160):''
  return nodes.map(n=>{
    if (!n || typeof n.uuid!=='string' || !n.uuid) throw new Error('节点缺少 UUID')
    return {uuid:n.uuid,remarks:label(n.remarks),available:n.available===true,
      instances:Array.isArray(n.instances)?n.instances.map(i=>{
        if (!i || typeof i.instanceUuid!=='string' || !i.instanceUuid) throw new Error('实例缺少 UUID')
        return {instanceUuid:i.instanceUuid,nickname:label(i.config?.nickname)||label(i.nickname),
          status:typeof i.status==='number'?i.status:undefined}
      }):[]}
  })
}

function requireInstance(spec:McsmSpec|undefined): asserts spec is Required<McsmSpec> {
  if (!spec?.panelUrl || !spec.apiKey || !spec.daemonId || !spec.instanceUuid)
    throw new Error('请先选择 MCSManager 节点和实例')
}

async function instanceDetail(spec:McsmSpec|undefined) {
  requireInstance(spec)
  const info=await mcsmRequest<McsmInstance>(spec.panelUrl,spec.apiKey,'/api/instance',
    {uuid:spec.instanceUuid,daemonId:spec.daemonId})
  if(info.instanceUuid!==spec.instanceUuid) throw new Error('面板返回的实例 ID 不匹配，未发送启动请求')
  return info
}

async function mcsmAction(spec:McsmSpec|undefined, action:'open'|'stop'|'restart') {
  requireInstance(spec)
  await mcsmRequest(spec.panelUrl, spec.apiKey, `/api/protected_instance/${action}`, {uuid:spec.instanceUuid,daemonId:spec.daemonId})
}
