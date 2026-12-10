"use client"

import Link from "next/link"
import { useEffect, useState, type FormEvent } from "react"
import { useRouter } from "next/navigation"
import { Ticket, ArrowRight } from "lucide-react"
import { useAuth, useLocale } from "@/lib/context"
import { request } from "@/services/api"
import { KcRedemption } from "@/components/store/kc-redemption"

type Match = { orderId: string; title: string; spec: string }

export default function RedeemPage() {
  const { user, authLoaded } = useAuth()
  const { locale } = useLocale()
  const zh = locale === "zh"
  const router = useRouter()
  const [code, setCode] = useState("")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  const [found, setFound] = useState<{ match: Match; code: string; owner: string }>()
  const enabled = process.env.NEXT_PUBLIC_KC_REDEMPTION_ENABLED === "true"
  const result = found?.owner === user?.id ? found : undefined

  useEffect(() => {
    // The browser may discard the form while authorization takes place. Only keep the order ID in history.
    const previous = new URL(window.location.href).searchParams.get("order")
    if (previous && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(previous))
      router.replace(`/order/query?orderId=${encodeURIComponent(previous)}`)
  }, [router])

  async function lookup(event: FormEvent) {
    event.preventDefault()
    if (!user || busy) return
    const normalized = code.trim().toUpperCase()
    if (!/^KC-[A-HJ-NP-Z2-9]{26}$/.test(normalized)) {
      setError(zh ? "请输入完整的 KC 兑换码，包含开头的 KC-。" : "Enter the full code, including KC-.")
      return
    }
    setBusy(true)
    setError("")
    try {
      const match = await request<Match>("/user/kc/lookup", { method: "POST", body: JSON.stringify({ code: normalized }), cache: "no-store" })
      setFound({ match, code: normalized, owner: user.id })
      window.history.replaceState(window.history.state, "", `/redeem?order=${encodeURIComponent(match.orderId)}`)
      setCode("")
    } catch (reason) {
      setError(reason instanceof Error ? reason.message : (zh ? "查询失败，请重试。" : "Lookup failed. Try again."))
    } finally { setBusy(false) }
  }

  return <section className="mx-auto max-w-2xl space-y-6 py-4">
    <header><Ticket className="mb-3 text-primary" aria-hidden="true"/><h1 className="text-3xl font-bold">{zh ? "兑换中心" : "Redeem a code"}</h1>
      <p className="mt-2 text-muted-foreground">{zh ? "输入在本商城购买的 KC 兑换码，核对商品后继续兑换。" : "Enter a KC code purchased here, then review the product and continue."}</p></header>
    <div className="rounded-2xl border bg-card p-5 sm:p-7">
      {!enabled ? <p>{zh ? "商城暂未开放兑换。" : "Redemption is unavailable."}</p> :
        !authLoaded ? <p role="status">{zh ? "正在读取账号…" : "Loading account…"}</p> :
        !user ? <Link className="store-primary-button" href="/login?redirect=%2Fredeem">{zh ? "登录下单账号" : "Sign in to the purchasing account"}</Link> :
        result ? <div className="space-y-4"><h2 className="text-xl font-semibold">{result.match.title}</h2>
          <p className="text-sm text-muted-foreground">{result.match.spec}　{zh ? "兑换码尾号" : "Code ending in"} {result.code.slice(-4)}</p>
          <KcRedemption orderId={result.match.orderId} code={result.code}/>
          <div className="flex flex-wrap gap-5 text-sm"><Link className="text-primary underline" href={`/order/query?orderId=${encodeURIComponent(result.match.orderId)}`}>{zh ? "打开原订单" : "View order"}</Link>
          <button onClick={()=>{setFound(undefined);setError("");window.history.replaceState(window.history.state, "", "/redeem")}}>{zh ? "使用其他兑换码" : "Use another code"}</button></div></div> :
        <form onSubmit={lookup} className="space-y-4"><label htmlFor="redemption-code" className="block font-semibold">{zh ? "兑换码" : "Redemption code"}</label>
          <input id="redemption-code" required autoComplete="off" spellCheck={false} disabled={busy} className="w-full rounded-lg border bg-background px-3 py-3 font-mono" placeholder="KC-…" value={code} onChange={e=>{setCode(e.target.value);setError("")}}/>
          {error && <p role="alert" className="text-sm text-destructive">{error}</p>}
          <button disabled={busy} className="store-primary-button">{busy ? (zh ? "查询中…" : "Checking…") : (zh ? "识别兑换码" : "Check code")} <ArrowRight size={16}/></button></form>}
    </div>
    <p className="text-sm text-muted-foreground">{zh ? "游客购买或找不到兑换码？" : "Guest purchase or missing code?"} <Link className="text-primary underline" href="/order/query">{zh ? "从订单找回并兑换" : "Recover your order"}</Link></p>
  </section>
}
