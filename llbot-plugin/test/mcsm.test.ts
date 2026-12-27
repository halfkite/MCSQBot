import {afterEach,expect,it,vi} from 'vitest'
import {discoveryKey,discoverMcsm,panelBase,type Target} from '../src/connection.js'
const base='https://example.org/mcsm'
const rows=[{id:'cs',launch:{mcsm:{panelUrl:base,apiKey:'stored'}}}] as Target[]
afterEach(()=>vi.unstubAllGlobals())
it('uses the stored key only for the same server and panel',()=>{
  expect(discoveryKey(rows,'cs',base+'/','')).toBe('stored')
  expect(discoveryKey(rows,'cs',base,' fresh ')).toBe('fresh')
  expect(()=>discoveryKey(rows,'other',base,'')).toThrow()
  expect(()=>discoveryKey([...rows,...rows],'cs',base,'')).toThrow()
  for(const url of ['http://example.org/mcsm',base+'/other','https://example.org:123/mcsm'])
    expect(()=>discoveryKey(rows,'cs',url,'')).toThrow()
})
it('rejects malformed and ambiguous addresses',()=>{
  for(const url of ['','host',base+'?x=y',base+'#test','https://a:b@host','file:///tmp'])
    expect(()=>panelBase(url)).toThrow()
})
it('only exposes selection fields and preserves the panel prefix',async()=>{
  const fetch=vi.fn(async()=>Response.json({status:200,data:[{uuid:'node',available:true,apiKey:'hidden',
    instances:[{instanceUuid:'one',status:3,config:{nickname:'生存',password:'hidden'}}]}]}))
  vi.stubGlobal('fetch',fetch)
  expect(await discoverMcsm(base,discoveryKey(rows,'cs',base,''))).toEqual([{uuid:'node',remarks:'',available:true,
    instances:[{instanceUuid:'one',nickname:'生存',status:3}]}])
  expect(fetch).toHaveBeenCalledWith(new URL(base+'/api/service/remote_services?apikey=stored'),expect.objectContaining({redirect:'error'}))
})
it.each([200,403])('handles auth errors without reflecting secret data (%s)',async status=>{
  vi.stubGlobal('fetch',async()=>Response.json({status:403,error:'hidden'},{status}))
  await expect(discoverMcsm(base,'bad')).rejects.toThrow(/^MCSManager 拒绝访问（403），请核对 API Key 和账号权限$/)
})

import {Connection} from '../src/connection.js'
function launchFixture(status:number,instanceUuid='one'){
  const link=new Connection({launch:{enabled:true,method:'mcsm',mcsm:{panelUrl:base,apiKey:'stored',
    daemonId:'node',instanceUuid:'one'}}} as Target,vi.fn(),vi.fn())
  const request=vi.fn(async(url:URL)=>Response.json({status:200,data:{instanceUuid,status,config:{nickname:'样例'}}}))
  vi.stubGlobal('fetch',request)
  return {link,request}
}
it.each([[3,'已在运行'],[2,'正在启动'],[1,'正在停止'],[-1,'忙碌']] as const)('skips open for state %s',async(status,message)=>{
  const {link,request}=launchFixture(status)
  expect(await link.launch()).toContain('「样例」'+message)
  expect(request).toHaveBeenCalledOnce()
  expect(request.mock.calls[0][0].pathname).toBe('/mcsm/api/instance')
})
it('only opens a stopped instance once for concurrent requests',async()=>{
  const {link,request}=launchFixture(0)
  const results=await Promise.all([link.launch(),link.launch()])
  expect(results[1]).toContain('请勿重复')
  expect(request.mock.calls.map(([u])=>u.pathname)).toEqual(['/mcsm/api/instance','/mcsm/api/protected_instance/open'])
  for(const [url] of request.mock.calls) {
    expect(url.searchParams.get('uuid')).toBe('one')
    expect(url.searchParams.get('daemonId')).toBe('node')
  }
})
it.each([[42,'one'],[0,'different']] as const)('fails closed on invalid detail %s %s',async(status,id)=>{
  const {link,request}=launchFixture(status,id)
  await expect(link.launch()).rejects.toThrow()
  expect(request).toHaveBeenCalledOnce()
})
it('distinguishes a failed detail query from an open failure',async()=>{
  const {link,request}=launchFixture(0)
  request.mockResolvedValueOnce(Response.json({status:500}))
  await expect(link.launch()).rejects.toThrow('查询实例失败（500）')
  expect(request).toHaveBeenCalledOnce()
})
