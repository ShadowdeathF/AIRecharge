"use client"
import { useState } from "react"
import { useRequireAuth } from "@/lib/hooks"
import { AccountLinks, ReadStatus, useAccountData, type PageData } from "@/components/store/account-data"

interface Entry { transaction_no:string; transaction_type:string; amount:number; balance_before:number; balance_after:number; business_order_id:string; created_at:string; remark:string }
const labels:Record<string,string> = {RECHARGE:"充值到账",PURCHASE:"商品消费",SPEND:"商品消费",REFUND:"订单退款",FREEZE:"余额冻结",UNFREEZE:"余额解冻",ADJUST:"管理员调整"}

export default function Transactions() {
  const user = useRequireAuth()
  const [page,setPage] = useState(1)
  const rows = useAccountData<PageData<Entry>>("/wallet/transactions?page="+page+"&page_size=20")
  if (!user) return null
  return <main className="mx-auto max-w-3xl"><h1 className="text-2xl font-bold">资金明细</h1><AccountLinks/>
    {!rows.data ? <ReadStatus error={rows.error} retry={rows.refresh}/> : <section className="space-y-3">{rows.data.list.length === 0 && <p>暂无资金流水</p>}
    {rows.data.list.map(row=><article className="rounded-lg border bg-card p-4" key={row.transaction_no}>
      <header className="flex justify-between"><strong>{labels[row.transaction_type] || row.transaction_type}</strong><b>¥{Number(row.amount).toFixed(2)}</b></header>
      <p className="my-2 text-sm">可用余额　¥{Number(row.balance_before).toFixed(2)} → ¥{Number(row.balance_after).toFixed(2)}</p>
      <p className="break-all text-xs text-muted-foreground">流水号 {row.transaction_no} · 关联业务 {row.business_order_id} · {row.created_at}</p>
      {row.remark && <p className="text-sm">{row.remark}</p>}</article>)}
    <div className="flex justify-between"><button disabled={page===1} onClick={()=>setPage(page-1)}>上一页</button>
    <span>第 {page} 页</span><button disabled={page*20>=rows.data.pagination.total} onClick={()=>setPage(page+1)}>下一页</button></div></section>}</main>
}
