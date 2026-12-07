"use client"

import { useEffect, useState, type FormEvent } from "react"
import { toast } from "sonner"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Pagination } from "@/components/shared/pagination"
import { InvoiceSummary, invoicePanel } from "@/components/shared/invoice-summary"
import { invoiceSelect } from "@/components/store/invoice-fields"
import { useRequireAdmin } from "@/lib/hooks"
import { invoiceApi, invoiceStatusLabels, saveInvoiceFile, type Invoice } from "@/services/invoice-api"
import type { PaginatedData } from "@/types"

function InvoiceActions({ row, reload }: { row: Invoice; reload: () => void }) {
  const [action,setAction] = useState<"issue" | "reject" | null>(null)
  const [busy,setBusy] = useState(false)
  async function perform(task: () => Promise<unknown>, message: string) {
    if (busy) return
    setBusy(true)
    try { await task(); setAction(null); toast.success(message); reload() }
    catch (e) { toast.error(e instanceof Error ? e.message : "操作失败") }
    finally { setBusy(false) }
  }
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    if (action === "issue") {
      const file = form.get("file")
      if (!(file instanceof File) || file.size === 0 || file.size > 5 * 1024 * 1024) {
        toast.error("请选择 5 MB 以内的 PDF"); return
      }
      void perform(() => invoiceApi.issue(row.id,form),"发票已开具，通知邮件已加入队列")
    } else void perform(() => invoiceApi.reject(row.id,String(form.get("reason") || "")),"已驳回申请")
  }
  return <div className="space-y-3">
    <div className="flex flex-wrap gap-2">
      {row.status === "PENDING" && <Button size="sm" disabled={busy} onClick={()=>perform(()=>invoiceApi.approve(row.id),"已通过审核")}>通过审核</Button>}
      {row.status === "PROCESSING" && <Button size="sm" disabled={busy} onClick={()=>setAction("issue")}>登记电子发票</Button>}
      {(row.status === "PENDING" || row.status === "PROCESSING") &&
        <Button size="sm" disabled={busy} variant="outline" onClick={()=>setAction("reject")}>驳回</Button>}
      {row.status === "ISSUED" && <Button size="sm" variant="outline" onClick={async () => {
        try { saveInvoiceFile(await invoiceApi.download(row.id,true),"invoice-"+row.id+".pdf") }
        catch (e) { toast.error(e instanceof Error ? e.message : "下载失败") }
      }}>下载电子发票</Button>}
    </div>
    {action && <form key={action} className="space-y-3 rounded-lg bg-muted/40 p-4" onSubmit={submit}>
      {action === "issue" ? <>
        <label className="block space-y-1 text-sm">发票号码<Input name="invoice_number" required pattern="[A-Za-z0-9\-]{1,64}" maxLength={64}/></label>
        <label className="block space-y-1 text-sm">财务确认的实开金额（元）
          <Input name="issued_amount" type="number" required min="0.01" step="0.01" max={row.requested_amount} defaultValue={row.requested_amount}/></label>
        <label className="block space-y-1 text-sm">电子发票 PDF（不超过 5 MB）<Input type="file" name="file" required accept=".pdf,application/pdf"/></label>
      </> : <label className="block space-y-1 text-sm">驳回原因<Input name="reason" required maxLength={500}/></label>}
      <div className="flex gap-2"><Button type="submit" disabled={busy}>{action === "issue" ? "确认开票并通知用户" : "确认驳回"}</Button>
        <Button type="button" variant="outline" onClick={()=>setAction(null)}>取消</Button></div>
    </form>}
  </div>
}

export default function AdminInvoicesPage() {
  const admin = useRequireAdmin()
  const [status,setStatus] = useState("PENDING")
  const [page,setPage] = useState(1)
  const [data,setData] = useState<PaginatedData<Invoice> | null>(null)
  const [revision,setRevision] = useState(0)
  const [error,setError] = useState("")
  useEffect(() => {
    if (!admin) return
    let active = true
    setData(null); setError("")
    invoiceApi.adminList(page,status).then(result => {
      if (!active) return
      if (!result.list.length && page > 1) setPage(page-1)
      else setData(result)
    }).catch(e=>{if(active) setError(e.message)})
    return () => {active=false}
  }, [admin?.id,page,status,revision])
  if (!admin) return null
  return <main className="mx-auto max-w-5xl space-y-5 p-4 sm:p-6">
    <h1 className="text-2xl font-bold">发票管理</h1>
    <div className="flex flex-wrap items-end gap-3">
      <label className="space-y-1 text-sm">申请状态
        <select className={invoiceSelect} value={status} onChange={e=>{setStatus(e.target.value);setPage(1)}}>
          <option value="">全部</option>
          {Object.entries(invoiceStatusLabels).map(([key,label])=><option key={key} value={key}>{label}</option>)}
        </select>
      </label>
      <Button variant="outline" onClick={async()=>{
        try { saveInvoiceFile(await invoiceApi.export(status),"invoice-applications.csv") }
        catch (e) { toast.error(e instanceof Error ? e.message : "导出失败") }
      }}>导出当前筛选结果</Button>
    </div>
    {error && <p role="alert" className="text-destructive">{error} <button className="underline" onClick={()=>setRevision(v=>v+1)}>重试</button></p>}
    {!data && !error && <p>正在读取申请…</p>}
    {data && data.list.length === 0 && <p>当前状态暂无申请。</p>}
    {data?.list.map(row=><article className={invoicePanel + " space-y-4"} key={row.id}>
      <InvoiceSummary row={row} staff/><InvoiceActions row={row} reload={()=>setRevision(v=>v+1)}/>
    </article>)}
    {data && <Pagination page={page} pageSize={20} total={data.pagination.total} onChange={setPage}/>}
  </main>
}
