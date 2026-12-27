import { internalOf, type Bot, type QQInternal } from '@luckylillia-dev/plugin-sdk'
import type { Connection, PanelItem, Target } from './connection.js'

const remark = 'mcsqbot:llbot:v1:group'
type Api = Pick<QQInternal,'getPanels'|'getPanel'|'createPanel'|'modifyPanel'|'deletePanel'>
type Row = {target:Target; errors:string[]; link?:Connection}
const key = (name:string) => name.replace(/^\/+/,'').toLowerCase()
const signature = (items:PanelItem[]) => JSON.stringify(items.map(i=>[i.type,key(i.name),i.desc,!!i.only_admin]))
const direct: PanelItem[] = [
  {type:'command',name:'help',desc:'查看机器人功能及帮助',only_admin:false},
  {type:'command',name:'list',desc:'查看在线玩家与服务器状态',only_admin:false}
]

export function desired(rows:Row[]) {
  const items = new Map<string,PanelItem>()
  const names = new Map<string,string>()
  for (const {target:t,link,errors} of rows) {
    if (t.enabled===false || t.registerOfficial===false) continue
    if (errors.length || !link?.status) return '等待所有连接就绪'
    const status = link.status
    if (t.mode==='bridge' && !Array.isArray(status.officialPanel)) return '请升级桥接端至 1.1.4'
    if (t.mode==='bridge' && !status.registerOfficial) continue
    for (const item of t.mode==='rcon' ? direct : status.officialPanel!) {
      if (item.type!=='command' || !/^[\p{L}\p{N}_-]{1,14}$/u.test(item.name) ||
          ![status.helpName,status.listName,'白名单帮助','指令'].includes(item.name) && t.mode!=='rcon')
        return '游戏端指令清单无效'
      const role = item.name===(status.helpName??'help') ? 'help' : item.name===(status.listName??'list') ? 'list' : item.name
      if (names.has(role) && names.get(role)!==key(item.name)) return '同一机器人请统一帮助和在线指令名'
      names.set(role,key(item.name))
      const previous = items.get(key(item.name))
      if (previous && previous.desc!==item.desc) return '多服指令名称冲突，请统一指令名'
      items.set(key(item.name), {...item, only_admin:item.only_admin && (previous?.only_admin ?? true)})
    }
  }
  if (items.size>4) return '多服主指令超过四项，请统一帮助和在线指令名'
  return [...items.values()]
}

// Never modify an unmarked panel or infer ownership from command names.
export async function syncPanel(api:Api, items:PanelItem[], active=()=>true) {
  let owned: {id:string; items:PanelItem[]} | undefined
  const foreign = new Set<string>()
  const cursors = new Set<string>()
  let cursor = ''
  do {
    if (cursors.has(cursor)) throw Error('分页重复')
    cursors.add(cursor)
    const page = await api.getPanels({scope:'group',limit:50,cursor})
    if (!Array.isArray(page.records) && page.is_end!==true) throw Error('面板列表不完整')
    for (const record of page.records ?? []) {
      const id = record.panel_id
      if (!id) throw Error('缺少面板 ID')
      const panel = record.panel?.items && record.panel.remark ? record.panel : (await api.getPanel(id)).panel
      if (!Array.isArray(panel?.items)) throw Error('面板详情不完整')
      if (panel.remark===remark) {
        if (owned || record.target_type==='specific') throw Error('面板归属不明确')
        owned={id,items:panel.items}
      } else {
        for (const entry of panel.items) if (entry.name) foreign.add(key(entry.name))
      }
    }
    cursor = page.is_end ? '' : page.next_cursor ?? ''
  } while (cursor)
  const wanted = items.filter(i=>!foreign.has(key(i.name)))
  const skipped = items.filter(i=>foreign.has(key(i.name))).map(i=>i.name)
  if (!active()) return {skipped, names:[]}
  const panel = {remark,items:wanted}
  let id = owned?.id
  if (!wanted.length) {
    if (id) await api.deletePanel(id)
  } else {
    if (!owned) id = (await api.createPanel({scope:'group',target_type:'all',panel})).panel_id
    else if (signature(owned.items)!==signature(wanted)) await api.modifyPanel(owned.id,{panel})
    if (!id) throw Error('缺少面板 ID')
    const check = (await api.getPanel(id)).panel
    if (check?.remark!==remark || !Array.isArray(check.items) || signature(check.items)!==signature(wanted))
      throw Error('面板回读不一致')
  }
  return {skipped,names:wanted.map(i=>i.name)}
}

export class BotPanel {
  state = '等待机器人就绪'
  private conflicts = new Set<string>()
  private last = ''
  private lastBot?: Bot
  private busy = false
  private again = 0
  private stopped = false
  constructor(private rows:Row[],private getBot:()=>Bot | undefined) {}
  close() { this.stopped=true }
  conflict(command:string) { return this.conflicts.has(key(command)) }
  async poll(force=false) {
    if (this.busy || this.stopped) return
    const bot = this.getBot()
    const items = desired(this.rows)
    if (typeof items==='string' || !bot || bot.status!==1) {
      this.last=''
      this.state=typeof items==='string'?items:'等待官方机器人上线'
      return
    }
    const api = internalOf(bot,'qq')
    if (!api?.getPanels || !api.getPanel) { this.state='当前协议未提供 QQ 面板接口'; return }
    const sig = signature(items)
    if (force) this.last=''
    if (bot===this.lastBot && sig===this.last) return
    if (Date.now()<this.again) { this.state='等待同步冷却'; return }
    this.busy=true
    this.state='同步中'
    try {
      const active = () => {
        const current = desired(this.rows)
        return !this.stopped && this.getBot()===bot && bot.status===1 && typeof current!=='string' && signature(current)===sig
      }
      const {names,skipped} = await syncPanel(api,items,active)
      if (!active()) { this.last=''; return }
      this.last=sig
      this.lastBot=bot
      this.conflicts=new Set(skipped.map(key))
      this.state=(names.length?'已同步 /'+names.join('、/'):'无已注册指令') +
        (skipped.length?' · 跳过同名 /'+skipped.join('、/'):'')
      this.again=Date.now()+6500
    } catch {
      this.last=''
      this.again=Date.now()+60000
      this.state='同步失败，稍后重试。请检查面板权限、配额与其他插件设置'
    } finally { this.busy=false }
  }
}
