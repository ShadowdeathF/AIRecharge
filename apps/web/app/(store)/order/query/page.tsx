"use client"

import { useState, useEffect, useCallback, useRef } from "react"
import Link from "next/link"
import { Search, Copy, Download, FileText, CheckCircle2, ChevronDown, X, Clock, HelpCircle, ExternalLink } from "lucide-react"
import { toast } from "sonner"
import { useAuth, useLocale, useSiteConfig } from "@/lib/context"
import { KcRedemption } from "@/components/store/kc-redemption"
import { CheckoutRecovery } from "@/components/store/checkout-recovery"
import { GuestReceiptRecovery } from "@/components/store/guest-receipt-recovery"
import { captureGuestReceipt, isReceiptOrderId } from "@/lib/guest-receipt"
import { orderApi } from "@/services/api"
import { OrderStatusBadge } from "@/components/shared/order-status-badge"
import { PaymentIcon, getPaymentLabel } from "@/components/shared/payment-icon"
import type { OrderBrief, DeliverResult } from "@/types"
import { cn, stripInvisible } from "@/lib/utils"
import { Modal } from "@/components/ui/modal"

interface RecentQuery {
  value: string
  timestamp: number
}

const isKcCode = (code: string) => /^KC-[A-HJ-NP-Z2-9]{26}$/.test(code)

