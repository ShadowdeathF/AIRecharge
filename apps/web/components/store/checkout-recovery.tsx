"use client"

import { useEffect, useState } from "react"
import { useRouter } from "next/navigation"
import { useAuth } from "@/lib/context"
import { forgetCheckout, pendingCheckout, type CheckoutReceipt } from "@/lib/checkout-attempt"
import { request } from "@/services/api"

export function CheckoutRecovery() {
  const {user} = useAuth()
  const router = useRouter()
  const [receipt,setReceipt] = useState<CheckoutReceipt>()
  const [message,setMessage] = useState("")
  const [busy,setBusy] = useState(false)
  useEffect(()=>{
    function load() { setReceipt(pendingCheckout()); setMessage("") }
    load()
    window.addEventListener("checkout-receipt-change",load)
    return ()=>window.removeEventListener("checkout-receipt-change",load)
  },[user?.id])
  if (!receipt) return null
  async function lookup() {
    setBusy(true)
    try {
      const result = await request<{order_id:string}>("/orders/checkout-receipt",{method:"POST",body:JSON.stringify(receipt)})
      if (receipt) forgetCheckout(receipt.idempotency_key)
      router.push("/pay/"+encodeURIComponent(result.order_id))
    } catch (err) { setMessage(err instanceof Error ? err.message : "暂未取得订单，请稍后重试") }
    finally { setBusy(false) }
  }
  return <div className="space-y-2 rounded-lg border bg-card p-4 text-sm">
    <p>上次下单的结果待确认。</p>
    <button type="button" className="text-primary underline" disabled={busy} onClick={lookup}>找回上次订单</button>
    {message && <p role="status">{message}</p>}
  </div>
}
