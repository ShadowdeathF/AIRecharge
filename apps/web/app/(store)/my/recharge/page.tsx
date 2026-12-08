"use client"

import { useState } from "react"
import { useRouter } from "next/navigation"
import { useRequireAuth } from "@/lib/hooks"
import { rechargeQuote } from "@/lib/recharge-money"
import { checkoutAttempt } from "@/lib/checkout-attempt"
import { detectPaymentDevice } from "@/lib/utils"
import { request } from "@/services/api"
import { InvoiceFields } from "@/components/store/invoice-fields"
import { type InvoiceDetails, emptyInvoiceDetails } from "@/services/invoice-api"
import type { PaymentChannelItem } from "@/types"
import { AccountLinks, WalletFigures, ReadStatus, useAccountData, fieldStyle, primaryStyle, type Wallet, type WalletConfig } from "@/components/store/account-data"

export default function RechargePage() {
  const user = useRequireAuth()
  const router = useRouter()
  const wallet = useAccountData<Wallet>("/wallet")
  const config = useAccountData<WalletConfig>("/wallet/config")
  const channels = useAccountData<PaymentChannelItem[]>("/payment-channels")
  const [amount,setAmount] = useState("")
  const [type,setType] = useState("NONE")
  const [details,setDetails] = useState<InvoiceDetails>(emptyInvoiceDetails)
  const [method,setMethod] = useState("")
  const [pending,setPending] = useState(false)
  const [error,setError] = useState("")
  const [created,setCreated] = useState<{order:{id:string;actual_amount:number;payment_method:string};credited_amount:number;surcharge_amount:number}>()
  if (!user) return null
  const rules = config.data
  const rate = type === "SPECIAL" ? rules?.special_rate : type === "NORMAL" ? rules?.normal_rate : 0
  const quote = rechargeQuote(amount,rate ?? 0)
  const available = channels.data?.filter(c=>c.is_enabled && ["alipay","wechat","mock"].includes(c.channel_code)) || []
  const chosen = method || available[0]?.channel_code || ""

  async function submit(e:React.FormEvent) {
    e.preventDefault()
    if (pending || !quote || !chosen) return
    setPending(true); setError("")
    const payload = {amount:quote.amount,invoice_type:type,invoice_info:type==="NONE" ? {} : details,payment_method:chosen,device:detectPaymentDevice()}
    try {
      const attempt = await checkoutAttempt("recharge",[user?.id,payload])
      setCreated(await request<NonNullable<typeof created>>("/wallet/recharges",{method:"POST",body:JSON.stringify({...payload,idempotency_key:attempt.key})}))
      attempt.complete()
    } catch (err) { setError(err instanceof Error ? err.message : "充值订单创建失败") }
    finally { setPending(false) }
  }
  return <main className="mx-auto max-w-3xl space-y-5"><h1 className="text-2xl font-bold">账户充值</h1><AccountLinks/>
    {wallet.data && <WalletFigures wallet={wallet.data}/>}
    {!rules ? <ReadStatus error={config.error} retry={config.refresh}/> : !rules.enabled ? <p>账户充值尚未开启</p>
    : created ? <section className="space-y-3 rounded-lg border bg-card p-5"><h2 className="font-semibold">核对充值订单</h2>
      <p>到账 ¥{created.credited_amount}　开票加价 ¥{created.surcharge_amount}　实付 ¥{created.order.actual_amount}</p>
      <button className={primaryStyle} onClick={()=>router.push("/pay/"+created.order.id+"?method="+created.order.payment_method)}>前往支付</button></section>
    : <form onSubmit={submit} className="space-y-5 rounded-lg border bg-card p-5">
      <fieldset><legend className="mb-2 font-semibold">充值到账金额</legend><div className="mb-3 flex flex-wrap gap-2">
        {rules.quick_amounts.map(n=><button type="button" key={n} className={"rounded-lg border px-3 py-2 "+(amount===String(n)?"border-primary text-primary":"")} onClick={()=>setAmount(String(n))}>¥{n}</button>)}</div>
        <label>自定义金额（元）<input className={fieldStyle} required type="number" step=".01" min={rules.min_amount} max={rules.max_amount} value={amount} onChange={e=>setAmount(e.target.value)}/></label>
        <p className="text-xs text-muted-foreground">单笔 ¥{rules.min_amount} 至 ¥{rules.max_amount}</p></fieldset>
      <label className="block">发票类型<select className={fieldStyle} value={type} onChange={e=>setType(e.target.value)}>
        <option value="NONE">无需发票</option><option value="NORMAL">增值税普通发票</option><option value="SPECIAL">增值税专用发票</option></select></label>
      <InvoiceFields invoiceType={type} value={details} onChange={setDetails}/>
      <label className="block">支付方式<select required className={fieldStyle} value={chosen} onChange={e=>setMethod(e.target.value)}>
        {!available.length && <option value="">暂无可用支付渠道</option>}{available.map(c=><option key={c.channel_code} value={c.channel_code}>{c.channel_name}</option>)}</select></label>
      {channels.error && <ReadStatus error={channels.error} retry={channels.refresh}/>}
      <dl className="space-y-2 border-t pt-3">{[["到账余额",quote?.amount],["开票加价",quote?.surcharge],["实际支付金额",quote?.total]].map(([label,value])=><div className="flex justify-between" key={label}><dt>{label}</dt><dd>{value?"¥"+value:"—"}</dd></div>)}</dl>
      {error && <p role="alert" className="text-destructive">{error}</p>}
      <button className={primaryStyle} disabled={pending || !chosen || !quote}>{pending?"正在创建订单…":"立即充值"}</button>
    </form>}</main>
}
