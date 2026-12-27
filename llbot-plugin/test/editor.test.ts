import {expect,it,vi} from 'vitest'
import plugin from '../src/webui/main.js'

// Exercise the dashboard's actual change handlers and React reconciliation keys.
let cursor=0
const state:unknown[]=[]
vi.mock('react',()=>({useEffect:()=>{},useState:(initial:unknown)=>{
  const index=cursor++
  if(index>=state.length)state.push(initial)
  return [state[index],(value:unknown)=>{state[index]=value}]
}}))
vi.mock('react/jsx-dev-runtime',()=>{
  const jsx=(type:string,props:any,key?:string)=>({type,props,key})
  return {jsxDEV:jsx,Fragment:'fragment'}
})
vi.mock('@luckylillia-dev/plugin-sdk/webui',()=>({
  usePluginConfig:()=>({value:{servers:[]},errors:{}}),useBots:()=>[]
}))
function nodes(v:any):any[]{
  if(Array.isArray(v))return v.flatMap(nodes)
  return v?.props?[v,...nodes(v.props.children)]:[]
}
it('keeps the new card mounted while typing the server ID',()=>{
  let page:any
  plugin({style:()=>{},page:(p:any)=>{page=p.component}} as any)
  function render(){cursor=0;return nodes(page())}
  render().find(n=>n.props.children==='＋ 添加配置').props.onClick()
  const key=render().find(n=>n.type==='article').key
  let value=''
  for(const char of 'javacz'){
    const label=render().find(n=>n.type==='label'&&n.props.children[0].startsWith('服务器 ID'))
    const input=nodes(label).find(n=>n.type==='input')
    expect(input.props.value).toBe(value)
    value+=char
    input.props.onChange({target:{value}})
    expect(render().find(n=>n.type==='article').key).toBe(key)
  }
})
