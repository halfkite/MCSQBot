import {expect,it,vi} from 'vitest'
import {BotPanel,desired,syncPanel} from '../src/panel.js'
import {sendMenu} from '../src/index.js'

const help = {type:'command' as const,name:'help',desc:'帮助',only_admin:false}
const list = {...help,name:'list',desc:'在线'}
function row(items=[help,list]) {
  return {errors:[],target:{mode:'bridge'},link:{status:{
    helpName:'help',listName:'list',registerOfficial:true,officialPanel:items
  }}} as any
}
function mockApi(){
  const records = new Map<string,any>()
  let id=0
  const api={
    getPanels:vi.fn(async()=>({records:[...records.values()]})),
    getPanel:vi.fn(async(id:string)=>records.get(id)),
    createPanel:vi.fn(async(body:any)=>{
      const panel_id=String(++id)
      records.set(panel_id,{panel_id,...body})
      return {panel_id}
    }),
    modifyPanel:vi.fn(async(id:string,body:any)=>records.set(id,{...records.get(id),...body})),
    deletePanel:vi.fn(async(id:string)=>records.delete(id))
  }
  return {api,records}
}
it('only maintains its own panel, skips foreign names and avoids duplicate writes',async()=>{
  const {api,records}=mockApi()
  const other={panel_id:'foreign',panel:{remark:'other',items:[{...help,name:'/Help'}]}}
  records.set('foreign',other)
  expect(await syncPanel(api,[help,list])).toEqual({names:['list'],skipped:['help']})
  await syncPanel(api,[help,list])
  expect(api.createPanel).toHaveBeenCalledTimes(1)
  expect(api.modifyPanel).not.toHaveBeenCalled()
  await syncPanel(api,[{...list,only_admin:true}])
  expect(api.modifyPanel).toHaveBeenCalledTimes(1)
  await syncPanel(api,[])
  expect(api.deletePanel).toHaveBeenCalledWith('1')
  expect([...records.values()]).toEqual([other])
})
it('waits for all servers and deduplicates without widening game permissions',()=>{
  expect(desired([row(),row([{...list,only_admin:true}])])).toEqual([help,list])
  const second=row()
  second.link.status=undefined
  expect(desired([row(),second])).toContain('等待')
  second.target.enabled=false
  expect(desired([row([list]),second])).toEqual([list])
  const disabled=row()
  disabled.target.registerOfficial=false
  expect(desired([disabled])).toEqual([])
  expect(desired([row([])])).toEqual([])
})
it('does not write after cancellation or malformed paginated replies',async()=>{
  const {api}=mockApi()
  await syncPanel(api,[help],()=>false)
  api.getPanels.mockResolvedValue({records:[],next_cursor:'loop'} as any)
  await expect(syncPanel(api,[help])).rejects.toThrow('分页')
  expect(api.createPanel).not.toHaveBeenCalled()
})
it('updates on changes, pauses on disconnect, and verifies on reconnect',async()=>{
  vi.useFakeTimers()
  try {
    const {api}=mockApi()
    const source=row()
    const bot={status:1,platform:'qq',internal:api} as any
    const panel=new BotPanel([source],()=>bot)
    await panel.poll()
    await panel.poll()
    expect(api.getPanels).toHaveBeenCalledTimes(1)
    const status=source.link.status
    source.link.status=undefined
    await panel.poll()
    expect(api.deletePanel).not.toHaveBeenCalled()
    vi.advanceTimersByTime(8000)
    source.link.status=status
    await panel.poll()
    expect(api.getPanels).toHaveBeenCalledTimes(2)
    expect(api.createPanel).toHaveBeenCalledTimes(1)
    status.officialPanel=[help]
    vi.advanceTimersByTime(8000)
    await panel.poll()
    expect(api.modifyPanel).toHaveBeenCalledOnce()
    expect(panel.state).toContain('/help')
  } finally { vi.useRealTimers() }
})
it('sends input actions for arguments and falls back to text when Markdown is rejected',async()=>{
  const send=vi.fn().mockRejectedValueOnce(Error('unsupported')).mockResolvedValueOnce([])
  await sendMenu({bot:{platform:'qq',features:['message.button','message.markdown']},send} as any,
    {title:'白名单帮助',body:'选操作',buttons:[{label:'查询',command:'!白名单查询',fill:false},
      {label:'解绑',command:'!白名单解绑 ',fill:true}]},'!')
  const parts=send.mock.calls[0][0]
  expect(parts[1].children.map((b:any)=>b.attrs.action.enter)).toEqual([true,false])
  expect(parts[1].children[1].attrs.action.data).toBe('/mc 白名单解绑 ')
  expect(String(send.mock.calls[1][0])).toContain('/mc 白名单查询')
})
