"use client"

import { useEffect, useId, useRef, useState } from "react"
import { X } from "lucide-react"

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

  useEffect(() => {
    const element = dialog.current
    element?.showModal()
    return () => element?.close()
  }, [])

  useEffect(() => {
    const child = frame.current
    if (!embed || !child) return
    const timer = window.setTimeout(() => setLoading("timeout"), 8000)
    function receive(event: MessageEvent) {
      if (event.origin !== provider.origin || event.source !== child?.contentWindow) return
      switch (event.data?.type) {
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
    className="fixed inset-0 m-auto w-[min(39rem,calc(100%_-_1rem))] max-w-full max-h-[95dvh] overflow-y-auto rounded-2xl border-0 bg-white p-0 text-slate-950 shadow-2xl backdrop:bg-slate-950/65">
    <header className="flex items-start justify-between gap-3 border-b border-slate-200 px-5 py-4 sm:px-8 sm:py-5">
      <div>
        <p className="mb-1 text-xs font-semibold tracking-wide text-blue-700">{zh ? "订单兑换 · 第 2 步，共 3 步" : "Redemption · Step 2 of 3"}</p>
        <h2 id={title} className="text-xl font-bold tracking-tight sm:text-2xl">{zh ? "授权充值账号" : "Authorize account"}</h2>
      </div>
      <button type="button" autoFocus aria-label={zh ? "关闭授权窗口" : "Close authorization"} onClick={close}
        className="grid size-10 place-items-center rounded-full bg-slate-100 text-slate-600 hover:bg-slate-200 focus-visible:outline-blue-700"><X size={18}/></button>
    </header>
    {embed && <iframe ref={frame} title={zh ? "履约方账号确认" : "Partner account confirmation"}
      referrerPolicy="no-referrer" sandbox="allow-same-origin allow-scripts allow-forms"
      className="block h-[min(74dvh,28rem)] w-full border-0" />}
    {loading !== "ready" && <footer className="flex flex-wrap items-center justify-between gap-2 border-t border-slate-200 px-5 py-3 text-sm">
      <span role="status" className="text-slate-600">
        {!embed ? (zh ? "此履约方使用独立授权页。完成后返回订单即可查看进度。" : "This partner uses its own page. Return to your order after authorization.") :
          loading === "timeout" ? (zh ? "授权页未就绪，可以单独打开。" : "The form has not loaded. Open the partner page to continue.") :
          (zh ? "正在连接授权页…" : "Connecting to the partner…")}
      </span>
      <a href={provider.href} referrerPolicy="no-referrer" className="rounded-md px-1 py-2 font-medium text-blue-700 underline underline-offset-4">
        {zh ? "单独打开授权页" : "Open the partner page"}
      </a>
    </footer>}
  </dialog>
}