export default function OrderQueryPage() {
  const { t, locale } = useLocale()
  const zh = locale === "zh"
  const { user, authLoaded } = useAuth()
  const { config } = useSiteConfig()
  const [queryValue, setQueryValue] = useState("")
  const [orders, setOrders] = useState<OrderBrief[]>([])
  const [deliverResults, setDeliverResults] = useState<DeliverResult[]>([])
  const [isSearching, setIsSearching] = useState(false)
  const [searched, setSearched] = useState(false)
  const [recentQueries, setRecentQueries] = useState<RecentQuery[]>([])
  const [deleteConfirm, setDeleteConfirm] = useState<string | null>(null)
  const initRef = useRef(false)
  const queryVersion = useRef(0)
  const [queryError, setQueryError] = useState("")
  const [expandSearch, setExpandSearch] = useState(false)
  const singleResult = searched && orders.length === 1 && !isSearching

  // Load recent queries + handle URL params on mount
  useEffect(() => {
    if (initRef.current) return
    initRef.current = true
    captureGuestReceipt()

    let recent: RecentQuery[] = []
    try {
      const saved = localStorage.getItem("recentOrderQueries")
      if (saved) recent = JSON.parse(saved)
    } catch { /* empty */ }
    setRecentQueries(recent)

    // Auto-query from URL params
    const orderIdParam = new URLSearchParams(window.location.search).get("orderId")
    if (orderIdParam) {
      setQueryValue(orderIdParam)
      doSearch(orderIdParam, recent)
    }
  }, [])

  // Core search logic: query → deliver for DELIVERED orders
  const doSearch = useCallback(async (searchValue: string, currentRecent?: RecentQuery[]) => {
    const version = ++queryVersion.current
    setQueryError("")
    const trimmed = searchValue.trim()
    if (!trimmed) {
      setSearched(true)
      setOrders([])
      setDeliverResults([])
      setIsSearching(false)
      return
    }

    setIsSearching(true)
    setOrders([])
    setDeliverResults([])

    try {
      // Determine if input is email or order ID
      const isEmail = trimmed.includes("@")
      const queryParams = isEmail
        ? { emails: [trimmed] }
        : { order_ids: [trimmed] }

      const found = await orderApi.query(queryParams)
      if (version !== queryVersion.current) return
      setOrders(found)

      // Auto-deliver: PAID 触发发货分配卡密，DELIVERED 幂等返回已分配卡密
      let finalOrders = found
      let finalDeliver: Awaited<ReturnType<typeof orderApi.deliver>> = []
      const deliverableIds = found.filter(o => o.order_type !== "WALLET_RECHARGE" && (o.status === "PAID" || o.status === "DELIVERED")).map(o => o.id)
      if (deliverableIds.length > 0) {
        finalDeliver = await orderApi.deliver({ order_ids: deliverableIds })
        if (version !== queryVersion.current) return
        // deliver 可能将 PAID 变为 DELIVERED，同步更新状态
        const statusMap = new Map(finalDeliver.map(d => [d.order_id, d.status]))
        finalOrders = found.map(o => {
          const newStatus = statusMap.get(o.id)
          return newStatus && newStatus !== o.status ? { ...o, status: newStatus } : o
        })
      }

      // 所有数据就绪后一次性渲染，避免中间态抖动
      setOrders(finalOrders)
      setDeliverResults(finalDeliver)
      setExpandSearch(false)

      // Save to recent queries
      if (found.length > 0) {
        setRecentQueries(prev => {
          const base = currentRecent ?? prev
          const entry: RecentQuery = { value: trimmed, timestamp: Date.now() }
          const updated = [entry, ...base.filter(q => q.value !== trimmed)].slice(0, 5)
          localStorage.setItem("recentOrderQueries", JSON.stringify(updated))
          return updated
        })
      }

    } catch (err) {
      if (version === queryVersion.current) setQueryError(err instanceof Error ? err.message : "查询失败")
    } finally {
      if (version === queryVersion.current) {
        setSearched(true)
        setIsSearching(false)
      }
    }
  }, [])

  const handleSearch = useCallback((value?: string) => {
    doSearch(value || queryValue)
  }, [queryValue, doSearch])

  const confirmRemoveQuery = (value: string) => {
    setRecentQueries(prev => {
      const updated = prev.filter(q => q.value !== value)
      localStorage.setItem("recentOrderQueries", JSON.stringify(updated))
      return updated
    })
    setDeleteConfirm(null)
  }

  const formatTimeAgo = (timestamp: number) => {
    const diff = Date.now() - timestamp
    const hours = Math.floor(diff / (1000 * 60 * 60))
    const days = Math.floor(hours / 24)
    if (days > 0) return `${days} ${t("order.daysAgo")}`
    if (hours > 0) return `${hours} ${t("order.hoursAgo")}`
    return `1 ${t("order.hoursAgo")}`
  }

  const quickQuery = (value: string) => {
    setQueryValue(value)
    doSearch(value)
  }

  const getDeliverForOrder = (orderId: string) => {
    return deliverResults.find(d => d.order_id === orderId)
  }

  const copyToClipboard = (text: string) => {
    if (navigator.clipboard?.writeText) {
      navigator.clipboard.writeText(text).then(
        () => toast.success(t("order.copied")),
        () => fallbackCopy(text)
      )
    } else {
      fallbackCopy(text)
    }
    function fallbackCopy(val: string) {
      const ta = document.createElement("textarea")
      ta.value = val
      ta.style.position = "fixed"
      ta.style.opacity = "0"
      document.body.appendChild(ta)
      ta.select()
      document.execCommand("copy")
      document.body.removeChild(ta)
      toast.success(t("order.copied"))
    }
  }

  const copyAllKeys = (deliver: DeliverResult) => {
    const allKeys = deliver.groups.flatMap(g => g.card_keys).join("\n")
    copyToClipboard(allKeys)
  }

  const downloadKeys = (deliver: DeliverResult) => {
    const lines: string[] = []
    deliver.groups.forEach(g => {
      lines.push(`--- ${g.product_title}${g.spec_name ? ` (${g.spec_name})` : ""} ---`)
      g.card_keys.forEach(k => lines.push(k))
      lines.push("")
    })
    const blob = new Blob([lines.join("\n")], { type: "text/plain" })
    const url = URL.createObjectURL(blob)
    const a = document.createElement("a")
    a.href = url
    a.download = `order-${deliver.order_id.slice(0, 8)}-keys.txt`
    a.click()
    URL.revokeObjectURL(url)
  }

  return (
    <div className="mx-auto flex w-full max-w-3xl flex-col gap-5">
      {/* Header */}
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div>
          <h1 className="text-3xl font-semibold tracking-tight text-foreground">{singleResult ? (zh ? "订单详情" : "Order detail") : t("order.query")}</h1>
          {!singleResult && <p className="mt-1 text-sm text-muted-foreground">{t("order.queryDesc")}</p>}
        </div>
        {singleResult && <button type="button" aria-expanded={expandSearch} aria-controls="order-lookup" onClick={()=>setExpandSearch(open=>!open)} className="inline-flex min-h-10 items-center gap-2 rounded-lg px-2.5 text-sm text-muted-foreground hover:bg-muted"><Search size={16}/>{zh ? "查其他订单" : "Find another order"}</button>}
      </div>

      <CheckoutRecovery/>
      {/* Search Form */}
      <div id="order-lookup" hidden={singleResult && !expandSearch} className="rounded-lg border border-border bg-card p-4">
        <div className="flex gap-2">
          <div className="relative flex-1">
            <input
              type="text"
              aria-label={t("order.queryPlaceholder")}
              placeholder={t("order.queryPlaceholder")}
              value={queryValue}
              onChange={(e) => setQueryValue(e.target.value)}
              onKeyDown={(e) => e.key === "Enter" && handleSearch()}
              className="h-10 w-full rounded-lg border border-input bg-background px-3 pr-8 text-sm text-foreground placeholder:text-muted-foreground focus:outline-none focus:ring-2 focus:ring-ring"
            />
            {queryValue && (
              <button
                type="button"
                onClick={() => {
                  queryVersion.current++
                  setIsSearching(false)
                  setQueryError("")
                  setQueryValue("")
                  setOrders([])
                  setDeliverResults([])
                  setSearched(false)
                }}
                aria-label={zh ? "清空查询" : "Clear search"}
                className="absolute right-2 top-1/2 -translate-y-1/2 rounded p-0.5 text-muted-foreground transition-colors hover:text-foreground"
              >
                <X className="h-4 w-4" />
              </button>
            )}
          </div>
          <button
            onClick={() => handleSearch()}
            disabled={isSearching}
            className="inline-flex h-10 items-center gap-2 rounded-lg bg-primary px-5 text-sm font-medium text-primary-foreground transition-colors hover:bg-primary/90 disabled:pointer-events-none disabled:opacity-50"
          >
            <Search className="h-4 w-4" />
            {t("order.search")}
          </button>
        </div>
      </div>

      {isReceiptOrderId(queryValue.trim()) && !isSearching && orders.length===0 && <GuestReceiptRecovery key={queryValue} orderId={queryValue.trim()}/>}

      {/* Results — 有查询结果时优先展示在最近订单上方 */}
      {isSearching && (
        <div className="flex items-center justify-center py-12">
          <div className="h-6 w-6 animate-spin rounded-full border-2 border-primary border-t-transparent" />
        </div>
      )}

      {queryError && <div role="alert" className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-amber-300 bg-amber-50 p-4 text-sm text-amber-950">
        <span>{queryError}</span><button className="font-medium underline" type="button" onClick={() => handleSearch()}>{zh ? "重新查询" : "Try again"}</button>
      </div>}
      {searched && !isSearching && !queryError && orders.length === 0 && (
        <div className="flex flex-col items-center justify-center py-12">
          <FileText className="mb-3 h-10 w-10 text-muted-foreground/30" />
          <p className="text-sm text-muted-foreground">{t("order.noResult")}</p>
        </div>
      )}

      {orders.map((order) => {
        const deliver = getDeliverForOrder(order.id)
        const paid = order.status === "PAID" || order.status === "DELIVERED"
        const issued = Boolean(deliver?.groups.some(group => group.card_keys.length))
        const canRedeem = process.env.NEXT_PUBLIC_KC_REDEMPTION_ENABLED === "true" && order.status === "DELIVERED" && deliver?.status === "DELIVERED"
        const hasKc = canRedeem && deliver.groups.some(group => group.card_keys.some(isKcCode))
        const paymentDetails = (
          <details open={!issued} className="border-t border-border pt-4 text-sm">
            <summary className="cursor-pointer font-medium">{zh ? "交易明细" : "Payment details"} <span className="ml-2 tabular-nums">¥{order.actual_amount.toFixed(2)}</span></summary>
            <div className="mt-3 flex flex-col gap-1">
              <div className="flex justify-between">
                <span className="text-muted-foreground">{t("order.amount")}</span>
                <span className="font-bold text-foreground">
                  {"\u00A5"}{order.actual_amount.toFixed(2)}
                </span>
              </div>
              {/* 支付方式行 */}
              {order.payment_method && (
                <div className="flex justify-between">
                  <span className="text-muted-foreground">{t("order.paymentMethod")}</span>
                  <span className="flex items-center gap-1.5 text-foreground">
                    <PaymentIcon method={order.payment_method} className="h-4 w-4" />
                    {getPaymentLabel(order.payment_method, t)}
                  </span>
                </div>
              )}
              <div className="flex justify-between">
                <span className="text-muted-foreground">{t("order.createdAt")}</span>
                <span className="text-foreground">
                  {new Date(order.created_at).toLocaleString()}
                </span>
              </div>
            </div>
          </details>
        )
        return (
          <article key={order.id} className="flex min-w-0 flex-col gap-4 rounded-2xl border border-border bg-card p-4 sm:p-6">
            {/* Order Header */}
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <p className="text-sm text-muted-foreground">{t("payment.orderNo")}</p>
                <span className="flex items-center gap-1">
                  <span
                    className="cursor-pointer font-mono text-sm font-medium text-foreground underline-offset-4 transition-all hover:underline hover:text-primary"
                    title={order.id}
                    onClick={() => copyToClipboard(order.id)}
                  >
                    {order.id.length > 30 ? `${order.id.slice(0, 12)}...${order.id.slice(-8)}` : order.id}
                  </span>
                  <button
                    type="button"
                    aria-label={zh ? "复制订单号" : "Copy order number"}
                    onClick={() => copyToClipboard(order.id)}
                    className="text-muted-foreground transition-colors hover:text-foreground"
                  >
                    <Copy className="h-3.5 w-3.5" />
                  </button>
                </span>
              </div>
              <div className="flex flex-wrap items-center gap-2">
                {paid && <span className="inline-flex items-center gap-1.5 rounded-full bg-emerald-50 px-2.5 py-1 text-xs font-semibold text-emerald-800 dark:bg-emerald-950 dark:text-emerald-200"><CheckCircle2 size={14}/>{zh ? "已付款" : "Paid"}</span>}
                {issued && !hasKc ? <span className="rounded-full bg-muted px-2.5 py-1 text-xs font-medium">{zh ? "卡密已发放" : "Codes issued"}</span> :
                  !issued && order.status !== "PAID" && <OrderStatusBadge status={order.status} />}
              </div>
            </div>

            {!hasKc && paymentDetails}

            {/* 继续支付按钮 — PENDING */}
            {order.status === "PENDING" && order.payment_method && (
              <Link
                href={`/pay/${order.id}?method=${order.payment_method}`}
                className="inline-flex h-9 w-full items-center justify-center gap-1.5 rounded-lg bg-primary text-sm font-medium text-primary-foreground transition-colors hover:bg-primary/90"
              >
                {t("payment.continuePay")}
              </Link>
            )}

            {order.has_recharge_tasks && <Link className="block text-primary underline" href={"/my/recharge-tasks?order_id="+order.id}>查看授权与充值进度</Link>}
            {order.order_type==="WALLET_RECHARGE" && <Link className="block text-primary" href="/my/account">查看余额与到账记录</Link>}
            {/* Card Keys */}
            {deliver && deliver.groups.length > 0 && (
              <>
                <div className="border-t border-border pt-4">
                  {!hasKc && <div className="mb-3 flex items-center justify-between">
                    <h3 className="flex items-center gap-2 text-sm font-semibold text-foreground">
                      <CheckCircle2 className="h-4 w-4 text-emerald-500" />
                      {t("order.cardKeys")}
                    </h3>
                    <div className="flex gap-2">
                      <button
                        onClick={() => copyAllKeys(deliver)}
                        className="inline-flex h-7 items-center gap-1 rounded border border-border px-2 text-xs text-foreground transition-colors hover:bg-accent"
                      >
                        <Copy className="h-3 w-3" />
                        {t("order.copyAll")}
                      </button>
                      <button
                        onClick={() => downloadKeys(deliver)}
                        className="inline-flex h-7 items-center gap-1 rounded border border-border px-2 text-xs text-foreground transition-colors hover:bg-accent"
                      >
                        <Download className="h-3 w-3" />
                        {t("order.download")}
                      </button>
                    </div>
                  </div>}
                  {deliver.groups.map((group, gIdx) => (
                    <div key={gIdx} className="mb-5 last:mb-0">
                      <div className="mb-3 flex flex-wrap items-center gap-x-2 gap-y-1">
                        <h3 className={hasKc ? "text-xl font-semibold tracking-tight text-foreground sm:text-2xl" : "font-semibold text-foreground"}>{group.product_title}</h3>
                        {group.spec_name && <span className="text-sm text-muted-foreground">{group.spec_name}</span>}
                      </div>
                      <div className="space-y-3" onCopy={(e) => { const t = window.getSelection()?.toString(); if (t) { e.clipboardData.setData("text/plain", stripInvisible(t)); e.preventDefault() } }}>
                        {group.card_keys.map((key, kIdx) => (
                          canRedeem && isKcCode(key)
                            ? authLoaded && <KcRedemption key={(user?.id || "guest") + key} orderId={order.id} code={key} guest={!user} number={kIdx+1} total={group.card_keys.length} onCopy={copyToClipboard}/>
                            : <div key={key + kIdx} className="flex items-center justify-between gap-3 rounded-lg bg-muted p-3">
                              <code className="min-w-0 break-all font-mono text-sm text-foreground">{key}</code>
                              <button
                                onClick={() => copyToClipboard(key)}
                                aria-label={zh ? "复制卡密" : "Copy code"}
                                className="text-muted-foreground hover:text-foreground"
                              >
                                <Copy className="h-3.5 w-3.5" />
                              </button>
                            </div>
                        ))}
                      </div>
                    </div>
                  ))}
                  {hasKc && <details className="mt-4 text-xs text-muted-foreground">
                    <summary className="flex w-fit cursor-pointer list-none items-center gap-1 py-1">{zh ? "导出订单卡密" : "Export order codes"}<ChevronDown size={14}/></summary>
                    <div className="mt-1 flex flex-wrap gap-4">
                      <button type="button" className="inline-flex min-h-9 items-center gap-1.5" onClick={() => copyAllKeys(deliver)}><Copy size={14}/>{t("order.copyAll")}</button>
                      <button type="button" className="inline-flex min-h-9 items-center gap-1.5" onClick={() => downloadKeys(deliver)}><Download size={14}/>{t("order.download")}</button>
                    </div>
                  </details>}
                </div>
              </>
            )}
            {hasKc && paymentDetails}
          </article>
        )
      })}

      {/* Recent Queries — 无查询结果时显示，有结果时自动隐藏 */}
      {recentQueries.length > 0 && orders.length === 0 && !isSearching && (
        <div className="rounded-lg border border-border bg-card p-4">
          <div className="mb-3 flex items-center justify-between">
            <h2 className="text-sm font-semibold text-foreground">{t("order.recentOrders")}</h2>
          </div>
          <p className="mb-3 text-xs text-muted-foreground">{t("order.recentOrdersDesc")}</p>

          <div className="space-y-2">
            {recentQueries.map((recent) => (
              <div
                key={recent.value}
                className="flex items-center justify-between rounded-lg border border-border bg-background p-3 transition-colors hover:border-primary/30 hover:bg-accent"
              >
                <button
                  onClick={() => quickQuery(recent.value)}
                  className="flex flex-1 items-center gap-3 text-left"
                >
                  <Clock className="h-4 w-4 shrink-0 text-muted-foreground" />
                  <div className="flex-1 min-w-0">
                    <p className="font-mono text-sm font-medium text-foreground truncate">
                      {recent.value.length > 30 ? `${recent.value.slice(0, 12)}...${recent.value.slice(-8)}` : recent.value}
                    </p>
                    <p className="text-xs text-muted-foreground">
                      {formatTimeAgo(recent.timestamp)}
                    </p>
                  </div>
                </button>
                <button
                  onClick={(e) => {
                    e.stopPropagation()
                    setDeleteConfirm(recent.value)
                  }}
                  className="ml-2 rounded p-1 text-muted-foreground transition-colors hover:bg-muted hover:text-foreground"
                >
                  <X className="h-4 w-4" />
                </button>
              </div>
            ))}
          </div>
        </div>
      )}

      {/* Help — 联系客服提示（始终在页面底部） */}
      {(config?.contact_telegram || config?.contact_email) && (
        <div className="flex flex-wrap items-center justify-center gap-x-1 text-sm text-muted-foreground">
          <HelpCircle className="h-3.5 w-3.5" />
          <span>{t("order.needHelp")}</span>
          {config.contact_telegram && (
            <a
              href={config.contact_telegram}
              target="_blank"
              rel="noopener noreferrer"
              className="flex items-center gap-0.5 underline-offset-4 transition-colors hover:text-foreground hover:underline"
            >
              {t("order.contactTelegram")}
              <ExternalLink className="h-3 w-3" />
            </a>
          )}
          {config.contact_telegram && config.contact_email && (
            <span>·</span>
          )}
          {config.contact_email && (
            <a
              href={`mailto:${config.contact_email}`}
              className="underline-offset-4 transition-colors hover:text-foreground hover:underline"
            >
              {t("order.contactEmail")}
            </a>
          )}
        </div>
      )}

      {/* Delete Confirmation Dialog */}
      <Modal open={deleteConfirm !== null} onClose={() => setDeleteConfirm(null)} className="max-w-md">
            <div className="p-6">
              <div className="mb-2">
                <h3 className="text-lg font-semibold text-foreground">{t("order.deleteConfirmTitle")}</h3>
              </div>
              <p className="mb-6 text-sm text-muted-foreground">
                {t("order.deleteConfirmMessage")}
              </p>
              <div className="flex justify-end gap-3">
                <button
                  onClick={() => setDeleteConfirm(null)}
                  className="rounded-lg border border-border px-4 py-2 text-sm font-medium text-foreground transition-colors hover:bg-accent"
                >
                  {t("order.cancel")}
                </button>
                <button
                  onClick={() => deleteConfirm && confirmRemoveQuery(deleteConfirm)}
                  className="rounded-lg bg-red-600 px-4 py-2 text-sm font-medium text-white transition-colors hover:bg-red-700"
                >
                  {t("order.delete")}
                </button>
              </div>
            </div>
      </Modal>
    </div>
  )
}
