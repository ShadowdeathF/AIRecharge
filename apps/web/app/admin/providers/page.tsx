"use client"
import { useState } from "react"
import { request } from "@/services/api"
import { ReadStatus, useAccountData, fieldStyle, primaryStyle } from "@/components/store/account-data"

interface Provider { code:string; name:string; base_url?:string; enabled:boolean; poll_seconds:number; timeout_seconds:number; concurrency:number; last_checked_at?:string }
interface Stock { id:string; product_id:string; spec_id:string; card_mask:string; status:string; order_id?:string }
function Settings({row,refresh}:{row:Provider;refresh:()=>void}) {
  const [form,setForm]=useState(row)
  const [message,setMessage]=useState("")
  const [busy,setBusy]=useState(false)
  async function submit(test:boolean) {
    setMessage("");setBusy(true)
    try { await request("/admin/recharge/providers/"+row.code+(test?"/test":""),{method:test?"POST":"PUT",body:test?undefined:JSON.stringify(form)})
      setMessage(test?"连接测试通过":"配置已保存"); refresh()
    } catch(err){setMessage(err instanceof Error?err.message:"请求失败")} finally {setBusy(false)}
  }
  return <form className="space-y-3 rounded-lg border bg-card p-4" onSubmit={e=>{e.preventDefault();submit(false)}}>
    <div className="flex justify-between"><h2 className="font-semibold">{row.name}</h2><label><input type="checkbox" checked={form.enabled} onChange={e=>setForm({...form,enabled:e.target.checked})}/> 启用</label></div>
    <p className="break-all text-sm">{row.base_url || "本地 Mock · 模拟订阅"} · 最近检测 {row.last_checked_at || "尚未检测"}</p>
    <div className="grid grid-cols-3 gap-2">{([["poll_seconds","轮询秒数",5,15],["timeout_seconds","超时秒数",1,120],["concurrency","并发上限",1,16]] as const).map(([key,label,min,max])=><label key={key}>{label}<input required type="number" min={min} max={max} className={fieldStyle} value={form[key]} onChange={e=>setForm({...form,[key]:Number(e.target.value)})}/></label>)}</div>
    <div className="flex gap-4"><button disabled={busy} className={primaryStyle}>保存配置</button><button disabled={busy} type="button" onClick={()=>submit(true)}>测试连接</button></div><p role="status">{message}</p>
  </form>
}
export default function ProvidersPage() {
  const providers=useAccountData<Provider[]>("/admin/recharge/providers")
  const [provider,setProvider]=useState("MOCK")
  const [product,setProduct]=useState("")
  const [spec,setSpec]=useState("")
  const [state,setState]=useState("")
  const [filter,setFilter]=useState("")
  const [page,setPage]=useState(1)
  const [ids,setIds]=useState<string[]>([])
  const [busy,setBusy]=useState(false)
  const [notice,setNotice]=useState("")
  const rows=useAccountData<Stock[]>("/admin/recharge/inventory?provider_code="+provider+"&page_size=50&page="+page+filter)
  async function reconcile() {
    setBusy(true);setNotice("")
    try {
      const result=await request<{card_id:string;status:string;upstream_status:string}[]>("/admin/recharge/reconcile",{method:"POST",body:JSON.stringify({provider_code:provider,card_ids:ids})})
      setNotice(result.map(r=>r.card_id+" · "+r.upstream_status+" → "+r.status).join("\n"));setIds([]);rows.refresh()
    } catch(err){setNotice(err instanceof Error?err.message:"对账失败")} finally {setBusy(false)}
  }
  return <main className="space-y-5"><h1 className="text-2xl font-bold">充值供应商</h1>
    <div className="grid gap-4 lg:grid-cols-2">{providers.data?.map(p=><Settings key={p.code} row={p} refresh={providers.refresh}/>)}</div>
    {!providers.data && <ReadStatus error={providers.error} retry={providers.refresh}/>}
    <h2 className="text-xl font-semibold">CDK 库存对账</h2>
    <form className="grid gap-2 sm:grid-cols-3" onSubmit={e=>{e.preventDefault();setPage(1);setIds([]);setFilter("&"+new URLSearchParams({...product && {product_id:product},...spec && {spec_id:spec},...state && {status:state}}))}}>
    <label>供应商<select className={fieldStyle} value={provider} onChange={e=>{setIds([]);setPage(1);setProvider(e.target.value)}}>{["MOCK","AI_CLUB"].map(p=><option key={p}>{p}</option>)}</select></label>
    <label>商品 ID<input className={fieldStyle} value={product} onChange={e=>setProduct(e.target.value)}/></label><label>套餐 ID<input className={fieldStyle} value={spec} onChange={e=>setSpec(e.target.value)}/></label>
    <label>库存状态<select className={fieldStyle} value={state} onChange={e=>setState(e.target.value)}><option value="">全部</option>{["AVAILABLE","LOCKED","PROCESSING","USED","SOLD","REVIEW","INVALID"].map(s=><option key={s}>{s}</option>)}</select></label>
    <button className={primaryStyle}>筛选库存</button></form>
    {!rows.data ? <ReadStatus error={rows.error} retry={rows.refresh}/> : <><div className="divide-y rounded-lg border">{rows.data.length===0 && <p className="p-4">暂无匹配库存</p>}{rows.data.map(row=><label key={row.id} className="flex items-center gap-3 p-3 text-sm"><input type="checkbox" checked={ids.includes(row.id)} onChange={e=>setIds(e.target.checked?[...ids,row.id]:ids.filter(x=>x!==row.id))}/><span className="break-all">{row.card_mask} · {row.id}<br/>商品 {row.product_id} · {row.status}</span></label>)}</div>
    <div className="flex flex-wrap gap-4"><button disabled={page===1} onClick={()=>{setPage(page-1);setIds([])}}>上一页</button><button disabled={rows.data.length<50} onClick={()=>{setPage(page+1);setIds([])}}>下一页</button>
    <button className={primaryStyle} disabled={busy || !ids.length} onClick={reconcile}>核对选中库存（{ids.length}）</button></div></>}
    <p role="status" className="whitespace-pre-wrap break-all text-sm">{notice}</p></main>
}
