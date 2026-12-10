"use client"

import { useEffect, useId, useRef, useState } from "react"
import { X } from "lucide-react"
import { lockPageScroll } from "@/lib/dialog-focus"

function permitsEmbed(provider: URL) {
  if (window.location.origin === "http://127.0.0.1:3103" && provider.origin === "http://127.0.0.1:3091") return true
  if (provider.protocol !== "https:" || provider.origin === window.location.origin) return false
  return (process.env.NEXT_PUBLIC_KC_EMBED_ORIGINS || "").split(",").some(entry => entry.trim() === provider.origin)
}

export function KcAuthorizationDialog({ provider, zh, close }: { provider: URL; zh: boolean; close: () => void }) {
  const dialog = useRef<HTMLDialogElement>(null)
  const frame = useRef<HTMLIFrameElement>(null)
  const title = useId()
  const embed = permitsEmbed(provider)
  const [loading, setLoading] = useState<"loading" | "ready" | "timeout">("loading")
  const [frameHeight, setFrameHeight] = useState(448)

  useEffect(() => {
    const element = dialog.current
    if (!element) return
    const order = element.closest<HTMLElement>("[data-kc-status]")
    const trigger = order?.querySelector<HTMLButtonElement>('button[aria-haspopup="dialog"]')
    const previous = document.activeElement
    element.showModal()
    const releaseScroll = lockPageScroll()
    return () => {
      element.close()
      releaseScroll()
      if (!order?.isConnected) return
      const focused = document.activeElement
      if (focused !== document.body && focused !== previous && !element.contains(focused)) return
      if (trigger?.isConnected && !trigger.disabled) {
        trigger.focus({ preventScroll: true })
        return
      }
      // The order refresh can temporarily disable or permanently remove the trigger.
      order.tabIndex = -1
      order.focus({ preventScroll: true })
      if (!trigger?.isConnected) return
      const refresh = new MutationObserver(() => {
        if (!trigger.isConnected || !trigger.disabled || document.activeElement !== order) {
          refresh.disconnect()
          if (trigger.isConnected && !trigger.disabled && document.activeElement === order) {
            trigger.focus({ preventScroll: true })
          }
        }
      })
      refresh.observe(order, { childList: true, subtree: true, attributes: true, attributeFilter: ["disabled"] })
      order.addEventListener("blur", () => refresh.disconnect(), { once: true })
    }
  }, [])

  useEffect(() => {
    const child = frame.current
    if (!embed || !child) return
    const timer = window.setTimeout(() => setLoading("timeout"), 8000)
    function receive(event: MessageEvent) {
      if (event.origin !== provider.origin || event.source !== child?.contentWindow) return
      switch (event.data?.type) {
        case "kc-authorization-size": {
          const height = event.data.height
          if (typeof height === "number" && Number.isFinite(height)) {
            setFrameHeight(Math.max(160, Math.min(1200, Math.ceil(height))))
          }
          break
        }
        case "kc-authorization-ready":
          window.clearTimeout(timer)
          setLoading("ready")
          break
        case "kc-authorization-finished":
        case "kc-authorization-close":
          close()
          break
      }
    }
    window.addEventListener("message", receive)
    child.src = provider.href
    return () => {
      window.clearTimeout(timer)
      window.removeEventListener("message", receive)
    }
  }, [provider, embed, close])

  return <dialog ref={dialog} aria-labelledby={title}
    onCancel={event => {event.preventDefault(); close()}}
    className="fixed inset-0 m-auto w-[min(39rem,calc(100%_-_1rem))] max-w-full max-h-[calc(100dvh_-_1rem)] flex-col overflow-hidden rounded-2xl border-0 bg-white p-0 text-slate-950 shadow-2xl open:flex backdrop:bg-slate-950/65">
    <header className="flex shrink-0 items-start justify-between gap-3 border-b border-slate-200 px-5 py-3 sm:px-8 sm:py-5">
      <div>
        <p className="mb-1 text-xs font-semibold tracking-wide text-blue-700">{zh ? "订单兑换 · 第 2 步，共 3 步" : "Redemption · Step 2 of 3"}</p>
        <h2 id={title} className="text-xl font-bold tracking-tight sm:text-2xl">{zh ? "授权充值账号" : "Authorize account"}</h2>
      </div>
      <button type="button" autoFocus aria-label={zh ? "关闭授权窗口" : "Close authorization"} onClick={close}
        className="grid size-11 shrink-0 place-items-center rounded-full bg-slate-100 text-slate-600 hover:bg-slate-200 focus-visible:outline-blue-700"><X size={18}/></button>
    </header>
    {embed && <iframe ref={frame} title={zh ? "履约方账号确认" : "Partner account confirmation"}
      referrerPolicy="no-referrer" sandbox="allow-same-origin allow-scripts allow-forms"
      style={{ height: frameHeight }} tabIndex={loading === "ready" ? 0 : -1} aria-hidden={loading !== "ready"}
      className={`block min-h-0 w-full shrink border-0 ${loading === "ready" ? "" : "pointer-events-none invisible absolute inset-x-0 top-0"}`} />}
    {loading !== "ready" && <footer className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 overflow-y-auto px-5 py-4 text-sm sm:px-8">
      <span role="status" className="text-slate-600">
        {!embed ? (zh ? "此履约方使用独立授权页。完成后返回订单即可查看进度。" : "This partner uses its own page. Return to your order after authorization.") :
          loading === "timeout" ? (zh ? "授权页未就绪，可以单独打开。" : "The form has not loaded. Open the partner page to continue.") :
          (zh ? "正在连接授权页…" : "Connecting to the partner…")}
      </span>
      {loading === "timeout" && <span className="w-full text-slate-600">{zh ? "完成后，用浏览器返回此订单查看进度。" : "After completing the form, use your browser’s Back button to return to this order."}</span>}
      <a href={provider.href} referrerPolicy="no-referrer" className="inline-flex min-h-11 items-center rounded-md px-1 py-2 font-medium text-blue-700 underline underline-offset-4">
        {zh ? "单独打开授权页" : "Open the partner page"}
      </a>
    </footer>}
  </dialog>
}
