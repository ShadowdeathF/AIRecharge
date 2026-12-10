"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import { ArrowRight, CheckCircle2, CircleAlert, Clock3, Copy, RefreshCw, Ticket } from "lucide-react"
import { useLocale, useSiteConfig } from "@/lib/context"
import { request } from "@/services/api"
import { KcAuthorizationDialog } from "./kc-authorization-dialog"

const stages = {
  not_started: ["待兑换", "Ready to redeem"],
  awaiting_authorization: ["待授权账号", "Account authorization needed"],
  authorization_expired: ["授权已过期", "Authorization expired"],
  authorization_rejected: ["账号授权未通过", "Authorization declined"],
  pending: ["充值处理中", "Processing subscription"],
  fulfilled: ["权益已到账", "Subscription delivered"],
  failed: ["兑换失败", "Redemption failed"],
} as const
type Status = keyof typeof stages

async function readStatus(path: string, code: string, action: "result" | "redeem", signal?: AbortSignal) {
  const data = await request<{ status: Status }>(`${path}/${action}`, {
    method: "POST", body: JSON.stringify({ code }), cache: "no-store", redirect: "error", referrerPolicy: "no-referrer", signal,
  })
  if (typeof data?.status !== "string" || !Object.hasOwn(stages, data.status)) throw new Error("Invalid redemption status")
  return data.status
}

