const orderIdPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i
const receiptPattern = /^[A-Za-z0-9_-]{43}$/
const prefix = "guest-order-receipt:"
const memory = new Map<string,string>()

export function isReceiptOrderId(id: string) { return orderIdPattern.test(id) }

export function captureGuestReceipt() {
  if (typeof window === "undefined" || window.location.pathname !== "/order/query" ||
      !window.location.hash.startsWith("#receipt=")) return
  const id = new URLSearchParams(window.location.search).get("orderId")
  const receipt = new URLSearchParams(window.location.hash.slice(1)).get("receipt")
  window.history.replaceState(window.history.state, "", window.location.pathname + window.location.search)
  if (!id || !isReceiptOrderId(id) || !receipt || !receiptPattern.test(receipt)) return
  const key = prefix + id.toLowerCase()
  memory.set(key, receipt)
  try { window.sessionStorage.setItem(key,receipt) } catch { /* Tab storage may be disabled. */ }
}

export function clearGuestReceipts() {
  memory.clear()
  if(typeof window === "undefined") return
  try {
    for(const key of Object.keys(window.sessionStorage)) if(key.startsWith(prefix)) window.sessionStorage.removeItem(key)
  } catch { /* In-memory credentials have already been cleared. */ }
}

/** Never attach a receipt to email searches, multi-order requests, payment simulation, or unrelated endpoints. */
export function receiptFor(path: string, body?: BodyInit | null): string | undefined {
  if(typeof window === "undefined") return
  captureGuestReceipt()
  let id = /^\/orders\/([\da-f-]+)\/(?:status|export|repay|refresh)$/i.exec(path)?.[1]
  id ??= /^\/orders\/([\da-f-]+)\/kc\/(?:result|redeem|authorization)$/i.exec(path)?.[1]
  if (!id && (path === "/orders/query" || path === "/orders/deliver") && typeof body === "string") {
    try {
      const value = JSON.parse(body)
      if (!value.emails && Array.isArray(value.order_ids) && value.order_ids.length === 1) id=value.order_ids[0]
    } catch { return }
  }
  if(typeof id !== "string" || !isReceiptOrderId(id)) return
  const key = prefix + id.toLowerCase()
  let receipt = memory.get(key)
  try { receipt ??= window.sessionStorage.getItem(key) ?? undefined } catch { /* Fall back to memory. */ }
  return receipt && receiptPattern.test(receipt) ? receipt : undefined
}
