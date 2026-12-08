"use client"

import { useState, type FormEvent } from "react"
import { request } from "@/services/api"

export function GuestReceiptRecovery({ orderId }: { orderId: string }) {
  const [email,setEmail] = useState("")
  const [sending,setSending] = useState(false)
  const [result,setResult] = useState("")
  async function recover(event: FormEvent) {
    event.preventDefault()
    setSending(true)
    setResult("")
    try {
      await request(`/orders/${orderId}/receipt-email`, {method:"POST",body:JSON.stringify({email})})
      setResult("如果订单号和下单邮箱匹配，收据将发送到该邮箱。")
    } catch { setResult("暂时无法申请收据，请稍后重试。") }
    finally { setSending(false) }
  }
  return <details className="rounded-lg border border-border bg-card p-4 text-sm">
    <summary className="cursor-pointer font-medium">在其他设备上找回游客订单</summary>
    <form onSubmit={recover} className="mt-3 space-y-3">
      <label className="block">下单邮箱
        <input type="email" autoComplete="email" required maxLength={254} value={email}
          onChange={e=>setEmail(e.target.value)} className="mt-1 block w-full rounded-md border bg-background p-2"/>
      </label>
      <button type="submit" disabled={sending} className="rounded-md bg-primary px-3 py-2 text-primary-foreground disabled:opacity-50">发送专属收据</button>
      {result && <p role="status">{result}</p>}
    </form>
  </details>
}
