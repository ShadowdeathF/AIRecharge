"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import { ArrowRight, Check, CheckCircle2, CircleAlert, Clock3, Copy, RefreshCw, Ticket, UserRoundCheck } from "lucide-react"
import { useLocale, useSiteConfig } from "@/lib/context"
import { request } from "@/services/api"
import { KcAuthorizationPanel } from "./kc-authorization-panel"

const stages = {
  not_started: ["待兑换", "Ready to redeem"],
  awaiting_authorization: ["待授权账号", "Account authorization needed"],
  authorization_expired: ["授权已过期", "Authorization expired"],
  authorization_rejected: ["账号授权未通过", "Authorization declined"],
  pending: ["充值处理中", "Processing subscription"],
  fulfilled: ["履约方已确认", "Delivery confirmed"],
  failed: ["兑换失败", "Redemption failed"],
} as const
type Status = keyof typeof stages
type RedemptionResult = { status: Status; fulfillmentMode?: "test"; finishedAt?: string; testSubscriptionOrder?: string }

async function readStatus(path: string, code: string, action: "result" | "redeem", signal?: AbortSignal) {
  const data = await request<RedemptionResult>(`${path}/${action}`, {
    method: "POST", body: JSON.stringify({ code }), cache: "no-store", redirect: "error", referrerPolicy: "no-referrer", signal,
  })
  if (typeof data?.status !== "string" || !Object.hasOwn(stages, data.status)) throw new Error("Invalid redemption status")
  const result: RedemptionResult = { status: data.status }
  if (action === "result" && (data.status === "fulfilled" || data.status === "failed")) {
    if (data.fulfillmentMode === "test") {
      result.fulfillmentMode = "test"
      const order = data.testSubscriptionOrder
      if (typeof order === "string" && order.length === 24 && /^SIM-SUB-[A-F0-9]{16}$/.test(order)) result.testSubscriptionOrder = order
    }
    if (typeof data.finishedAt === "string" && Number.isFinite(Date.parse(data.finishedAt))) result.finishedAt = data.finishedAt
  }
  return result
}

