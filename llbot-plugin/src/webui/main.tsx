import { useEffect, useState } from 'react'
import { usePluginConfig, useBots, type WebUIPlugin } from '@luckylillia-dev/plugin-sdk/webui'
import type { Binding, Status, Target, Settings, McsmNode } from '../connection.js'

interface Server {
  id: string
  name: string
  sid: string
  mode: 'rcon' | 'bridge'
  groups: string[]
  relay: boolean
  state: string
  status?: Status
  panelState?: string
  botConnected: boolean
  errors: string[]
}
type Dashboard = {version:string, servers: Server[], history: string[]}
const modules: Record<string,Record<string,string>> = {
  '绑定管理': {groups:'游戏端已绑定群 · 每行一个群标识'},
  '消息互通': {'relay.chat.gameToQq':'游戏 → QQ','relay.chat.qqToGame':'QQ → 游戏','relay.chat.requireBinding':'仅允许已绑定玩家发言',
    'relay.filters.ignorePatterns':'聊天过滤正则 · 每行一条'},
  '事件通知': {
    'relay.events.playerJoin':'玩家加入','relay.events.playerLeave':'玩家离开',
    'relay.players.joinCooldownSeconds':'加入冷却（秒）','relay.players.leaveDelaySeconds':'离开延迟（秒）',
    'relay.events.fakePlayerJoin':'假人加入','relay.events.fakePlayerLeave':'假人离开',
    'relay.players.fakeDetection':'假人识别','relay.players.fakePrefix':'假人名称前缀',
    'relay.events.achievements':'成就','relay.events.deaths':'死亡','relay.filters.deathIgnorePatterns':'死亡过滤正则 · 每行一条',
    'relay.events.serverStart':'服务器启动','relay.events.serverStop':'服务器关闭','relay.events.botDisconnect':'机器人断线'},
  '功能与指令': {'server.name':'游戏端显示名称','commands.prefix':'游戏端指令前缀','commands.requireMention':'要求 @机器人',
    'commands.adminOnly':'仅管理员','commands.builtin.list.enabled':'在线查询','commands.builtin.help.enabled':'帮助菜单与图片',
    'commands.registerOfficial':'游戏端允许注册官方指令','commands.builtin.help.name':'帮助指令名','commands.builtin.list.name':'在线指令名',
    'commands.builtin.unbind.enabled':'白名单解绑','commands.builtin.queryBindings.enabled':'白名单查询','commands.execution.presetsEnabled':'预设指令（需游戏端启用指令执行）'},
  '关键词回复': {'keywords.enabled':'启用关键词回复'},
  '白名单': {'whitelist.enabled':'启用白名单模块','whitelist.syncVanilla':'同步原版白名单',
    'whitelist.unbindOnGroupLeave':'退群解绑','whitelist.maxBindingsPerQq':'每人最多绑定数'}
}
const events = [['玩家通知',0,4],['假人通知',4,8],['游戏事件',8,11],['服务器事件',11,14]] as const
type Rule = {keyword:string,match:string,reply:string}
type Rules = {rules:Rule[],allowGroupAdd:boolean,adminOnly:boolean}
type Member = {id:string,qqNumber:string}
const blank = ():Target => ({id:'',name:'',sid:'',groups:[],url:'ws://127.0.0.1:8778/v1',mode:'bridge',
  secret:'',host:'127.0.0.1',port:25575,log:'',enabled:true,reconnect:true,relay:false,launch:{enabled:false,method:'script',startCommand:'',script:'',command:'',workingDirectory:'',mcsm:{panelUrl:'',apiKey:'',daemonId:'',instanceUuid:''}}})
