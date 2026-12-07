"use client"
import { useState } from "react"
import { useAccountData, ReadStatus, type PageData } from "@/components/store/account-data"
interface Callback { order_id:string; channel:string; reference:string; result:string; received_at:string }
export function PaymentCallbacks() {
  const [page,setPage]=useState(1)
  const rows=useAccountData<PageData<Callback>>("/admin/payment-channels/callbacks?page="+page)
  return <section className="space-y-2"><h2 className="font-semibold">支付核验记录</h2>
    {!rows.data ? <ReadStatus error={rows.error} retry={rows.refresh}/> : <>{rows.data.list.length===0 && <p className="text-sm text-muted-foreground">暂无已记录回调</p>}
    {rows.data.list.map(row=><div key={row.reference} className="break-all rounded-lg border p-3 text-sm"><strong>{row.result==="LATE_PAYMENT_REVIEW"?"逾期到账，待人工核实":row.result}</strong> · {row.channel} · {row.received_at}
      <p>订单 {row.order_id}　平台参考号 {row.reference}</p></div>)}
    {rows.data.pagination.total>50 && <div className="flex gap-3"><button disabled={page===1} onClick={()=>setPage(page-1)}>上一页</button><button disabled={page*50>=rows.data.pagination.total} onClick={()=>setPage(page+1)}>下一页</button></div>}</>}</section>
}
