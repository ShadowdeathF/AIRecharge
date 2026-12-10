"use client"

import { useEffect, useRef, useState } from "react"
import { ChevronUp } from "lucide-react"

function permitsEmbed(provider: URL) {
  if (window.location.origin === "http://127.0.0.1:3103" && provider.origin === "http://127.0.0.1:3091") return true
  if (provider.protocol !== "https:" || provider.origin === window.location.origin) return false
  return (process.env.NEXT_PUBLIC_KC_EMBED_ORIGINS || "").split(",").some(entry => entry.trim() === provider.origin)
}

export function KcAuthorizationPanel({ provider, zh, close }: { provider: URL; zh: boolean; close: () => void }) {
  const heading = useRef<HTMLHeadingElement>(null)
  const frame = useRef<HTMLIFrameElement>(null)
  const embed = permitsEmbed(provider)
  const [loading, setLoading] = useState<"loading" | "ready" | "timeout">("loading")
  const [frameHeight, setFrameHeight] = useState(448)

  useEffect(() => {
    heading.current?.focus({ preventScroll: true })
    heading.current?.scrollIntoView({ block: "nearest" })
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

  return <section aria-label={zh ? "充值账号确认" : "Redemption account confirmation"}
    onKeyDown={event => {
      if (event.key === "Escape" && !event.nativeEvent.isComposing && !event.defaultPrevented) {
        event.preventDefault()
        close()
      }
    }}>
    <header className="flex items-center justify-between gap-3">
      <h4 ref={heading} tabIndex={-1} className="scroll-mt-28 text-xl font-semibold tracking-tight">{zh ? "核对充值账号" : "Review the recipient"}</h4>
      <button type="button" aria-label={zh ? "收起账号确认" : "Collapse account confirmation"} onClick={close}
        className="inline-flex min-h-11 items-center gap-1 rounded-lg px-2 text-sm text-muted-foreground hover:bg-muted">
        {zh ? "收起" : "Collapse"}<ChevronUp size={16} aria-hidden="true"/>
      </button>
    </header>
    {embed && <iframe ref={frame} title={zh ? "履约方账号确认" : "Partner account confirmation"}
      referrerPolicy="no-referrer" sandbox="allow-same-origin allow-scripts allow-forms"
      style={{ height: frameHeight }} tabIndex={loading === "ready" ? 0 : -1} aria-hidden={loading !== "ready"}
      className={`block w-full rounded-xl border-0 bg-white ring-1 ring-inset ring-border ${loading === "ready" ? "" : "hidden"}`} />}
    {loading !== "ready" && <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 py-3 text-sm">
      <span role="status" className="text-muted-foreground">
        {!embed ? (zh ? "此履约方使用独立授权页。完成后返回订单即可查看进度。" : "This partner uses its own page. Return to your order after authorization.") :
          loading === "timeout" ? (zh ? "授权页未就绪，可以单独打开。" : "The form has not loaded. Open the partner page to continue.") :
          (zh ? "正在连接授权页…" : "Connecting to the partner…")}
      </span>
      <a href={provider.href} referrerPolicy="no-referrer" className="inline-flex min-h-11 items-center rounded-md px-1 py-2 font-medium text-primary underline underline-offset-4">
        {zh ? "单独打开授权页" : "Open the partner page"}
      </a>
    </div>}
  </section>
}
