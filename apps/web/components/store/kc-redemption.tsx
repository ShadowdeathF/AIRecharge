"use client"

import { useState } from "react"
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

export function KcRedemption({ orderId, code }: { orderId: string; code: string }) {
  const { locale } = useLocale()
  const zh = locale === "zh"
  const [status, setStatus] = useState<Status | null>(null)
  const [busy, setBusy] = useState(false)
  const [uncertain, setUncertain] = useState(false)

  async function submit(action: "result" | "redeem") {
    if (busy) return
    setBusy(true)
    try {
      const data = await request<{ status: Status }>(
        `/user/kc/orders/${encodeURIComponent(orderId)}/${action}`,
        { method: "POST", body: JSON.stringify({ code }), cache: "no-store", redirect: "error", referrerPolicy: "no-referrer" },
      )
      if (typeof data?.status !== "string" || !Object.prototype.hasOwnProperty.call(labels, data.status)) {
        throw new Error("Invalid redemption status")
      }
      setStatus(data.status)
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
      {status !== "fulfilled" && (
        <button type="button" disabled={busy} onClick={() => submit("result")}
          className="rounded-md border border-border px-3 py-2 font-medium text-foreground hover:bg-accent disabled:opacity-50">
          {busy ? (zh ? "请稍候…" : "Please wait…") : (zh ? "查看兑换状态" : "Check redemption status")}
        </button>
      )}
    </div>
  )
}
