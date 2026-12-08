import { getAuthToken, getGuestToken, getStoredUser, setGuestToken } from "./tab-session"

export type CheckoutReceipt = { order_type: "DIRECT" | "CART"; payment_method: string; idempotency_key: string }

function receiptSlot() {
  const user = getStoredUser<{id:string}>()
  return "unconfirmed-checkout:" + (user ? user.id : "guest:" + getGuestToken())
}

export function pendingCheckout(): CheckoutReceipt | undefined {
  const saved = sessionStorage.getItem(receiptSlot())
  return saved ? JSON.parse(saved) : undefined
}

export function forgetCheckout(key: string) {
  if (pendingCheckout()?.idempotency_key === key) sessionStorage.removeItem(receiptSlot())
}

export async function checkoutAttempt(kind: string, details: unknown, method?: string) {
  if (!getAuthToken() && !getGuestToken()) setGuestToken(crypto.randomUUID())
  const receipt = receiptSlot()
  const encoded = new TextEncoder().encode(JSON.stringify([receipt,details]))
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", encoded))
  const slot = "purchase:" + kind + ":" + Array.from(digest, n => n.toString(16).padStart(2,"0")).join("")
  const key = sessionStorage.getItem(slot) || crypto.randomUUID()
  sessionStorage.setItem(slot,key)
  if (method) {
    const request: CheckoutReceipt = {order_type:kind === "createFromCart" ? "CART" : "DIRECT",payment_method:method,idempotency_key:key}
    sessionStorage.setItem(receipt,JSON.stringify(request))
  }
  return {key,complete:() => {
    sessionStorage.removeItem(slot)
    if (method && pendingCheckout()?.idempotency_key === key) sessionStorage.removeItem(receipt)
    window.dispatchEvent(new Event("checkout-receipt-change"))
  }}
}
