import {expect,it,vi} from 'vitest'
import {handleControl} from '../src/index.js'
import {Connection} from '../src/connection.js'

function fixture(command='测试服'){
  const s={stripped:{atSelf:true},event:{member:{roles:[{name:'群主'}]}},send:vi.fn()} as any
  const link={target:{name:'cs',launch:{enabled:true,startCommand:command}},launch:vi.fn(),stopProcess:vi.fn(),restartProcess:vi.fn()} as any
  const run=(text:string)=>handleControl([link],link,text,false,s)
  return {s,link,run}
}
it.each(['启动测试服','启动 测试服','测试服','/启动测试服'])('replies for %s while offline',async text=>{
  const {s,link,run}=fixture()
  expect(await run(text)).toBe(true)
  expect(link.launch).toHaveBeenCalledOnce()
  expect(s.send).toHaveBeenCalledOnce()
  expect(String(s.send.mock.calls[0][0])).toContain('已提交启动请求')
})
it.each([['','启动 cs'],['启动测试服','启动 测试服']])('supports default or complete names',async (name,input)=>{
  const {link,run}=fixture(name)
  await run(input)
  expect(link.launch).toHaveBeenCalledOnce()
})
it('answers failures without acting on an unknown server or ordinary chat',async()=>{
  const {s,link,run}=fixture()
  await run('启动错误服')
  expect(String(s.send.mock.calls[0][0])).toContain('启动测试服')
  s.event.member.roles=[]
  await run('启动测试服')
  expect(String(s.send.mock.calls[1][0])).toContain('权限')
  link.target.launch.enabled=false
  await run('启动测试服')
  expect(String(s.send.mock.calls[2][0])).toContain('未启用')
  expect(await run('今天几点')).toBe(false)
  expect(s.send).toHaveBeenCalledTimes(3)
  expect(link.launch).not.toHaveBeenCalled()
})
it('reports panel failures once',async()=>{
  const {s,link,run}=fixture()
  link.launch.mockRejectedValue(new Error('MCSManager 拒绝访问（403）'))
  await run('启动测试服')
  expect(s.send).toHaveBeenCalledOnce()
  expect(String(s.send.mock.calls[0][0])).toContain('403')
})
it('rejects ambiguous names without starting either server',async()=>{
  const {s,link}=fixture()
  const other=fixture().link
  await handleControl([link,other],link,'启动测试服',false,s)
  expect(link.launch).not.toHaveBeenCalled()
  expect(other.launch).not.toHaveBeenCalled()
  expect(s.send).toHaveBeenCalledOnce()
})
it('reports missing launch scripts',async()=>{
  const link=new Connection({launch:{enabled:true,method:'script',script:'nonexistent-script-for-test.bat'}} as any,vi.fn(),vi.fn())
  await expect(link.launch()).rejects.toThrow('启动脚本')
})
