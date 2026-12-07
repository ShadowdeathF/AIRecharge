"use client"
import { useState } from "react"
import { request } from "@/services/api"
import { fieldStyle, primaryStyle, ReadStatus, useAccountData } from "@/components/store/account-data"
import { Pagination } from "@/components/shared/pagination"
import type { PageData } from "@/components/store/account-data"
import { TaskStatus, taskLabels, type RechargeTask } from "@/components/store/recharge-task"

function TaskOperations({task,refresh}: {task:RechargeTask;refresh:()=>void}) {
  const [expanded,setExpanded] = useState(false)
  const [reason,setReason] = useState("")
  const [action,setAction] = useState("RESUME_QUERY")
  const [busy,setBusy] = useState(false)
  const [error,setError] = useState("")
  const base = "/admin/recharge/tasks/"+task.id
  const logs = useAccountData<{id:string;status?:string;detail:string;created_at:string;request_id?:string}[]>(expanded ? base+"/logs" : null)
  async function apply(review:boolean) {
    setBusy(true); setError("")
    try { await request(base+(review?"/review":"/query"),{method:"POST",body: review ? JSON.stringify({action,reason}) : undefined}); refresh(); logs.refresh() }
    catch (err) { setError(err instanceof Error ? err.message : "处理失败") }
    finally { setBusy(false) }
  }
  return <section className="space-y-2"><TaskStatus task={task} refresh={refresh} admin/><div className="flex flex-wrap gap-3 text-sm">
    <button disabled={busy} onClick={()=>apply(false)}>查询原任务</button><button onClick={()=>setExpanded(!expanded)}>{expanded?"收起":"历史日志与售后"}</button></div>
    {expanded && <div className="space-y-2 rounded-lg border p-3">{logs.data?.map((l,i)=><p className="break-all text-xs" key={l.id || i}>{l.created_at}　{l.status}　{l.detail}　{l.request_id}</p>)}
      {logs.error && <ReadStatus error={logs.error} retry={logs.refresh}/>}
      <form className="grid gap-2 sm:grid-cols-3" onSubmit={e=>{e.preventDefault();apply(true)}}>
      <select className={fieldStyle} aria-label="处理方式" value={action} onChange={e=>setAction(e.target.value)}>
        <option value="RESUME_QUERY">恢复查单</option><option value="RESTOCK">补货后分配</option><option value="RELEASE">核实后释放库存</option><option value="COMPLETE_MANUAL">确认人工交付</option></select>
      <input required aria-label="核实依据" placeholder="填写核实依据" className={fieldStyle} value={reason} onChange={e=>setReason(e.target.value)}/>
      <button disabled={busy} className={primaryStyle}>提交处理</button></form></div>}
    {error && <p role="alert" className="text-destructive">{error}</p>}</section>
}
export default function TasksAdmin() {
  const [page,setPage] = useState(1)
  const [status,setStatus] = useState("")
  const [order,setOrder] = useState("")
  const [search,setSearch] = useState("")
  const stats = useAccountData<Record<string,number>>("/admin/recharge/stats",15000)
  const tasks = useAccountData<PageData<RechargeTask>>("/admin/recharge/tasks?"+new URLSearchParams({page:String(page),page_size:"20",...status && {status},...search && {order_id:search}}),15000)
  return <main className="space-y-5"><h1 className="text-2xl font-bold">充值任务管理</h1>
    {stats.data && <dl className="grid grid-cols-2 gap-2 md:grid-cols-6">{[["today","今日任务"],["COMPLETED","已成功"],["PROCESSING","充值中"],["FAILED","已失败"],["VERIFYING","待验证"],["MANUAL_REVIEW","待核实"]].map(([k,v])=><div key={k} className="rounded-lg border bg-card p-3"><dt className="text-sm">{v}</dt><dd className="text-2xl font-semibold">{stats.data?.[k]??0}</dd></div>)}</dl>}
    <form className="flex flex-wrap items-end gap-3" onSubmit={e=>{e.preventDefault();setPage(1);setSearch(order.trim())}}><label>商城订单号<input className={fieldStyle} value={order} onChange={e=>setOrder(e.target.value)}/></label>
    <label>履约状态<select className={fieldStyle} value={status} onChange={e=>{setStatus(e.target.value);setPage(1)}}><option value="">全部状态</option>{Object.entries(taskLabels).map(([k,v])=><option key={k} value={k}>{v}</option>)}</select></label><button className={primaryStyle}>筛选</button></form>
    {!tasks.data ? <ReadStatus error={tasks.error} retry={tasks.refresh}/> : tasks.data.list.length ? tasks.data.list.map(task=><TaskOperations key={task.id} task={task} refresh={()=>{tasks.refresh();stats.refresh()}}/>) : <p>暂无匹配任务</p>}
    {tasks.data && <Pagination page={page} pageSize={20} total={tasks.data.pagination.total} onChange={setPage}/>}
  </main>
}
