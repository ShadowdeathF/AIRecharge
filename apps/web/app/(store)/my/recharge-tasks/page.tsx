"use client"
import { useEffect, useState } from "react"
import { useRequireAuth } from "@/lib/hooks"
import { useSiteConfig } from "@/lib/context"
import { AccountLinks, ReadStatus, useAccountData, fieldStyle } from "@/components/store/account-data"
import { Pagination } from "@/components/shared/pagination"
import type { PageData } from "@/components/store/account-data"
import { TaskStatus, taskLabels, type RechargeTask } from "@/components/store/recharge-task"

export default function RechargeProgress() {
  const user = useRequireAuth()
  const {config} = useSiteConfig()
  const [page,setPage] = useState(1)
  const [order,setOrder] = useState("")
  const [status,setStatus] = useState("")
  useEffect(()=>{setOrder(new URLSearchParams(window.location.search).get("order_id") || "")
    setStatus(new URLSearchParams(window.location.search).get("status") || "")},[])
  const params = new URLSearchParams({page:String(page),page_size:"20"})
  if (order) params.set("order_id",order)
  if (status) params.set("status",status)
  const tasks = useAccountData<PageData<RechargeTask>>("/user/recharge-tasks?"+params,10000)
  const rows = tasks.data?.list
  if (!user) return null
  return <main className="mx-auto max-w-3xl space-y-4"><h1 className="text-2xl font-bold">充值授权与进度</h1><AccountLinks/>
    <label className="block">履约状态<select className={fieldStyle} value={status} onChange={e=>{setStatus(e.target.value);setPage(1)}}><option value="">全部状态</option>{Object.entries(taskLabels).map(([k,v])=><option key={k} value={k}>{v}</option>)}</select></label>
    {!rows ? <ReadStatus error={tasks.error} retry={tasks.refresh}/> : rows.length ? rows.map(task=><TaskStatus key={task.id} task={task} refresh={tasks.refresh}/>) : <p>暂无符合条件的任务</p>}
    {tasks.data && <Pagination page={page} pageSize={20} total={tasks.data.pagination.total} onChange={setPage}/>}
    {config?.contact_email && <a className="text-primary underline" href={"mailto:"+config.contact_email}>联系售后</a>}</main>
}