const lines = (s:string) => [...new Set(s.split(/\r?\n/).map(v=>v.trim()).filter(Boolean))]
const css = `
.mcsq {max-width:1080px;margin:auto;padding:20px 14px;font:14px/1.65 system-ui,sans-serif;color:inherit}
.mcsq *{box-sizing:border-box}
.mcsq h2,.mcsq h3,.mcsq p{margin:0}
.mcsq .muted{opacity:.72;font-size:13px;overflow-wrap:anywhere}
.mcsq .top,.mcsq .row,.mcsq nav{display:flex;align-items:center;justify-content:space-between;gap:12px}
.mcsq nav{justify-content:flex-start;overflow:auto;margin:22px 0;border-bottom:1px solid #8c95aa44;gap:4px}
.mcsq button{cursor:pointer;font:inherit;color:inherit;white-space:nowrap;background:none;border:none;border-radius:9px;padding:8px 14px}
.mcsq button:hover,.mcsq button[aria-selected=true]{background:#8c95aa24}
.mcsq button[aria-selected=true]{font-weight:650;box-shadow:inset 0 -3px #8775de}
.mcsq .metrics{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));margin:18px 0}
.mcsq .metrics strong{display:block;font-size:26px;line-height:1.4;font-variant-numeric:tabular-nums}
.mcsq article{padding:16px 18px;border:1px solid #8c95aa44;border-radius:15px;margin:12px 0;overflow-wrap:anywhere;background:color-mix(in srgb,Canvas 75%,transparent)}
.mcsq .notice{padding:12px 14px;margin-top:12px;background:#eab30814;border-left:3px solid #d69b24;border-radius:6px}
.mcsq .notice button{font-weight:600;text-decoration:underline}
.mcsq .pill{display:inline-block;border-radius:20px;padding:3px 10px;background:#f59e0b20;color:#c17b00;white-space:nowrap;font-size:13px}
.mcsq .ok{color:#15955e;background:#10b9811c}
.mcsq .row+.row,.mcsq details{border-top:1px solid #8c95aa30;padding-top:11px;margin-top:11px}
.mcsq summary{cursor:pointer}
.mcsq .row span:last-child{text-align:right}
.mcsq progress{accent-color:#8775de;height:7px;width:100%}
.mcsq button.primary{background:#7052c5;color:white;font-weight:600;padding:9px 16px}
.mcsq button:disabled{opacity:.48;cursor:default}
.mcsq button.head{display:block;text-align:left;white-space:normal;width:100%;padding:8px}
.mcsq .title{font-weight:650;font-size:18px}
.mcsq .facts,.mcsq .actions,.mcsq .players{display:flex;align-items:center;flex-wrap:wrap;gap:8px 18px;margin-top:12px}
.mcsq .facts{font-variant-numeric:tabular-nums;font-weight:600}
.mcsq .players{gap:6px}
.mcsq .player{border-radius:6px;padding:3px 9px;background:#9782d51a;font-size:13px}
.mcsq .form{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,255px),1fr));gap:16px;margin:16px 0}
.mcsq label{display:flex;flex-direction:column;gap:6px;font-size:13px}
.mcsq label.toggle{flex-direction:row;align-items:center;font-size:14px}
.mcsq input:not([type=checkbox]),.mcsq textarea,.mcsq select{background:color-mix(in srgb,Canvas 55%,transparent);color:inherit;font:inherit;border:1px solid #8c95aa66;border-radius:9px;padding:9px 11px;width:100%;min-width:0}
.mcsq input[type=checkbox]{appearance:auto;accent-color:#7052c5;width:18px;height:18px}
.mcsq .danger{margin-left:auto;color:#d7465b}
.mcsq .actions{border-top:1px solid #8c95aa44;padding-top:14px}
.mcsq .panel{padding:4px 8px}
.mcsq .message{margin:10px 0;font-weight:600}
.mcsq .block{border-top:1px solid #8c95aa44;padding:16px 0 4px;margin-top:12px}
.mcsq .block h3{font-size:15px;font-weight:650}
.mcsq .code{overflow-wrap:anywhere;white-space:pre-wrap;padding:10px;background:#9682da14;border-radius:8px;margin:10px 0}
.mcsq .rule{padding:14px;margin:12px 0;background:#9782d50e;border-radius:12px;border:1px solid #8c95aa44}
.mcsq .rule .form{margin:8px 0}
.mcsq .rule button{padding:4px 9px}
.mcsq .metrics{gap:10px}
.mcsq .metrics>div,.mcsq .launch,.mcsq .offline{padding:14px 18px;border:1px solid #9286bd35;border-radius:14px;background:color-mix(in srgb,Canvas 62%,transparent)}
.mcsq .launch{display:grid;gap:14px;min-width:0}
.mcsq .launch .form,.mcsq .launch .row{margin:0}
.mcsq .launch .row{flex-wrap:wrap}
.mcsq .launch label,.mcsq .form>*{min-width:0}
.mcsq .launch h3{font-size:16px}
.mcsq .offline{opacity:.68;display:flex;justify-content:space-between;gap:8px}
.mcsq button.primary:hover{background:#5b3db1}
.mcsq :focus-visible{outline:2px solid #9782d5;outline-offset:2px}
.mcsq nav{flex-wrap:wrap;padding:4px 2px 10px;margin:16px 0}
.mcsq .actions button:not(.primary){border:1px solid #8c95aa55}
@media(max-width:620px){.mcsq .metrics{gap:5px}.mcsq .metrics>div{padding:8px;font-size:12px}.mcsq .launch{padding:12px}.mcsq nav{flex-wrap:nowrap}.mcsq .launch button.primary{width:100%}}
@media(max-width:520px){.mcsq{padding:12px 4px}.mcsq article{padding:12px}.mcsq .row{flex-wrap:wrap}.mcsq .metrics strong{font-size:21px}}
`