export function KcRedemption({ orderId, code, guest=false, number=1, total=1, onCopy }: {
  orderId: string; code: string; guest?: boolean; number?: number; total?: number; onCopy?: (text: string) => void
}) {
  const { locale } = useLocale()
  const { config } = useSiteConfig()
  const zh = locale === "zh"
  const [result, setResult] = useState<RedemptionResult | null>(null)
  const status = result?.status ?? null
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  const [reveal, setReveal] = useState(false)
  const [partner, setPartner] = useState<URL | null>(null)
  const active = useRef<AbortController | null>(null)
  const orderCard = useRef<HTMLElement>(null)
  const openButton = useRef<HTMLButtonElement>(null)
  const restoreButton = useRef(false)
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
      if (authorize && next.status === "not_started") {
        next = await readStatus(path, code, "redeem", controller.signal)
        if (next.status === "fulfilled" || next.status === "failed") next = await readStatus(path, code, "result", controller.signal)
      }
      if (controller.signal.aborted) return
      setResult(next)
      if (!authorize || !["awaiting_authorization", "authorization_expired", "authorization_rejected"].includes(next.status)) return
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
        if (!openingPartner) setResult(previous => previous?.status === "pending" ? previous : null)
      }
    } finally {
      if (active.current === controller) { active.current = null; setBusy(false) }
    }
  }, [path, code, zh])

  const closeAuthorization = useCallback(() => {
    const card = orderCard.current
    if (card && (card.contains(document.activeElement) || document.activeElement === document.body)) {
      restoreButton.current = true
      card.focus({ preventScroll: true })
    }
    setPartner(null)
    void run()
  }, [run])

  useEffect(() => {
    if (!restoreButton.current || partner || busy) return
    restoreButton.current = false
    if (document.activeElement === orderCard.current) openButton.current?.focus({ preventScroll: true })
  }, [partner, busy])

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
    function refresh() { if (!document.hidden) void run() }
    const firstCheck = window.setTimeout(refresh, 3000)
    const timer = window.setInterval(refresh, 12000)
    document.addEventListener("visibilitychange", refresh)
    return () => {
      window.clearTimeout(firstCheck)
      window.clearInterval(timer)
      document.removeEventListener("visibilitychange", refresh)
    }
  }, [run, status])

  const completed = status === "fulfilled"
  const attention = status === "authorization_expired" || status === "authorization_rejected" || status === "failed"
  const needsAccount = status === "not_started" || status === "awaiting_authorization" || status === "authorization_expired" || status === "authorization_rejected"
  const Icon = completed ? CheckCircle2 : attention ? CircleAlert : status === "pending" ? Clock3 : UserRoundCheck
  const demo = result?.fulfillmentMode === "test"
  const finishedAt = (completed || status === "failed") && result?.finishedAt
  const progress = completed ? 3 : status === "pending" || status === "failed" ? 2 : needsAccount ? 1 : 0
  const labels = zh ? ["卡密已发放", "确认账号", "充值结果"] : ["Code issued", "Confirm account", "Result"]
  const step = !status ? (error ? (zh ? "进度暂不可用" : "Status unavailable") : (zh ? "正在查询兑换进度" : "Checking status"))
    : completed && demo ? (zh ? "测试履约已完成" : "Test fulfillment complete")
    : status === "failed" && demo ? (zh ? "测试履约失败" : "Test fulfillment failed") : stages[status][zh ? 0 : 1]
  const unit = total > 1 ? (zh ? `第 ${number} 份 / 共 ${total} 份` : `Item ${number} of ${total}`) : (zh ? "充值进度" : "Redemption progress")
  const description = completed ? (demo ? (zh ? "测试履约方已回传成功结果，本次演示没有开通真实订阅。" : "The test partner confirmed success. No live subscription was activated.")
      : (zh ? "履约方已确认到账。请打开目标账号查看套餐及到期时间。" : "The provider confirmed delivery. Check your plan and expiry in the target account."))
    : status === "pending" ? (zh ? "账号已确认，正在等待履约结果。页面会自动更新，你也可以稍后从订单查看。" : "Account confirmed. This order updates automatically when the provider reports a result.")
    : status === "failed" ? (zh ? "履约方已返回失败结果。联系商家时请提供这笔订单的订单号。" : "The provider reported a failure. Give the seller this order number for assistance.")
    : needsAccount ? (attention ? (zh ? "请重新打开账号确认面板，核对接收订阅的账号后再提交。" : "Open account confirmation again and verify the account for this subscription.")
      : (zh ? "卡密已随订单发放。确认接收订阅的账号后，即可用这张卡开始充值。" : "Your code is ready. Confirm which account should receive the subscription to start redemption.")) : ""
  const support = config?.contact_email ? "mailto:" + config.contact_email :
    config?.contact_telegram?.startsWith("https://") ? config.contact_telegram : undefined
  return (
    <section ref={orderCard} tabIndex={-1} aria-label={unit} data-kc-status={status || "loading"} className="min-w-0 overflow-hidden rounded-2xl border border-border bg-background">
      <div className="flex items-center justify-between gap-2 border-b border-border bg-muted/35 px-4 py-2.5 text-xs text-muted-foreground sm:px-6">
        <span className="inline-flex items-center gap-2 font-medium text-foreground"><Ticket size={16} aria-hidden="true"/>{total > 1 ? unit : (zh ? "KC 兑换卡" : "KC redemption code")}</span>
        <div className="flex min-w-0 items-center gap-2">
          <code className="min-w-0 break-all text-right font-mono">{reveal ? code : "•••• " + code.slice(-4)}</code>
          <button type="button" aria-expanded={reveal} onClick={()=>setReveal(!reveal)} className="min-h-8 shrink-0 underline underline-offset-4">{reveal ? (zh ? "隐藏" : "Hide") : (zh ? "显示" : "Show")}</button>
          {onCopy && <button type="button" aria-label={zh ? "复制卡密" : "Copy code"} onClick={()=>onCopy(code)} className="grid size-8 shrink-0 place-items-center rounded-md hover:bg-muted"><Copy size={15} aria-hidden="true"/></button>}
        </div>
      </div>
      <div className="px-4 py-4 sm:px-6 sm:py-5">
        <ol aria-label={zh ? "充值步骤" : "Redemption steps"} className="mb-5 flex items-center">
          {labels.map((label, i) => {
            const done = i === 0 || i < progress
            const current = i === progress && progress > 0
            return <li key={label} aria-current={current ? "step" : undefined} className={`flex min-w-0 items-center ${i < 2 ? "flex-1" : ""}`}>
              <span className={`flex items-center gap-1.5 whitespace-nowrap text-xs ${current || done ? "font-semibold text-foreground" : "text-muted-foreground"}`}>
                <span aria-hidden="true" className={`grid size-5 shrink-0 place-items-center rounded-full text-[10px] tabular-nums ${done ? "bg-emerald-100 text-emerald-800 dark:bg-emerald-900 dark:text-emerald-200" : current ? "bg-primary text-primary-foreground" : "border border-border"}`}>
                  {done ? <Check size={12} strokeWidth={3}/> : i+1}
                </span>{label}
              </span>
              {i < 2 && <span aria-hidden="true" className={`mx-1.5 h-px flex-1 sm:mx-3 ${i < progress ? "bg-primary/35" : "bg-border"}`}/>}
            </li>
          })}
        </ol>
        {partner ? <KcAuthorizationPanel provider={partner} zh={zh} close={closeAuthorization}/> : <>
          <div className="flex items-center gap-2.5">
            <Icon size={23} aria-hidden="true" className={completed ? "text-emerald-600 dark:text-emerald-400" : attention ? "text-amber-700 dark:text-amber-400" : "text-primary"}/>
            <h4 role="status" className="text-xl font-semibold tracking-tight">{step}</h4>
          </div>
          {description && <p className="mt-2 text-sm leading-relaxed text-muted-foreground">{description}</p>}
          {finishedAt && <p className="mt-2 text-xs text-muted-foreground">{zh ? "完成时间" : "Completed"} <time dateTime={finishedAt}>{new Date(finishedAt).toLocaleString(zh ? "zh-CN" : "en-US")}</time></p>}
          {result?.testSubscriptionOrder && <dl className="mt-2 flex flex-wrap items-baseline gap-x-2 text-xs">
            <dt className="text-muted-foreground">{zh ? "测试上游单号" : "Test provider order"}</dt>
            <dd className="break-all font-mono">{result.testSubscriptionOrder}</dd>
          </dl>}
          {error && <p role="alert" className="mt-2 text-sm text-destructive">{error}</p>}
          <div className="mt-4 flex flex-wrap items-center gap-2 empty:hidden">
            {needsAccount && <button ref={openButton} type="button" disabled={busy} onClick={() => void run(true)}
              className="inline-flex min-h-11 w-full items-center justify-center gap-2 rounded-xl bg-primary px-5 text-sm font-semibold text-primary-foreground shadow-sm hover:bg-primary/90 disabled:opacity-50 sm:w-auto">
              {attention ? (zh ? "重新核对充值账号" : "Review account again") : (zh ? "核对充值账号" : "Review recipient")}<ArrowRight size={15} aria-hidden="true" />
            </button>}
            {status === "failed" && (support ? <a className="rounded-lg border px-3 py-2 text-sm font-medium" href={support} rel="noreferrer">{zh ? "联系商家" : "Contact seller"}</a>
              : onCopy && <button type="button" className="rounded-lg border px-3 py-2 text-sm font-medium" onClick={()=>onCopy(orderId)}>{zh ? "复制订单号" : "Copy order number"}</button>)}
            {!completed && (status || error) && <button type="button" onClick={() => void run()} disabled={busy} className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-lg px-2 text-sm text-muted-foreground hover:bg-muted disabled:opacity-50"><RefreshCw size={14} aria-hidden="true" />{zh ? "刷新进度" : "Refresh status"}</button>}
          </div>
        </>}
      </div>
    </section>
  )
}
