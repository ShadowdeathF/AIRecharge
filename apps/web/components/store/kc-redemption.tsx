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
const milestoneLabels = {
  order_created: ["KC 兑换订单已创建", "KC redemption order created"],
  account_checked: ["账号资料已核对", "Account details checked"],
  payment_prepared: ["付款卡已选定", "Payment card selected"],
  upstream_order_created: ["卡台订阅订单已创建", "Subscription order accepted by the provider"],
  payment_succeeded: ["支付成功", "Payment succeeded"],
  payment_failed: ["支付失败", "Payment failed"],
  subscription_confirmed: ["订阅已确认", "Subscription confirmed"],
  subscription_failed: ["订阅失败", "Subscription failed"],
} as const
type Milestone = {stage: keyof typeof milestoneLabels; at: string}
type RedemptionResult = { status: Status; fulfillmentMode?: "test"; finishedAt?: string; testSubscriptionOrder?: string; progress?: Milestone[] }

function eventLabel(stage: Milestone["stage"], demo: boolean, zh: boolean) {
  if (demo && stage === "payment_succeeded") return zh ? "模拟支付成功" : "Test payment succeeded"
  if (demo && stage === "payment_failed") return zh ? "模拟支付失败" : "Test payment failed"
  if (demo && stage === "subscription_confirmed") return zh ? "测试订阅已确认" : "Test subscription confirmed"
  if (demo && stage === "subscription_failed") return zh ? "测试订阅失败" : "Test subscription failed"
  return milestoneLabels[stage][zh ? 0 : 1]
}