const plugin: WebUIPlugin = ctx => {
  ctx.style('mcsqbot', css, {scope:'plugin', when:'loaded'})
  function Whitelist({server}:{server:Server}) {
    const [items, setItems] = useState<Binding[]>([])
    const [busy,setBusy] = useState(false)
    const [note,setNote] = useState('')
    async function load(remove?: Binding) {
      if (remove && !window.confirm('解除 ' + remove.name + ' 的绑定并按服务器配置同步白名单？')) return
      setBusy(true)
      try {
        const response = await ctx.fetch('/api/mcsqbot/bindings',{method:'POST',
          headers:{'Content-Type':'application/json'},body:JSON.stringify({server:server.id,remove})})
        const result = await response.json()
        if (!result.success) throw new Error(result.message)
        setItems(result.data)
        setNote('本机器人共 ' + result.data.length + ' 条绑定')
      } catch (e) { setNote(e instanceof Error ? e.message : '查询失败') }
      finally { setBusy(false) }
    }
    return <details><summary>管理本服绑定</summary>
      <button disabled={busy} onClick={() => void load()}>查询绑定</button><span>{note}</span>
      {items.map(b => <div className="row" key={b.uuid}><span>{b.name} · {b.member}</span>
        <button disabled={busy} onClick={() => void load(b)}>解除绑定</button></div>)}</details>
  }
  async function manage<T>(server:string,action:string,params:object={}):Promise<T> {
    const response=await ctx.fetch('/api/mcsqbot/manage',{method:'POST',cache:'no-store',
      headers:{'Content-Type':'application/json'},body:JSON.stringify({server,action,params})})
    const body=await response.json()
    if(!body.success) throw new Error(body.message||'请求未完成')
    return body.data
  }
  function Codes({server,kind}:{server:string,kind:'group'|'admin'}) {
    const admin=kind==='admin'
    const name=admin?'管理员':'群'
    const [number,setNumber]=useState('')
    const [code,setCode]=useState('')
    const [expiry,setExpiry]=useState(0)
    const [now,setNow]=useState(Date.now())
    const [members,setMembers]=useState<Member[]>()
    const [busy,setBusy]=useState(false)
    const [note,setNote]=useState('')
    const remaining=Math.max(0,Math.ceil((expiry-now)/1000))
    const command=(admin?'/mc 绑定群管理 ':'/mc 绑定群 ')+server+' '+(number||(admin?'<QQ号>':'<群号>'))+' '
    useEffect(()=>{
      if (!code) return
      const timer=setInterval(()=>{
        const n=Date.now()
        setNow(n)
        if(n>=expiry) {setCode('');setNote('绑定码已过期')}
      },1000)
      return ()=>clearInterval(timer)
    },[code,expiry])
    async function run(action:string,member?:Member) {
      if(member&&!confirm('解除该管理员的权限？')) return
      setBusy(true);setNote('')
      try {
        if(action==='issue') {
          const start=Date.now()
          const result=await manage<{code:string,ttl:number}>(server,kind+'.issue')
          setCode(result.code);setNow(Date.now());setExpiry(start+result.ttl)
        } else if(action==='cancel') {
          await manage(server,kind+'.cancel');setCode('');setNote('已撤销')
        } else if(action==='copy') {
          await navigator.clipboard.writeText(command+code);setNote(number?'指令已复制':'已复制，请替换尖括号内的号码')
        } else setMembers(await manage<Member[]>(server,'admin.'+action,{member}))
      } catch(e) {setNote(e instanceof Error?e.message:'操作失败')}
      finally {setBusy(false)}
    }
    return <section className="block"><h3>{name}绑定</h3>
      <p className="muted">5 分钟内有效，仅用一次。再次生成会替换同类旧码。{admin?'仅向可信管理员提供。':''}</p>
      <div className="actions">
        <button className="primary" disabled={busy} onClick={()=>void run('issue')}>生成{name}绑定码</button>
        <button disabled={busy} onClick={()=>void run('cancel')}>撤销绑定码</button>
        {admin&&<button disabled={busy} onClick={()=>void run('list')}>查看管理员</button>}
      </div>
       {code&&remaining>0&&<><label>{admin?'管理员 QQ 号':'群号'}（可选）<input inputMode="numeric" value={number}
        onChange={e=>setNumber(e.target.value.replace(/[^0-9]/g,'').slice(0,20))}/></label><pre className="code">{command+code}</pre>
        <span>剩余 {Math.floor(remaining/60)}:{String(remaining%60).padStart(2,'0')}</span>
        <button disabled={busy} onClick={()=>void run('copy')}>复制指令</button></>}
      {members?.length===0&&<p>暂无管理员</p>}
      {members?.map(m=><div key={m.id} className="row">{m.qqNumber||m.id}
        <button className="danger" disabled={busy} onClick={()=>void run('remove',m)}>解除管理员</button></div>)}
      <p role="status">{note}</p>
    </section>
  }
  function Keywords({server,mark}:{server:string,mark:(value:boolean)=>void}) {
    const [doc,setDoc]=useState<Rules>()
    const [revision,setRevision]=useState('')
    const [sample,setSample]=useState('')
    const [busy,setBusy]=useState(false)
    const [note,setNote]=useState('')
    const [dirty,setDirty]=useState(false)
    function change(next:Rules) {setDoc(next);setDirty(true);mark(true);setNote('')}
    async function run(action:'read'|'save'|'test') {
      if(action==='read'&&dirty&&!confirm('放弃关键词草稿并重新读取？')) return
      setBusy(true);setNote('')
      try {
        if(action==='test') {
          const result=await manage<{reply:string}>(server,'keywords.test',{document:doc,text:sample})
          setNote(result.reply?'匹配结果\n'+result.reply:'没有匹配的规则')
        } else {
          const result=await manage<{document:Rules,revision:string}>(server,'keywords.'+action,
            action==='read'?{}:{document:doc,revision})
          setDoc(result.document);setRevision(result.revision);setDirty(false);mark(false)
          if(action==='save') setNote('规则已保存')
        }
      } catch(e) {setNote(e instanceof Error?e.message:'请求失败')}
      finally {setBusy(false)}
    }
    useEffect(()=>{void run('read')},[server])
    function update(i:number,patch:Partial<Rule>) {
      if(doc) change({...doc,rules:doc.rules.map((r,j)=>i===j?{...r,...patch}:r)})
    }
    function move(i:number,step:number) {
      if(!doc) return
      const rules=[...doc.rules]
      const [rule]=rules.splice(i,1)
      if(step) rules.splice(i+step,0,rule)
      change({...doc,rules})
    }
    return <fieldset disabled={busy} style={{border:0,minWidth:0,margin:0,padding:0}}>
      <div className="row"><h3>关键词规则 · {doc?.rules.length??0} / 200</h3>
        <button onClick={()=>void run('read')}>重新读取</button></div>
      <p className="muted">按顺序回复第一条匹配结果。规则与下方游戏端总开关分别保存。</p>
      {doc&&<>
        <div className="form">
          <label className="toggle"><input type="checkbox" checked={doc.allowGroupAdd}
            onChange={e=>change({...doc,allowGroupAdd:e.target.checked})}/>允许群内添加和删除</label>
          <label className="toggle"><input type="checkbox" checked={doc.adminOnly}
            onChange={e=>change({...doc,adminOnly:e.target.checked})}/>群内仅管理员可修改</label>
        </div>
        {doc.rules.map((r,i)=><div className="rule" key={i}>
          <div className="row"><strong>规则 {i+1}</strong><span>
            <button disabled={!i} onClick={()=>move(i,-1)}>上移</button>
            <button disabled={i===doc.rules.length-1} onClick={()=>move(i,1)}>下移</button>
            <button className="danger" onClick={()=>move(i,0)}>删除</button></span></div>
          <div className="form"><label>关键词<input maxLength={80} value={r.keyword} onChange={e=>update(i,{keyword:e.target.value})}/></label>
            <label>匹配方式<select value={r.match} onChange={e=>update(i,{match:e.target.value})}>
              <option value="contains">包含</option><option value="exact">完全匹配</option><option value="regex">正则表达式</option>
            </select></label></div>
          <label>回复内容<textarea maxLength={400} rows={2} value={r.reply} onChange={e=>update(i,{reply:e.target.value})}/></label>
        </div>)}
        <div className="actions"><button disabled={doc.rules.length>=200} onClick={()=>change({...doc,
          rules:[...doc.rules,{keyword:'',match:'contains',reply:''}]})}>＋ 添加规则</button>
          <button className="primary" disabled={!dirty} onClick={()=>void run('save')}>保存规则</button></div>
        <div className="form"><label>匹配测试 · 不发消息<input maxLength={400} value={sample} onChange={e=>setSample(e.target.value)}/></label>
          <button disabled={!sample.trim()} onClick={()=>void run('test')}>测试当前规则</button></div>
      </>}
      {note&&<pre className="code" role="status">{note}</pre>}
    </fieldset>
  }
  type SyncRow={id:string,revision?:string,error?:string,fields?:string[],replace?:boolean,oldCount?:number,newCount?:number}
  function SyncPanel({source,servers,lock,refresh}:{source:Server,servers:Server[],lock:(b:boolean)=>void,refresh:()=>void}) {
    const [ids,setIds]=useState<string[]>([])
    const [whitelist,setWhitelist]=useState(false)
    const [keywords,setKeywords]=useState(false)
    const [preview,setPreview]=useState<SyncRow[]>()
    const [done,setDone]=useState(false)
    const [note,setNote]=useState('')
    const targets=servers.filter(t=>t.mode==='bridge'&&t.id!==source.id)
    const labels=Object.assign({},...Object.values(modules))
    function reset(){setPreview(undefined);setDone(false);setNote('')}
    async function run(apply:boolean){
      lock(true);setNote(apply?'正在同步…':'正在读取配置…')
      try{
        const revisions=apply?Object.fromEntries(preview!.map(r=>[r.id,r.revision])):undefined
        const response=await ctx.fetch('/api/mcsqbot/sync-instances',{method:'POST',cache:'no-store',
          headers:{'Content-Type':'application/json'},body:JSON.stringify({source:source.id,targets:ids,whitelist,keywords,revisions})})
        const result=await response.json()
        if(!result.success) throw new Error(result.message)
        setPreview(result.data);setDone(apply)
        setNote(apply?'同步结束，请查看各服结果。':'请确认下列变更后再写入目标服。')
      }catch(e){setPreview(undefined);setNote(e instanceof Error?e.message:'请求失败，请重新预览')}
      finally{lock(false);if(apply)refresh()}
    }
    return <section className="block">
      <h3>从 {source.name}（{source.id}）同步到其他服</h3>
      <p>复制消息互通、事件通知和普通指令。保留各服身份、密钥、连接、启动、群、管理员和权限设置。</p>
      <div className="form">{targets.map(t=>{
        const ready=t.status?.management&&t.status.settings
        return <label className="toggle" key={t.id}><input type="checkbox" checked={ids.includes(t.id)}
          disabled={!ready&&!ids.includes(t.id)} onChange={e=>{reset();setIds(e.target.checked?[...ids,t.id]:ids.filter(id=>id!==t.id))}}/>
          {t.name} · {t.id}{!ready?'（离线或未授权）':''}</label>
      })}</div>
      {!targets.length&&<p className="notice">请先添加其他桥接服务器。</p>}
      <div className="form">
        <label className="toggle"><input type="checkbox" checked={whitelist} onChange={e=>{reset();setWhitelist(e.target.checked)}}/>白名单设置及查询、解绑开关（保留玩家绑定）</label>
        <label className="toggle"><input type="checkbox" checked={keywords} onChange={e=>{reset();setKeywords(e.target.checked)}}/>关键词回复开关及规则（替换目标规则，保留编辑权限）</label>
      </div>
      {preview?.map(r=><div className="notice" key={r.id}><strong>{r.id} · {r.error?'未完成':done?'已核对':'预览'}</strong>
        {r.error?<p>{r.error}</p>:<>
          <p>{r.fields?.length?(done?'已更新':'将更新')+r.fields.length+' 项 · '+r.fields.map(f=>labels[f]||f).join('、'):'功能设置一致'}</p>
          {keywords&&<p>关键词规则 {r.oldCount} → {r.newCount} 条{r.replace?(done?'（已替换）':'（将覆盖）'):'（一致）'}</p>}
        </>}</div>)}
      <p role="status">{note}</p>
      <div className="actions"><button className="primary" disabled={!ids.length} onClick={()=>void run(false)}>预览变更</button>
        {preview&&!done&&!preview.some(r=>r.error)&&preview.some(r=>r.replace||r.fields?.length)&&
          <button className="primary" onClick={()=>void run(true)}>确认同步到 {ids.length} 个实例</button>}</div>
    </section>
  }
  function DashboardPage() {
    const config = usePluginConfig<{servers:Target[]}>()
    const bots = useBots() ?? []
    const [data,setData] = useState<Dashboard>()
    const [failed,setFailed] = useState(false)
    const [open,setOpen] = useState(-1)
    const [tab,setTab] = useState('基础配置')
    const [draft,setDraft] = useState<Target>()
    const [groups,setGroups] = useState('')
    const [secret,setSecret] = useState('')
    const [base,setBase] = useState<Settings>()
    const [edits,setEdits] = useState<Record<string,string|boolean>>({})
    const [note,setNote] = useState('')
    const [busy,setBusy] = useState(false)
    const [mcsmNodes,setMcsmNodes] = useState<McsmNode[]>([])
    const [newKey,setNewKey]=useState('')
    const [search,setSearch]=useState('')
    const [mcsmNote,setMcsmNote]=useState('')
    const [mcsmBusy,setMcsmBusy] = useState(false)
    const [expanded,setExpanded] = useState<number>()
    const [tick,setTick] = useState(0)
    useEffect(() => {
      let active = true
      let timer: ReturnType<typeof setTimeout>
      async function update() {
        try {
          const result = await ctx.api<Dashboard>('/api/mcsqbot')
          if (active) { setData(result); setFailed(false) }
        } catch { if (active) setFailed(true) }
        finally { if (active) timer = setTimeout(update,5000) }
      }
      void update()
      return () => { active = false; clearTimeout(timer) }
    }, [tick])
    const list = config.value?.servers ?? []
    const adding = !!draft && open === list.length
    const targets = adding ? [...list,draft!] : list
    const [savedId,setSavedId]=useState('')
    useEffect(()=>{
      const saved=list[open]
      if(savedId && saved?.id===savedId){
        setDraft(saved);setGroups(saved.groups.join('\n'));setSavedId('')
      }
    },[config.value,savedId,open])
    const initial = list[open]
    const current = data?.servers[open]
    const dirty = draft && (adding || !initial || JSON.stringify(initial)!==JSON.stringify(draft) ||
      groups!==initial?.groups.join('\n') || !!secret || !!newKey)
    const [ruleDirty,setRuleDirty]=useState(false)
    const pending = dirty || !!base || ruleDirty
    const waiting = busy || config.saving || mcsmBusy
    useEffect(()=>{
      if (!pending) return
      const warn = (event:BeforeUnloadEvent) => event.preventDefault()
      window.addEventListener('beforeunload',warn)
      return ()=>window.removeEventListener('beforeunload',warn)
    },[pending])
    function select(i:number,force=false) {
      if (!force && (waiting || (pending && !confirm('放弃当前未保存的修改？')))) return
      const t = i<0 ? undefined : list[i] ?? blank()
      setRuleDirty(false);setOpen(i);setDraft(t);setGroups(t?.groups.join('\n')??'');setSecret('')
      setBase(undefined);setEdits({});setNote('');resetDiscovery();setNewKey('');setTab('基础配置')
    }
    function change(patch:Partial<Target>) {setDraft({...draft!,...patch});setNote('')}
    const panel=draft?.launch?.mcsm
    const original=initial?.launch?.mcsm
    const selectedNode=mcsmNodes.find(n=>n.uuid===panel?.daemonId)
    const instances=selectedNode?.instances??[]
    const match=(name:string,id:string)=> (name+' '+id).toLowerCase().includes(search.trim().toLowerCase())
    function resetDiscovery(){setMcsmNodes([]);setSearch('');setMcsmNote('')}
    function updatePanel(patch:Partial<NonNullable<typeof panel>>) {
      change({launch:{...draft?.launch,mcsm:{...panel,...patch}}})
    }
    function panelError(){
      const url=URL.parse(panel?.panelUrl?.trim()??'')
      if(!url||!['http:','https:'].includes(url.protocol)||url.username||url.password||url.search||url.hash)
        return '请填写完整的 HTTP(S) 地址及面板端口，例如 http://127.0.0.1:23333'
      if(!newKey.trim()&&!original?.apiKey) return '请输入 MCSManager API Key'
      if(!newKey.trim() && URL.parse(original?.panelUrl??'')?.href!==url.href)
        return '地址已更改，请重新输入 API Key'
    }
    async function discoverMcsM() {
      const error=panelError()
      if(error) return setMcsmNote(error)
      resetDiscovery();setMcsmBusy(true);setNote('')
      try {
        const res=await ctx.fetch('/api/mcsqbot/mcsm-discover',{method:'POST',headers:{'Content-Type':'application/json'},
          body:JSON.stringify({server:initial?.id,panelUrl:panel?.panelUrl,apiKey:newKey.trim()})})
        const result=await res.json() as {success:boolean,data?:McsmNode[],message?:string}
        if (!result.success) throw new Error(result.message||'MCSManager 请求失败')
        const nodes=result.data??[]
        setMcsmNodes(nodes)
        setMcsmNote(nodes.length?'已获取 '+nodes.length+' 个节点 · '+nodes.reduce((a,n)=>a+(n.instances?.length??0),0)+' 个实例':'未找到节点，请检查账号权限')
        const node=nodes.find(n=>n.uuid===panel?.daemonId)??(nodes.length===1?nodes[0]:undefined)
        const kept=node?.uuid===panel?.daemonId && node?.instances?.some(i=>i.instanceUuid===panel?.instanceUuid)
        updatePanel({daemonId:node?.uuid??'',instanceUuid:kept?panel?.instanceUuid:''})
      } catch(e) {setMcsmNote(e instanceof Error?e.message:'MCSManager 请求失败')}
      finally {setMcsmBusy(false)}
    }
    async function saveLocal(remove=false) {
      if (!draft || !config.value || waiting || base || ruleDirty) return
      let next = [...list]
      if (remove) {
        if (!confirm('删除这条 LLBot 连接？游戏端配置和世界将保留。')) return
        next.splice(open,1)
      } else {
        const t = {...draft,id:draft.id.trim(),name:draft.name.trim(),url:draft.url.trim(),sid:draft.sid.trim(),
          groups:lines(groups),secret:secret||draft.secret}
        if (!/^[\w-]{1,40}$/.test(t.id) || !t.name) return setNote('请填写名称和有效的服务器 ID')
        if (list.some((v,i)=>i!==open && v.id===t.id)) return setNote('服务器 ID 重复')
        if (!secret && initial?.secret && (t.mode!==initial.mode || (t.mode==='bridge' ? t.url!==initial.url :
          t.host!==initial.host || t.port!==initial.port))) return setNote('连接目标已变更，请重新填写密钥或密码')
        if(t.launch?.enabled&&t.launch.method==='mcsm'){
          const error=panelError()
          if(error) return setNote(error)
          if(!panel?.daemonId||!panel.instanceUuid) return setNote('请获取节点与实例并选择目标实例')
        }
        if(t.launch?.mcsm){
          const mcsm=t.launch.mcsm
          if(original?.apiKey&&!newKey.trim()&&mcsm.panelUrl!==original.panelUrl)
            return setNote('面板地址已更改，请重新输入 API Key 或还原地址')
          t.launch={...t.launch,mcsm:{...mcsm,panelUrl:mcsm.panelUrl?.trim(),apiKey:newKey.trim()||original?.apiKey||''}}
        }
        next[open]=t
      }
      setBusy(true)
      try {
        if(await config.save({...config.value,servers:next})) {
          if(remove) select(-1,true)
          else {setSecret('');setNewKey('');setNote('连接已保存');setSavedId(next[open].id)}
          setTick(v=>v+1)
        } else setNote('保存未完成，请检查配置或重新载入最新版本')
      } catch {setNote('保存失败，草稿已保留')}
      finally {setBusy(false)}
    }
    async function request(action:'check'|'configure'|'sync-panel') {
      if (!initial || waiting || current?.id!==initial.id) return
      const changes:Settings = {}
      if (action==='configure' && base) {
        for (const [key,value] of Object.entries(edits)) {
          const original = base[key]
          if (typeof original==='number' && !/^\d+$/.test(String(value))) return setNote('请输入非负整数')
          changes[key] = Array.isArray(original) ? lines(String(value)) :
            typeof original==='number' ? Number(value) : value
        }
        if (changes.groups && !confirm('确认更新游戏端允许的群列表？移除的群将失去访问权限。')) return
      }
      setBusy(true);setNote('')
      try {
        const res = await ctx.fetch('/api/mcsqbot/'+action,{method:'POST',headers:{'Content-Type':'application/json'},
          body:JSON.stringify({server:initial.id,base,changes})})
        const result = await res.json()
        if (!result.success) throw new Error(result.message)
        if (action==='configure') {
          setBase(undefined);setEdits({});setNote('游戏端已保存')
          if (result.data) setData(prev=>prev && ({...prev,servers:prev.servers.map(s=>s.id===initial.id?{...s,status:result.data}:s)}))
        } else if (action==='sync-panel') setNote(result.data)
        else setNote(result.data?'连接正常':'已请求连接，请查看状态')
        setTick(v=>v+1)
      } catch(e) {setNote(e instanceof Error?e.message:'连接失败')}
      finally {setBusy(false)}
    }
    function field(label:string,key:'id'|'name'|'url'|'host'|'log'|'port'|'sid') {
      return <label>{label}<input type={key==='port'?'number':'text'} value={draft![key]}
        onChange={e=>change({[key]:key==='port'?Number(e.target.value):e.target.value})}/></label>
    }
    function toggle(label:string,key:'relay'|'enabled'|'reconnect'|'registerOfficial') {
      return <label className="toggle"><input type="checkbox" checked={draft![key]??true}
        onChange={e=>change({[key]:e.target.checked})}/>{label}</label>
    }
    function remoteField(key:string,label:string,values:Settings) {
      const value = values[key]
      if (value==null) return null
      const edit = (v:string|boolean) => {setBase(values);setEdits({...edits,[key]:v});setNote('')}
      if (typeof value==='boolean') return <label key={key} className="toggle">
        <input type="checkbox" checked={Boolean(edits[key]??value)} onChange={e=>edit(e.target.checked)}/>{label}</label>
      const props = {value:String(edits[key]??(Array.isArray(value)?value.join('\n'):value)),
        onChange:(e:{target:{value:string}})=>edit(e.target.value)}
      return <label key={key}>{label}{Array.isArray(value)?<textarea rows={4} {...props}/>:
        key==='relay.players.fakeDetection'?<select {...props}><option value="auto">自动识别</option>
          <option value="prefix">名称前缀</option><option value="unbound">未绑定玩家</option></select>:
        <input type={typeof value==='number'?'number':'text'} {...props}/>}</label>
    }
    function editor(t:Target,s?:Server) {
      const logs=data?.history.filter(line=>line.includes(" "+t.id+" · "))??[]
      const stat=s?.status
      const values=base??stat?.settings
      const tabs=['基础配置','机器人','启动管理',...(t.mode==='bridge'?['实例同步',...Object.keys(modules)]:[]),'统计','日志']
      const local=tab==='基础配置'||tab==='机器人'||tab==='启动管理'
      const isRemote=Object.hasOwn(modules,tab)
      const changed=base && JSON.stringify(base)!==JSON.stringify(stat?.settings)
      return <div className="panel">
        <nav>{tabs.map(title=><button key={title} aria-selected={tab===title} onClick={()=>{setTab(title);setNote('')}}>{title}</button>)}</nav>
        <fieldset disabled={waiting} style={{border:0,padding:0,minWidth:0,margin:0}}>
        {tab==='基础配置' && <div className="form">
          {field('配置名称','name')}{field('服务器 ID · 与游戏端一致','id')}
          <label>连接方式<select value={t.mode} onChange={e=>change({mode:e.target.value as Target['mode']})}>
            <option value="bridge">WebSocket 桥接</option><option value="rcon">RCON 直连</option></select></label>
          {t.mode==='bridge'?<>
            {field(t.reverse?'LLBot 监听地址 · 多服可共用':'桥接地址','url')}
            <label className="toggle"><input type="checkbox" checked={!!t.reverse} onChange={e=>change({reverse:e.target.checked})}/>反向桥接 · 共用端口</label>
            {t.reverse&&<p className="muted">各服设置 bridge.reverse 为 true，使用同一个 LLBot 地址和端口。服务器 ID 各不相同，每个服填写对应密钥。由 Mod 自动重连。</p>}
          </>:<>{field('RCON 主机','host')}{field('RCON 端口','port')}{field('本机 latest.log 路径','log')}</>}
          <label>{t.mode==='bridge'?'桥接密钥':'RCON 密码'} <input type="password" autoComplete="new-password" value={secret}
            placeholder={t.secret?'已设置，留空保留':'请输入'} onChange={e=>setSecret(e.target.value)}/></label>
          {toggle('启用此配置','enabled')}{t.mode==='bridge'&&!t.reverse&&toggle('自动重连','reconnect')}
        </div>}
        {tab==='启动管理' && <div><section className="launch"><h3>快捷启动关闭指令</h3>
            <label className="toggle"><input type="checkbox" checked={Boolean(t.launch?.enabled)}
              onChange={e=>change({launch:{...(t.launch??{}),enabled:e.target.checked}})}/>启用快捷启动、关闭和重启</label>
            {t.launch?.enabled&&<>
              <label>启动命令（可填简称或完整指令，留空使用启动 + 配置名称）<input placeholder={'启动' + t.name} value={t.launch.startCommand??''}
                onChange={e=>change({launch:{...(t.launch??{}),startCommand:e.target.value}})}/></label>
              <label>启动方式<select value={t.launch.method??'script'} onChange={e=>change({launch:{...(t.launch??{}),method:e.target.value as 'script'|'command'|'mcsm'}})}>
                <option value="script">脚本</option><option value="command">直接命令</option><option value="mcsm">MCSManager 实例</option></select></label>
              {(t.launch.method??'script')==='script'&&<label>启动脚本路径<input placeholder="D:/Minecraft/Survival/start.bat" value={t.launch.script??''}
                onChange={e=>change({launch:{...(t.launch??{}),script:e.target.value}})}/></label>}
              {(t.launch.method??'script')==='command'&&<>
                <label>直接启动命令<input placeholder="java -Xms2G -Xmx6G -jar fabric-server-launch.jar nogui" value={t.launch.command??''}
                  onChange={e=>change({launch:{...(t.launch??{}),command:e.target.value}})}/></label>
                <label>直接命令的工作目录<input placeholder="D:/Minecraft/Survival" value={t.launch.workingDirectory??''}
                  onChange={e=>change({launch:{...(t.launch??{}),workingDirectory:e.target.value}})}/></label>
              </>}
              {(t.launch.method??'script')==='mcsm'&&<>
                <div className="form">
                  <label>MCSManager 面板地址<input type="url" placeholder="http://127.0.0.1:23333" value={panel?.panelUrl??''}
                    onChange={e=>{resetDiscovery();setNewKey('');updatePanel({panelUrl:e.target.value,daemonId:'',instanceUuid:''})}}/></label>
                  <label>API Key<input type="password" autoComplete="new-password" placeholder={original?.apiKey?'已设置，地址不变时留空保留':'请输入面板 API Key'} value={newKey}
                    onChange={e=>{resetDiscovery();setNewKey(e.target.value);updatePanel({daemonId:'',instanceUuid:''})}}/></label>
                </div>
                {panel?.panelUrl?.startsWith('http://')&&<p className="muted">HTTP 会明文传输密钥，远程面板建议使用 HTTPS。</p>}
                <div className="row"><button type="button" className="primary" disabled={mcsmBusy} onClick={()=>void discoverMcsM()}>{mcsmBusy?'正在获取…':'获取节点与实例'}</button>
                  <span role="status">{mcsmNote}</span></div>
                {mcsmNodes.length>0?<><label>搜索节点或实例<input type="search" placeholder="名称或 UUID" value={search} onChange={e=>setSearch(e.target.value)}/></label>
                  <div className="form">
                    <label>节点<select value={panel?.daemonId??''} onChange={e=>{setSearch('');updatePanel({daemonId:e.target.value,instanceUuid:''})}}>
                      <option value="">请选择节点</option>{mcsmNodes.filter(n=>n===selectedNode||match(n.remarks||'',n.uuid)||n.instances?.some(i=>match(i.nickname||'',i.instanceUuid))).map(n=>
                        <option key={n.uuid} value={n.uuid}>{n.remarks||'节点'} · {n.uuid.slice(-8)} · {n.available?'在线':'离线'}</option>)}
                    </select></label>
                    <label>实例<select disabled={!instances.length} value={panel?.instanceUuid??''} onChange={e=>updatePanel({instanceUuid:e.target.value})}>
                      <option value="">{selectedNode&&!instances.length?'该节点没有可用实例':'请选择实例'}</option>
                      {instances.filter(i=>i.instanceUuid===panel?.instanceUuid||match(i.nickname||'',i.instanceUuid)).map(i=>
                        <option key={i.instanceUuid} value={i.instanceUuid}>{i.nickname||'未命名'} · {i.instanceUuid.slice(-8)} · {['忙碌','已停止','停止中','启动中','运行中'][(i.status??-2)+1]??'未知'}</option>)}
                    </select></label>
                  </div></>:panel?.instanceUuid&&<p>已选节点 …{panel.daemonId?.slice(-8)} · 实例 …{panel.instanceUuid.slice(-8)}</p>}
                <p className="muted">获取列表不会启动实例。保存后，启动、关闭和重启只作用于选中的实例。</p>
              </>}
              <p className="muted">群管理员可使用「{t.launch.startCommand?.trim().startsWith('启动')?t.launch.startCommand.trim():'启动'+(t.launch.startCommand?.trim()||t.name)}」、/mc 关闭 和 /mc 重启。</p>
            </>}
          </section>
</div>}
        {tab==='机器人' && <>
          <div className="form">
            <label>选择 LLBot 账号<select value={bots.find(b=>b.sid===t.sid||b.sid==='qq:'+t.sid)?.sid??''}
              onChange={e=>change({sid:e.target.value})}><option value="">手动填写</option>
              {bots.map(b=><option key={b.sid} value={b.sid}>{b.name||b.platform} · {b.sid}{b.status===1?' · 在线':''}</option>)}</select></label>
            {field('官机 AppID 或完整 SID','sid')}
            <label>LLBot 允许的群 · 每行一个 OpenID 或群号<textarea rows={4} value={groups} onChange={e=>setGroups(e.target.value)}/></label>
            {toggle('允许聊天互通和主动通知','relay')}
            {/^(qq:|[0-9])/.test(t.sid) && toggle('自动注册 QQ 群主指令','registerOfficial')}
          </div>
          {s?.panelState && <div className="notice">
            <strong>官方指令 · {s.panelState}</strong>
            <p>同一机器人合并各服的主指令。关闭后仅移除本连接贡献的指令，保留其他插件的面板。</p>
            <button disabled={waiting||!!pending} onClick={()=>void request('sync-panel')}>立即同步</button>
          </div>}
          {s&&<p>{s.botConnected?'账号已加载':'账号未加载'} · {s.relay?'转发已开启':'仅指令'}</p>}
        </>}
        {tab==='实例同步' && (pending?<p className="notice">请先保存或取消当前修改。</p>:
          s&&data&&stat?.management&&stat.settings?<SyncPanel source={s} servers={data.servers} lock={setBusy} refresh={()=>setTick(v=>v+1)}/>:
          <p className="notice">请先保存来源服连接，并确保桥接在线且已授权配置管理。</p>)}
        {s && stat?.management && tab==='绑定管理' && <>
          <Codes server={s.id} kind="group"/>
          {stat.manageAdmins?<Codes server={s.id} kind="admin"/>:<p className="notice">管理员绑定需在游戏端单独开启「允许桥接客户端管理管理员及绑定码」。</p>}
        </>}
        {(ruleDirty || (s && stat?.management && tab==='关键词回复')) && <div hidden={tab!=='关键词回复'}>
          <Keywords server={initial?.id??t.id} mark={setRuleDirty}/>
        </div>}
        {values && !stat?.management && ['绑定管理','关键词回复'].includes(tab)&&<p className="notice">更新游戏端至 1.1.3 后可生成绑定码和编辑关键词规则。</p>}
        {isRemote && <>
          {!values&&tab==='功能与指令'&&<div className="form">{Object.entries(modules[tab]).map(([key,label])=>
            <div className="offline" aria-disabled="true" key={key}><span>{label}</span><span>—</span></div>)}</div>}
          {tab==='绑定管理'&&<p>LLBot 允许的群和游戏端已绑定群都需要包含目标群。官机使用群 OpenID。</p>}
          {['消息互通','事件通知'].includes(tab)&& !s?.relay && <p className="notice">机器人当前仅响应指令，主动转发需在「机器人」中开启。</p>}
          {!values ? <p className="notice">{adding?'保存连接并上线后可编辑游戏端设置。':!stat?'桥接离线，游戏端设置暂不可编辑。启动方式可在「启动管理」中独立配置。':
            stat.manageConfig===false?'请在游戏端管理页开启「允许桥接客户端修改群与功能配置」并保存。':'游戏端未提供配置管理，请更新到 1.1.2。'}</p>:
          tab==='事件通知'?events.map(([name,start,end])=><section key={name} className="block"><h3>{name}</h3>
            <div className="form">{Object.entries(modules[tab]).slice(start,end).map(([k,label])=>remoteField(k,label,values))}</div></section>):
          <div className="form">{Object.entries(modules[tab]).map(([k,label])=>remoteField(k,label,values))}</div>}
          {tab==='绑定管理' && Array.isArray(values?.groups) && values.groups.map(id=>
            <div className="row" key={id}><span>{id}</span><button className="danger" disabled={edits.groups!==undefined}
              onClick={()=>{setBase(values);setEdits({...edits,groups:(values.groups as string[]).filter(g=>g!==id).join('\n')})}}>解除此群</button></div>)}
          {tab==='绑定管理' && values && <button onClick={()=>{setBase(values);setEdits({...edits,groups:lines(groups).join('\n')})}}>用当前允许群列表填入草稿</button>}
          {tab==='白名单' && s && <><p>已绑定 {stat?.bindingCount??'—'} 条</p>
            {stat?.whitelist&&stat.manageWhitelist?<Whitelist server={s}/>:<p className="muted">查看及解除绑定需另行授权白名单管理。</p>}</>}
        </>}
        {tab==='统计' && <><p>MSPT {stat?.mspt?.toFixed(2)??'—'} · 假人 {stat?.fake??'—'}</p>
          {stat?.players?.map(p=><div className="row" key={p.name}>{p.name}{p.fake?' · 假人':''}<span>
            {p.todayMillis==null?'在线':'今日 '+Math.floor(p.todayMillis/60000)+' 分钟'}</span></div>)}</>}
        {tab==='日志' && (logs.length ? logs.map((line,i)=><p key={i}>{line}</p>):'本次运行暂无记录')}
        </fieldset>
        {changed&&<p className="notice">游戏端状态已变化，请取消草稿后重新编辑。</p>}
        {note&&<p className="message" role="status">{note}</p>}
        {Object.values(config.errors).map((e,i)=><p key={i}>{e}</p>)}
        <div className="actions">
          {ruleDirty&&<span className="muted">关键词规则尚未保存，请在关键词回复中保存或放弃。</span>}
          {base&&<button className="primary"  disabled={waiting||!!changed} onClick={()=>void request('configure')}>保存游戏端设置</button>}
          {(local||dirty)&&<button className="primary" disabled={waiting||!!base||ruleDirty||!dirty} onClick={()=>void saveLocal()}>保存连接</button>}
          {!!base&&dirty&&<span>请先保存游戏端设置</span>}
          {base&&<button disabled={waiting} onClick={()=>{setEdits({});setBase(undefined);setNote('')}}>取消游戏端修改</button>}
          {dirty&&<button disabled={waiting} onClick={()=>select(adding?-1:open,true)}>取消修改</button>}
          {!adding&&local&&<><button disabled={waiting||!!pending} onClick={()=>void request('check')}>{stat?'测试连接':'重新连接'}</button>
            <button className="danger" disabled={waiting||!!pending} onClick={()=>void saveLocal(true)}>删除配置</button></>}
        </div>
      </div>
    }
    const ready=data?.servers.filter(s=>s.status)??[]
    return <section className="mcsq">
      <div className="top"><div><h2 className="title">MCSQBot <span className="muted">{data?.version&&'v'+data.version}</span></h2><p className="muted">Minecraft · 群服互联</p></div>
        <button className="primary" disabled={waiting||adding||!config.value} onClick={()=>select(list.length)}>＋ 添加配置</button></div>
      {config.error&&<p className="notice">{config.error}</p>}
      {failed&&<p className="notice">暂时无法刷新状态，当前显示上次结果。</p>}
      <div className="metrics"><div>服务器<strong>{list.length}</strong></div>
        <div>在线玩家<strong>{ready.length?ready.reduce((n,s)=>n+s.status!.online,0):'—'}</strong></div>
        <div>已连接<strong>{ready.length} / {list.length}</strong></div></div>
      {!targets.length&&<article>{config.value?'点击「添加配置」连接第一台服务器。':'正在加载配置…'}</article>}
      {targets.map((t,i)=>{
        const active=i===open && !!draft
        const s=data?.servers[i]?.id===t.id?data.servers[i]:undefined
        const stat=s?.status
        const players=stat?.players??[]
        const showAll=expanded===i
        return <article key={active&&adding?'new-server':i+':'+t.id}>
          <button className="head" aria-expanded={active} onClick={()=>select(active?-1:i)}>
            <span className="row"><span className="title">{(active?draft?.name:t.name)||'新配置'}{active&&pending?' · 未保存':''}</span>
              <span><span className={'pill '+(stat?'ok':'')}>● {s?.state??(active&&adding?'草稿':'待连接')}</span>　{active?'⌃':'⌄'}</span></span>
            <span className="muted">{t.id||'待填写 ID'} · {t.mode==='bridge'?(t.reverse?'反向桥接':'WebSocket 桥接'):'RCON 直连'}</span>
            <span className="facts"><span>TPS　{stat?.tps?.toFixed(1)??'—'}</span><span>MSPT　{stat?.mspt?.toFixed(2)??'—'}</span>
              <span>在线　{stat?stat.online+' / '+stat.max:'—'}</span>{stat?.fake!=null&&<span>假人　{stat.fake}</span>}</span>
          </button>
          {stat&&<div className="players">{players.slice(0,showAll?undefined:6).map(p=>
            <span className="player" key={p.name}>{p.name}{p.fake?' · 假人':''}</span>)}
            {players.length>6&&<button onClick={()=>setExpanded(showAll?undefined:i)}>{showAll?'收起名单':'更多 +'+(players.length-6)}</button>}
            {!players.length&&<span className="muted">{stat.online?'未提供玩家名单':'暂无在线玩家'}</span>}</div>}
          {s?.errors.map(error=><p className="notice" key={error}>{error}</p>)}
          {s&&stat&&!s.botConnected&&<p className="notice">账号未加载，请检查机器人设置。</p>}
          {s&&stat?.groups&&s.groups.some(g=>!stat.groups!.includes(g))&&<p className="notice">部分群尚未绑定，请展开「绑定管理」查看。</p>}
          {active&&editor(draft!,s)}
        </article>
      })}
    </section>
  }
  ctx.page({id:'servers',title:'MCSQBot',icon:'server',component:DashboardPage,settings:true})
}
export default plugin
