"use client"

import { useEffect, useState } from "react"
import { useLocale } from "@/lib/context"
import { request } from "@/services/api"

const labels = {
  not_started: ["尚未申请兑换。", "Redemption has not been requested."],
  awaiting_authorization: ["等待履约方验证账号授权。", "Waiting for the provider to verify account authorization."],
  authorization_expired: ["账号授权已过期，请重新授权后查询。", "Account authorization expired. Authorize again and check the status."],
  authorization_rejected: ["账号授权未通过，请检查后重新授权。", "Account authorization was rejected. Check your account and authorize again."],
  pending: ["已提交，等待履约方确认。", "Submitted. Waiting for the provider to confirm."],
  fulfilled: ["履约方已确认权益到账。", "The provider confirmed your entitlement."],
  failed: ["履约方已确认兑换失败，请联系商家。", "The provider confirmed the redemption failed. Contact the seller."],
}
type Status = keyof typeof labels

async function redemptionStatus(orderId: string, code: string, action: "result" | "redeem") {
  const data = await request<{ status: Status }>(`/user/kc/orders/${encodeURIComponent(orderId)}/${action}`,
    { method: "POST", body: JSON.stringify({ code }), cache: "no-store", redirect: "error", referrerPolicy: "no-referrer" })
  if (typeof data?.status !== "string" || !Object.hasOwn(labels, data.status)) throw new Error("Invalid redemption status")
  return data.status
}

export function KcRedemption({ orderId, code }: { orderId: string; code: string }) {
  const { locale } = useLocale()
  const zh = locale === "zh"
  const [status, setStatus] = useState<Status | null>(null)
  const [busy, setBusy] = useState(false)
  const [uncertain, setUncertain] = useState(false)
  const [authorizationError, setAuthorizationError] = useState("")

  useEffect(() => {
    let active = true
    async function refresh() {
      try {
        const next = await redemptionStatus(orderId, code, "result")
        if (active) setStatus(next)
      } catch { /* The customer can retry using the status button. */ }
    }
    // A hosted partner returns to the order via browser history. Also handle the back-forward cache.
    const navigation = performance.getEntriesByType("navigation")[0] as PerformanceNavigationTiming | undefined
    if (navigation?.type === "back_forward") void refresh()
    const onShow = (event: PageTransitionEvent) => { if (event.persisted) void refresh() }
    window.addEventListener("pageshow", onShow)
    return () => { active = false; window.removeEventListener("pageshow", onShow) }
  }, [orderId, code])

  async function authorize() {
    if (busy) return
    setBusy(true)
    setAuthorizationError("")
    try {
      if (status === null) {
        let next = await redemptionStatus(orderId, code, "result")
        if (next === "not_started") next = await redemptionStatus(orderId, code, "redeem")
        setStatus(next)
        setUncertain(false)
        if (!["awaiting_authorization", "authorization_expired", "authorization_rejected"].includes(next)) return
      }
      const data = await request<{ authorizationUrl: string }>(`/user/kc/orders/${encodeURIComponent(orderId)}/authorization`,
        { method: "POST", body: JSON.stringify({ code }), cache: "no-store", redirect: "error" })
      const url = new URL(data.authorizationUrl)
      if (!(url.protocol === "https:" || (url.protocol === "http:" && url.hostname === "127.0.0.1")) ||
          url.username || url.password || !/^#[A-Za-z0-9_-]{43}$/.test(url.hash)) throw new Error("Invalid authorization URL")
      window.location.assign(url.href)
    } catch (err) {
      setAuthorizationError(err instanceof Error ? err.message : (zh ? "授权入口暂不可用，请重试。" : "Authorization is unavailable. Try again."))
    } finally { setBusy(false) }
  }

  async function submit(action: "result" | "redeem") {
    if (busy) return
    setBusy(true)
    try {
      setAuthorizationError("")
      setStatus(await redemptionStatus(orderId, code, action))
      setUncertain(false)
    } catch {
      setStatus(null)
      setUncertain(true)
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="mb-2 flex flex-wrap items-center gap-2 text-xs">
      <span role="status" className="text-muted-foreground">
        {uncertain ? (zh ? "暂时无法确认兑换状态，请重新查询。" : "Status is unavailable. Check again.")
          : status && labels[status][zh ? 0 : 1]}
      </span>
      {status === "not_started" && (
        <button type="button" disabled={busy} onClick={() => submit("redeem")}
          className="rounded-md bg-primary px-3 py-2 font-medium text-primary-foreground hover:bg-primary/90 disabled:opacity-50">
          {zh ? "申请兑换" : "Request redemption"}
        </button>
      )}
      {((status === null && !uncertain) || status === "awaiting_authorization" || status === "authorization_expired" || status === "authorization_rejected") && (
        <button type="button" disabled={busy} onClick={authorize}
          className="rounded-md bg-primary px-3 py-2 font-medium text-primary-foreground disabled:opacity-50">
          {status === null ? (zh ? "兑换并授权账号" : "Redeem and authorize") :
            status === "awaiting_authorization" ? (zh ? "授权充值账号" : "Authorize account") : (zh ? "重新授权充值账号" : "Authorize account again")}
        </button>
      )}
      {authorizationError && <span role="alert" className="text-destructive">{authorizationError}</span>}
      {status === "fulfilled" && <span className="text-muted-foreground">{zh ? "请重新登录目标账号以刷新登录会话，再核对订阅套餐和到期时间。" : "Sign in to the target account again, then check the subscription and expiry date."}</span>}
      {status !== "fulfilled" && (
        <button type="button" disabled={busy} onClick={() => submit("result")}
          className="rounded-md border border-border px-3 py-2 font-medium text-foreground hover:bg-accent disabled:opacity-50">
          {busy ? (zh ? "请稍候…" : "Please wait…") : (zh ? "查看兑换状态" : "Check redemption status")}
        </button>
      )}
    </div>
  )
}