export function KcRedemption({ orderId, code, guest=false, number=1, total=1, onCopy }: {
  orderId: string; code: string; guest?: boolean; number?: number; total?: number; onCopy?: (text: string) => void
}) {
  const { locale } = useLocale()
  const { config } = useSiteConfig()
  const zh = locale === "zh"
  const [status, setStatus] = useState<Status | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  const [reveal, setReveal] = useState(false)
  const [partner, setPartner] = useState<URL | null>(null)
  const active = useRef<AbortController | null>(null)
  const path = guest ? `/orders/${encodeURIComponent(orderId)}/kc` : `/user/kc/orders/${encodeURIComponent(orderId)}`

  const run = useCallback(async (authorize = false) => {
    if (active.current) return
    const controller = new AbortController()
    active.current = controller
    setBusy(true)
    setError("")
    let openingPartner = false
    try {
      let next = await readStatus(path, code, "result", controller.signal)
      if (authorize && next === "not_started") next = await readStatus(path, code, "redeem", controller.signal)
      if (controller.signal.aborted) return
      setStatus(next)
      if (!authorize || !["awaiting_authorization", "authorization_expired", "authorization_rejected"].includes(next)) return
      openingPartner = true
      const data = await request<{ authorizationUrl: string }>(`${path}/authorization`, {
        method: "POST", body: JSON.stringify({ code }), cache: "no-store", redirect: "error", referrerPolicy: "no-referrer", signal: controller.signal,
      })
      const url = new URL(data.authorizationUrl)
      const local = url.protocol === "http:" && url.hostname === "127.0.0.1" && location.hostname === "127.0.0.1"
      if (!(url.protocol === "https:" || local) ||
          url.username || url.password || url.search || !/^#[A-Za-z0-9_-]{43}$/.test(url.hash)) throw new Error()
      if (!controller.signal.aborted) setPartner(url)
    } catch (err) {
      if (!controller.signal.aborted) {
        const fallback = openingPartner
          ? (zh ? "暂时无法打开账号授权页，请稍后重试。" : "Authorization is unavailable. Try again later.")
          : (zh ? "暂时无法确认兑换状态，请重新查询。" : "Status is unavailable. Check again.")
        setError(openingPartner && err instanceof Error && err.message ? err.message : fallback)
        if (!openingPartner) setStatus(null)
      }
    } finally {
      if (active.current === controller) { active.current = null; setBusy(false) }
    }
  }, [path, code, zh])

  const closeAuthorization = useCallback(() => {
    setPartner(null)
    void run()
  }, [run])

  useEffect(() => {
    void run()
    const onShow = (e: PageTransitionEvent) => { if (e.persisted) void run() }
    window.addEventListener("pageshow", onShow)
    return () => {
      active.current?.abort()
      active.current = null
      window.removeEventListener("pageshow", onShow)
    }
  }, [run])

  useEffect(() => {
    if (status !== "pending") return
    const timer = window.setInterval(() => { if (!document.hidden) void run() }, 15000)
    return () => window.clearInterval(timer)
  }, [run, status])

  const completed = status === "fulfilled"
  const attention = status === "authorization_expired" || status === "authorization_rejected" || status === "failed"
  const needsAccount = status === "not_started" || status === "awaiting_authorization" || status === "authorization_expired" || status === "authorization_rejected"
  const Icon = completed ? CheckCircle2 : attention ? CircleAlert : status === "pending" ? Clock3 : Ticket
  const step = status === null ? (zh ? "正在查询兑换进度" : "Checking status") : stages[status][zh ? 0 : 1]
  const unit = total > 1 ? (zh ? `第 ${number} 份 · 共 ${total} 份` : `Item ${number} of ${total}`) : (zh ? "兑换进度" : "Redemption progress")
  const description = completed ? (zh ? "请重新登录目标账号，核对订阅套餐及到期时间。" : "Sign in again to check your plan and expiry date.")
    : status === "pending" ? (zh ? "已提交，将自动更新到账结果。可以关闭页面，稍后回到这笔订单。" : "We’ll update this result automatically. You can also return to this order later.")
    : status === "failed" ? (zh ? "联系商家时请提供订单号，以便核对本次兑换。" : "Give the seller your order number to review this redemption.")
    : needsAccount ? (attention ? (zh ? "请在授权页重新核对目标账号，再继续这笔兑换。" : "Reconfirm the target account to continue this redemption.")
      : (zh ? "核对接收订阅的账号，完成授权后可回到这里查看进度。" : "Confirm the account for this subscription, then return here for updates.")) : ""
  const support = config?.contact_email ? "mailto:" + config.contact_email :
    config?.contact_telegram?.startsWith("https://") ? config.contact_telegram : undefined
  return (
    <section aria-label={unit} className="overflow-hidden rounded-xl border border-border bg-background">
      {partner && <KcAuthorizationDialog provider={partner} zh={zh} close={closeAuthorization}/>}
      <div className="flex items-start gap-3 p-4 sm:p-5">
        <span className={`grid size-9 shrink-0 place-items-center rounded-lg ${completed ? "bg-emerald-100 text-emerald-800" : attention ? "bg-amber-100 text-amber-900" : "bg-accent text-primary"}`}><Icon aria-hidden="true" size={18} /></span>
        <div className="min-w-0 flex-1">
          <p className="text-xs text-muted-foreground">{unit}</p>
          <h4 role="status" className="mt-1 text-base font-semibold">{!status && error ? (zh ? "进度暂不可用" : "Status unavailable") : step}</h4>
          {description && <p className="mt-1 text-sm leading-relaxed text-muted-foreground">{description}</p>}
          {error && <p role="alert" className="mt-2 text-sm text-destructive">{error}</p>}
          <div className="mt-3 flex flex-wrap items-center gap-2 empty:hidden">
            {needsAccount && <button type="button" disabled={busy} onClick={() => void run(true)}
              className="inline-flex min-h-10 items-center gap-2 rounded-lg bg-primary px-4 text-sm font-medium text-primary-foreground hover:bg-primary/90 disabled:opacity-50">
              {attention ? (zh ? "重新授权充值账号" : "Authorize again") : (zh ? "授权充值账号" : "Authorize account")}<ArrowRight size={15} aria-hidden="true" />
            </button>}
            {status === "failed" && (support ? <a className="rounded-lg border px-3 py-2 text-sm font-medium" href={support} rel="noreferrer">{zh ? "联系商家" : "Contact seller"}</a>
              : onCopy && <button type="button" className="rounded-lg border px-3 py-2 text-sm font-medium" onClick={()=>onCopy(orderId)}>{zh ? "复制订单号" : "Copy order number"}</button>)}
            {!completed && (status || error) && <button type="button" onClick={() => void run()} disabled={busy} className="inline-flex min-h-10 items-center gap-1.5 rounded-lg px-2 text-sm text-muted-foreground hover:bg-muted disabled:opacity-50"><RefreshCw size={14} aria-hidden="true" />{zh ? "刷新进度" : "Refresh status"}</button>}
          </div>
        </div>
      </div>
      <div className="flex flex-wrap items-center gap-x-3 gap-y-2 border-t border-border bg-muted/30 px-4 py-2 text-xs text-muted-foreground">
        <span>{zh ? "卡密" : "Code"}</span><code className="min-w-0 break-all font-mono">{reveal ? code : "•••• " + code.slice(-4)}</code>
        <button type="button" aria-expanded={reveal} onClick={()=>setReveal(!reveal)} className="min-h-8 underline underline-offset-4">{reveal ? (zh ? "隐藏" : "Hide") : (zh ? "显示" : "Show")}</button>
        {onCopy && <button type="button" onClick={()=>onCopy(code)} className="ml-auto inline-flex min-h-8 items-center gap-1"><Copy size={13} aria-hidden="true"/>{zh ? "复制卡密" : "Copy code"}</button>}
      </div>
    </section>
  )
}
