"use client"

import { useEffect, useState, type FormEvent } from "react"
import { toast } from "sonner"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Pagination } from "@/components/shared/pagination"
import { InvoiceSummary, invoicePanel, money } from "@/components/shared/invoice-summary"
import { InvoiceFields, invoiceSelect } from "@/components/store/invoice-fields"
import { useRequireAuth } from "@/lib/hooks"
import { emptyInvoiceDetails, invoiceApi, invoiceTypeLabels, saveInvoiceFile, type Invoice, type InvoiceType, type InvoiceProfile, type InvoiceOrder } from "@/services/invoice-api"
import type { PaginatedData } from "@/types"

type Tab = "records" | "apply" | "profiles"
const tabs: [Tab,string][] = [["records","申请记录"],["apply","申请发票"],["profiles","常用抬头"]]

export default function MyInvoicesPage() {
  const user = useRequireAuth()
  const [tab, setTab] = useState<Tab>("records")
  const [records, setRecords] = useState<PaginatedData<Invoice> | null>(null)
  const [orders, setOrders] = useState<PaginatedData<InvoiceOrder> | null>(null)
  const [profiles, setProfiles] = useState<InvoiceProfile[]>([])
  const [page, setPage] = useState(1)
  const [orderPage, setOrderPage] = useState(1)
  const [orderId, setOrderId] = useState("")
  const [type, setType] = useState<InvoiceType>("NORMAL")
  const [details, setDetails] = useState(emptyInvoiceDetails)
  const [editing, setEditing] = useState("")
  const [revision, setRevision] = useState(0)
  const [error, setError] = useState("")
  const [busy, setBusy] = useState(false)
  const [loading,setLoading] = useState(true)

  useEffect(() => {
    const linked = new URLSearchParams(window.location.search).get("order")
    if (linked) { setOrderId(linked); setTab("apply") }
  }, [])
  useEffect(() => {
    if (!user) return
    let active = true
    setLoading(true)
    setError("")
    async function load() {
      if (tab === "records") {
        const rows = await invoiceApi.list(page)
        if (active) setRecords(rows)
      } else if (tab === "apply") {
        const rows = await invoiceApi.orders(orderPage)
        if (active) setOrders(rows)
      } else {
        const rows = await invoiceApi.profiles()
        if (active) setProfiles(rows)
      }
    }
    load().catch(e => { if (active) setError(e.message) }).finally(() => { if (active) setLoading(false) })
    return () => { active = false }
  }, [user?.id,tab,page,orderPage,revision])

  function changeTab(next: Tab) {
    setTab(next); setEditing(""); setDetails(emptyInvoiceDetails); setType("NORMAL"); setOrderId("")
  }
  function edit(row: InvoiceProfile, next: Tab) {
    setTab(next); setEditing(row.id); setDetails(row.details); setType(row.invoice_type)
    window.scrollTo({ top: 0 })
  }
  async function run(task: () => Promise<void>) {
    if (busy) return
    setBusy(true)
    try { await task() } catch (e) { toast.error(e instanceof Error ? e.message : "操作失败") }
    finally { setBusy(false) }
  }
  function submit(e: FormEvent) {
    e.preventDefault()
    void run(async () => {
      if (tab === "profiles") {
        await invoiceApi.saveProfile(editing || null, type, details)
        changeTab("profiles"); toast.success("已保存常用抬头")
      } else {
        if (editing) await invoiceApi.resubmit(editing, details)
        else await invoiceApi.apply(orderId.trim(), type, details)
        changeTab("records"); setPage(1); toast.success("发票申请已提交")
      }
      setRevision(v => v + 1)
    })
  }
  if (!user) return null
  return <main className="mx-auto max-w-4xl space-y-5 px-4 py-8">
    <h1 className="text-2xl font-bold">发票管理</h1>
    <nav className="flex flex-wrap gap-2" aria-label="发票管理">
      {tabs.map(([id, label]) => <Button key={id} variant={tab === id ? "default" : "outline"} aria-pressed={tab === id}
        onClick={() => changeTab(id)}>{label}</Button>)}
    </nav>
    {error && <p role="alert" className="text-sm text-destructive">{error} <button className="underline" onClick={() => setRevision(v=>v+1)}>重试</button></p>}
    {tab === "records" ? <>
      {loading ? <p>正在读取申请记录…</p> : !error && !records?.list.length && <p>暂无发票申请。</p>}
      {!loading && !error && records?.list.map(row => <article className={invoicePanel + " space-y-3"} key={row.id}>
        <InvoiceSummary row={row}/>
        {row.status === "ISSUED" && <Button disabled={busy} variant="outline" onClick={() => run(async () => saveInvoiceFile(await invoiceApi.download(row.id),"invoice-"+row.id+".pdf"))}>下载电子发票</Button>}
        {row.status === "PENDING" && <Button disabled={busy} variant="outline" onClick={() => run(async () => {
          await invoiceApi.cancel(row.id); toast.success("申请已撤回"); setRevision(v=>v+1)
        })}>撤回申请</Button>}
        {(row.status === "REJECTED" || row.status === "CANCELLED") && <Button variant="outline" onClick={() => edit(row,"apply")}>修改并重新申请</Button>}
      </article>)}
      {records && <Pagination page={page} pageSize={20} total={records.pagination.total} onChange={setPage}/>}
    </> : <>
      <form onSubmit={submit} className={invoicePanel + " space-y-4"}>
        <h2 className="font-semibold">{tab === "profiles" ? (editing ? "编辑常用抬头" : "添加常用抬头") : (editing ? "修改开票资料" : "按订单申请")}</h2>
        {tab === "apply" && !editing && <>
          <p className="text-sm text-muted-foreground">直接付款的商品订单可在此申请。账户充值请在付款前选择发票类型，到账后可在申请记录查看。</p>
          <label className="block space-y-1 text-sm">选择可申请订单
            <select className={invoiceSelect} value={orders?.list.some(row=>row.id===orderId) ? orderId : ""} onChange={e=>setOrderId(e.target.value)}>
              <option value="">选择订单或在下方填写订单号</option>
              {orders?.list.map(row => <option key={row.id} value={row.id}>{row.id} · {money(row.amount)}</option>)}
            </select>
          </label>
          {orders && <Pagination page={orderPage} pageSize={20} total={orders.pagination.total} onChange={setOrderPage}/>}
          <label className="block space-y-1 text-sm">订单号<Input required value={orderId} onChange={e=>setOrderId(e.target.value)}/></label>
        </>}
        <label className="block space-y-1 text-sm">发票类型
          <select className={invoiceSelect} disabled={tab === "apply" && !!editing} value={type} onChange={e=>setType(e.target.value as InvoiceType)}>
            {Object.entries(invoiceTypeLabels).map(([value,label])=><option key={value} value={value}>{label}</option>)}
          </select>
        </label>
        <InvoiceFields invoiceType={type} value={details} onChange={setDetails} showProfiles={tab === "apply"}/>
        <div className="flex gap-2"><Button type="submit" disabled={busy}>{tab === "profiles" ? "保存抬头" : "提交申请"}</Button>
          {editing && <Button type="button" variant="outline" onClick={()=>changeTab(tab)}>取消修改</Button>}</div>
      </form>
      {tab === "profiles" && !loading && !error && profiles.map(row => <article key={row.id} className={invoicePanel + " space-y-2"}>
        <h3 className="font-semibold">{row.details.title}</h3><p className="break-all text-sm">{invoiceTypeLabels[row.invoice_type]} · {row.details.email}</p>
        <div className="flex gap-2"><Button variant="outline" size="sm" onClick={()=>edit(row,"profiles")}>编辑</Button>
          <Button variant="outline" size="sm" disabled={busy} onClick={()=>run(async()=>{
            await invoiceApi.deleteProfile(row.id); if (editing === row.id) changeTab("profiles"); setRevision(v=>v+1)
          })}>删除抬头</Button></div>
      </article>)}
    </>}
  </main>
}