async function readStatus(path: string, code: string, action: "result" | "redeem", signal?: AbortSignal) {
  const data = await request<RedemptionResult>(`${path}/${action}`, {
    method: "POST", body: JSON.stringify({ code }), cache: "no-store", redirect: "error", referrerPolicy: "no-referrer", signal,
  })
  if (typeof data?.status !== "string" || !Object.hasOwn(stages, data.status)) throw new Error("Invalid redemption status")
  const result: RedemptionResult = { status: data.status }
  if (action === "result") {
    if (data.fulfillmentMode === "test") result.fulfillmentMode = "test"
    if (Array.isArray(data.progress)) {
      const seen = new Set<string>()
      result.progress = data.progress.filter(event => {
        if (!event || typeof event.stage !== "string" || !Object.hasOwn(milestoneLabels, event.stage) || seen.has(event.stage) ||
            typeof event.at !== "string" || !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?Z$/.test(event.at) ||
            !Number.isFinite(Date.parse(event.at))) return false
        seen.add(event.stage)
        return true
      }).sort((a,b) => Date.parse(a.at) - Date.parse(b.at))
    }
  }
  if (action === "result" && (data.status === "fulfilled" || data.status === "failed")) {
    if (data.fulfillmentMode === "test") {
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
  const [readFailed, setReadFailed] = useState(false)
  const [reveal, setReveal] = useState(false)
  const [partner, setPartner] = useState<URL | null>(null)
  const active = useRef<{controller: AbortController; background: boolean} | null>(null)
  const failures = useRef(0)
  const orderCard = useRef<HTMLElement>(null)
  const openButton = useRef<HTMLButtonElement>(null)
  const restoreButton = useRef(false)
  const path = guest ? `/orders/${encodeURIComponent(orderId)}/kc` : `/user/kc/orders/${encodeURIComponent(orderId)}`

  const run = useCallback(async (authorize = false, background = false) => {
    if (active.current) {
      if (background || !active.current.background) return
      active.current.controller.abort()
    }
    const controller = new AbortController()
    active.current = {controller, background}
    let timedOut = false
    const timeout = window.setTimeout(() => { timedOut = true; controller.abort() }, 20000)
    if (!background) { setBusy(true); setError("") }
    let openingPartner = false
    try {
      let next = await readStatus(path, code, "result", controller.signal)
      if (authorize && next.status === "not_started") {
        next = await readStatus(path, code, "redeem", controller.signal)
        if (next.status === "fulfilled" || next.status === "failed") next = await readStatus(path, code, "result", controller.signal)
      }
      if (controller.signal.aborted) return
      setResult(next)
      failures.current = 0
      setReadFailed(false)
      if (["pending", "fulfilled", "failed"].includes(next.status)) setPartner(null)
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
      if (active.current?.controller === controller && (!controller.signal.aborted || timedOut)) {
        if (openingPartner) setError(err instanceof Error && err.message ? err.message :
          (zh ? "暂时无法打开账号授权页，请稍后重试。" : "Authorization is unavailable. Try again later."))
        else {
          failures.current = Math.min(failures.current + 1, 4)
          setReadFailed(true)
        }
      }
    } finally {
      window.clearTimeout(timeout)
      if (active.current?.controller === controller) { active.current = null; if (!background) setBusy(false) }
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
    failures.current = 0
    setResult(null)
    setReadFailed(false)
    setPartner(null)
    setReveal(false)
    void run()
    return () => {
      active.current?.controller.abort()
      active.current = null
    }
  }, [run])

  useEffect(() => {
    if (status === "fulfilled" || status === "failed") return
    const poll = readFailed || status === "pending" || status === "awaiting_authorization" || Boolean(partner)
    let stopped = false
    let timer: number
    const baseDelay = Math.max(status === "pending" ? 2500 : 6000, total * 1100)
    function schedule() {
      window.clearTimeout(timer)
      if (!stopped && poll && !document.hidden) {
        const delay = Math.max(baseDelay, Math.min(60000, baseDelay * 2 ** failures.current))
        timer = window.setTimeout(refresh, delay + (number - 1) * 150)
      }
    }
    async function refresh() {
      if (!stopped && !document.hidden) await run(false, true)
      schedule()
    }
    function onVisible() {
      window.clearTimeout(timer)
      if (!document.hidden) void refresh()
    }
    function onShow(event: PageTransitionEvent) { if (event.persisted) onVisible() }
    schedule()
    document.addEventListener("visibilitychange", onVisible)
    window.addEventListener("pageshow", onShow)
    window.addEventListener("online", onVisible)
    return () => {
      stopped = true
      window.clearTimeout(timer)
      document.removeEventListener("visibilitychange", onVisible)
      window.removeEventListener("pageshow", onShow)
      window.removeEventListener("online", onVisible)
    }
  }, [run, status, readFailed, partner, total, number])

  const completed = status === "fulfilled"
  const attention = status === "authorization_expired" || status === "authorization_rejected" || status === "failed"
  const needsAccount = status === "not_started" || status === "awaiting_authorization" || status === "authorization_expired" || status === "authorization_rejected"
  const Icon = completed ? CheckCircle2 : attention ? CircleAlert : status === "pending" ? Clock3 : UserRoundCheck
  const demo = result?.fulfillmentMode === "test"
  const history = result?.progress
  const lastStage = history?.at(-1)?.stage
  const finishedAt = (completed || status === "failed") && result?.finishedAt
  const progress = completed ? 3 : status === "pending" || status === "failed" ? 2 : needsAccount ? 1 : 0
  const labels = zh ? ["卡密已发放", "确认账号", "充值结果"] : ["Code issued", "Confirm account", "Result"]
  const step = !status ? (readFailed ? (zh ? "进度暂不可用" : "Status unavailable") : (zh ? "正在查询兑换进度" : "Checking status"))
    : completed && demo ? (zh ? "测试履约已完成" : "Test fulfillment complete")
    : status === "failed" && demo ? (zh ? "测试履约失败" : "Test fulfillment failed")
    : status === "pending" && lastStage === "payment_failed" ? eventLabel(lastStage,demo,zh)
    : status === "pending" && lastStage === "payment_succeeded" ? (zh ? "等待订阅确认" : "Awaiting subscription confirmation")
    : status === "pending" && lastStage === "upstream_order_created" ? (zh ? "等待支付结果" : "Awaiting payment result")
    : status === "pending" && lastStage === "payment_prepared" ? (zh ? "等待卡台受理" : "Awaiting provider acceptance")
    : status === "pending" && lastStage === "account_checked" ? (zh ? "等待准备支付" : "Awaiting payment preparation")
    : stages[status][zh ? 0 : 1]
  const unit = total > 1 ? (zh ? `第 ${number} 份 / 共 ${total} 份` : `Item ${number} of ${total}`) : (zh ? "充值进度" : "Redemption progress")
  const description = completed ? (demo ? (zh ? "测试履约方已回传成功结果，本次演示没有开通真实订阅。" : "The test partner confirmed success. No live subscription was activated.")
      : (zh ? "履约方已确认到账。请打开目标账号查看套餐及到期时间。" : "The provider confirmed delivery. Check your plan and expiry in the target account."))
    : status === "pending" ? (zh ? "本单进度自动更新。" : "This order updates automatically.")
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
          {finishedAt && <p className="mt-2 text-xs text-muted-foreground">{zh ? "完成时间" : "Completed"} <time data-completion-time dateTime={finishedAt}>{new Date(finishedAt).toLocaleString(zh ? "zh-CN" : "en-US")}</time></p>}
          {result?.testSubscriptionOrder && <dl className="mt-2 flex flex-wrap items-baseline gap-x-2 text-xs">
            <dt className="text-muted-foreground">{zh ? "测试上游单号" : "Test provider order"}</dt>
            <dd className="break-all font-mono">{result.testSubscriptionOrder}</dd>
          </dl>}
          {history && history.length > 0 && <ol aria-label={zh ? "履约记录" : "Fulfillment history"} className="mt-4 space-y-0.5 border-t border-border pt-3">
            {history.map(({stage,at}) => {
              const failed = stage === "payment_failed" || stage === "subscription_failed"
              const Mark = failed ? CircleAlert : CheckCircle2
              return <li key={stage} data-kc-stage={stage} className="flex min-w-0 items-baseline gap-2 rounded py-1 text-sm">
                <Mark aria-hidden="true" size={15} className={`shrink-0 self-center ${failed ? "text-destructive" : "text-emerald-700 dark:text-emerald-400"}`}/>
                <span>{eventLabel(stage,demo,zh)}</span>
                <time dateTime={at} className="ml-auto shrink-0 text-xs tabular-nums text-muted-foreground"
                  title={new Date(at).toLocaleString(zh ? "zh-CN" : "en-US")}>{new Date(at).toLocaleTimeString(zh ? "zh-CN" : "en-US", {hour12:false})}</time>
              </li>
            })}
          </ol>}
          {readFailed && <p role="alert" className="mt-2 text-sm text-amber-800 dark:text-amber-300">{zh ? "暂时无法确认兑换状态，正在自动重试。" : "Connection interrupted. Retrying automatically."}</p>}
          {error && <p role="alert" className="mt-2 text-sm text-destructive">{error}</p>}
          <div className="mt-4 flex flex-wrap items-center gap-2 empty:hidden">
            {needsAccount && <button ref={openButton} type="button" disabled={busy} onClick={() => void run(true)}
              className="inline-flex min-h-11 w-full items-center justify-center gap-2 rounded-xl bg-primary px-5 text-sm font-semibold text-primary-foreground shadow-sm hover:bg-primary/90 disabled:opacity-50 sm:w-auto">
              {attention ? (zh ? "重新核对充值账号" : "Review account again") : (zh ? "核对充值账号" : "Review recipient")}<ArrowRight size={15} aria-hidden="true" />
            </button>}
            {status === "failed" && (support ? <a className="rounded-lg border px-3 py-2 text-sm font-medium" href={support} rel="noreferrer">{zh ? "联系商家" : "Contact seller"}</a>
              : onCopy && <button type="button" className="rounded-lg border px-3 py-2 text-sm font-medium" onClick={()=>onCopy(orderId)}>{zh ? "复制订单号" : "Copy order number"}</button>)}
            {!completed && status !== "failed" && (status || error || readFailed) && <button type="button" onClick={() => void run()} disabled={busy} className="inline-flex min-h-10 items-center justify-center gap-1.5 rounded-lg px-2 text-sm text-muted-foreground hover:bg-muted disabled:opacity-50"><RefreshCw size={14} aria-hidden="true" />{zh ? "刷新进度" : "Refresh status"}</button>}
          </div>
        </>}
      </div>
    </section>
  )
}
