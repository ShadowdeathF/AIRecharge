"use client"

import { useState, useMemo, useRef } from "react"
import { useRouter } from "next/navigation"
import Link from "next/link"
import { ArrowRight, Check, KeyRound, Minus, PackageCheck, Plus, ShoppingCart, UserRound } from "lucide-react"
import { getProductArtwork } from "@/lib/store-art"
import { ProductDescription } from "./product-description"
import { toast } from "sonner"
import { useLocale, useAuth, useCart } from "@/lib/context"
import { orderApi, getApiErrorMessage, setTurnstileHeaders } from "@/services/api"
import { Turnstile, useTurnstile } from "@/components/shared/turnstile"
import { cn, validateEmail, getCurrencySymbol, detectPaymentDevice, isMobileDevice } from "@/lib/utils"
import { PurchaseInvoice } from "@/components/store/purchase-invoice"
import { WalletCheckout } from "@/components/store/wallet-checkout"
import { CheckoutRecovery } from "@/components/store/checkout-recovery"
import { checkoutAttempt } from "@/lib/checkout-attempt"
import { PaymentSelector } from "@/components/shared/payment-selector"
import { useCustomerProduct } from "@/hooks/use-customer-pricing"
import { customerUnitPrice } from "@/lib/customer-pricing"
import type { ProductDetail, PaymentChannelItem } from "@/types"

interface ProductActionsProps {
  product: ProductDetail
  channels: PaymentChannelItem[]
}

export function ProductActions({ product: initialProduct, channels }: ProductActionsProps) {
  const customerPrices = useCustomerProduct(initialProduct)
  const product = customerPrices.value
  const { t, locale } = useLocale()
  const zh = locale === "zh"
  const { isLoggedIn } = useAuth()
  const { addItem } = useCart()
  const router = useRouter()
  const emailInputRef = useRef<HTMLInputElement>(null)

  const enabledChannels = useMemo(() => channels.filter(c => c.is_enabled), [channels])

  const specs = product.spec_enabled === false ? [] : product.specs || []
  const [selectedSpecId, setSelectedSpecId] = useState("")
  const selectedSpec = specs.find(spec => spec.id === selectedSpecId)
    || specs.find(spec => spec.stock_available > 0 && spec.purchase_availability?.available !== false)
    || specs[0] || null
  const [quantity, setQuantity] = useState(1)
  const [email, setEmail] = useState("")
  const [emailError, setEmailError] = useState("")
  const [paymentChoice, setSelectedPayment] = useState("")
  const [invoiceRequested,setInvoiceRequested] = useState(false)
  const [submitting, setSubmitting] = useState(false)
  const { turnstileToken, setTurnstileToken, handleTurnstileReset } = useTurnstile()

  const currentPrice = customerUnitPrice(product, selectedSpec, quantity)
  const totalPrice = currentPrice * quantity
  const currentStock = selectedSpec?.stock_available ?? product.stock_available ?? 0
  const isOutOfStock = currentStock === 0
  const mode = selectedSpec?.fulfillment_mode || product.fulfillment_mode || "CDK_DELIVERY"
  const isRecharge = mode === "AUTO_RECHARGE"
  const isManual = mode === "MANUAL_DELIVERY"
  const demo = isRecharge && (selectedSpec?.provider_code || product.provider_code) === "MOCK"
  const availability = selectedSpec ? selectedSpec.purchase_availability : product.purchase_availability
  const unavailable = availability ? !availability.available : isRecharge && !demo
  const loginRequired = (availability?.requires_login ?? (isRecharge || isManual)) && !isLoggedIn
  const methods = availability ? availability.payment_methods : demo ? ["mock", "wallet", "balance"] : null
  const paymentChannels = methods ? enabledChannels.filter(channel => methods.includes(channel.channel_code)) : enabledChannels
  const walletAllowed = !methods || methods.includes("wallet")
  const selectedPayment = (paymentChoice === "wallet" && isLoggedIn && walletAllowed) || paymentChannels.some(channel => channel.channel_code === paymentChoice)
    ? paymentChoice : paymentChannels[0]?.channel_code || ""
  const loginHref = "/login?redirect=" + encodeURIComponent("/product/" + product.id)
  const symbol = getCurrencySymbol(product.currency)
  const deliveryName = isRecharge ? (demo ? (zh ? "模拟账号充值" : "Test account recharge") : (zh ? "账号直充" : "Account recharge"))
    : isManual ? (zh ? "人工交付" : "Manual delivery") : (zh ? "卡密兑换" : "Redemption code")
  const deliveryHint = isRecharge ? (demo
    ? (zh ? "付款后在「我的订单」确认测试账号并查看模拟充值进度。" : "After payment, authorize a test account and track the simulation in your orders.")
    : (zh ? "登录购买后可在原订单查看账号授权和充值进度。" : "Sign in to buy, then follow authorization and recharge progress from your order."))
    : isManual ? (zh ? "付款后，商家将按商品说明处理。请在原订单查看交付进度。" : "After payment, the merchant processes your order. Check its delivery status in your order.")
    : (zh ? "每份商品发放一张卡密。付款后打开原订单领取；支持 KC 兑换的卡可直接在订单里确认账号、查看进度。" : "Each unit includes one code. Open your paid order to collect it. For KC codes, confirm the account and track redemption in that order.")
  const DeliveryIcon = isRecharge ? UserRound : isManual ? PackageCheck : KeyRound
  const deliveryStatus = unavailable
    ? (zh ? availability?.reason || "此规格暂未开放下单。" : "This option is currently unavailable.")
    : deliveryHint
  const purchaseBlocked = isOutOfStock || unavailable || !customerPrices.ready || Boolean(customerPrices.error)

  const handleEmailChange = (value: string) => {
    setEmail(value)
    if (value && !validateEmail(value)) {
      setEmailError(t("product.emailInvalid"))
    } else {
      setEmailError("")
    }
  }

  const handleBuyNow = async () => {
    if (!customerPrices.ready || customerPrices.error) { toast.error(customerPrices.error || "正在读取账户价格，请稍候"); return }
    if (!email.trim()) {
      toast.error(t("product.emailRequired"))
      emailInputRef.current?.focus()
      emailInputRef.current?.scrollIntoView({ behavior: "smooth", block: "center" })
      return
    }
    if (!validateEmail(email)) {
      toast.error(t("product.emailInvalid"))
      emailInputRef.current?.focus()
      return
    }
    if (!selectedPayment) {
      toast.error(t("product.paymentMethod"))
      return
    }
    if (specs.length > 0 && !selectedSpec) return
    if (isOutOfStock) {
      toast.error(t("product.outOfStock"))
      return
    }

    setSubmitting(true)
    try {
      setTurnstileHeaders(turnstileToken)
      const device = detectPaymentDevice()
      const purchase = {
          product_id: product.id,
          spec_id: selectedSpec?.id ?? null,
          quantity,
          email,
          payment_method: selectedPayment,
          invoice_requested: selectedPayment!=="wallet" && invoiceRequested,
          expected_total: totalPrice.toFixed(2),
          device,
      }
      const attempt = await checkoutAttempt("create", purchase, selectedPayment)
      const result = await orderApi.create({...purchase, idempotency_key:attempt.key})
      attempt.complete()
      router.push(`/pay/${result.payment.order_id}?method=${encodeURIComponent(selectedPayment)}`)
    } catch (err: unknown) {
      window.dispatchEvent(new Event("checkout-receipt-change"))
      toast.error(getApiErrorMessage(err, t))
      customerPrices.refresh()
      handleTurnstileReset()
    } finally {
      setSubmitting(false)
    }
  }

  const handleAddToCart = async () => {
    if (!customerPrices.ready || customerPrices.error) { toast.error(customerPrices.error || "正在读取账户价格，请稍候"); return }
    if (specs.length > 0 && !selectedSpec) return
    if (isOutOfStock) {
      toast.error(t("product.outOfStock"))
      return
    }
    try {
      await addItem({
        product_id: product.id,
        spec_id: selectedSpec?.id ?? null,
        quantity,
      })
      toast.success(t("product.addToCart"))
    } catch (err: unknown) {
      toast.error(getApiErrorMessage(err, t))
    }
  }

  return (
    <div className="grid items-start gap-5 lg:grid-cols-[minmax(0,0.85fr)_minmax(0,1.15fr)] lg:gap-10">
      <div className="min-w-0 space-y-5 lg:sticky lg:top-5">
        <header className="flex items-center gap-4 lg:block">
          <img src={getProductArtwork(product)} alt="" className="h-20 w-20 shrink-0 rounded-xl border border-border bg-muted object-contain lg:mb-5 lg:h-auto lg:max-h-64 lg:w-full" />
          <div className="min-w-0">
            {product.category_name && <p className="mb-1 text-sm font-medium text-muted-foreground">{product.category_name}</p>}
            <h1 className="break-words text-2xl font-bold tracking-tight sm:text-3xl">{product.title}</h1>
          </div>
        </header>
        <section className="rounded-xl border border-border bg-muted/40 p-4" aria-label={zh ? "交付说明" : "Delivery"}>
          <div className="flex items-start gap-3">
            <DeliveryIcon aria-hidden className="mt-0.5 h-5 w-5 shrink-0 text-primary" />
            <div aria-live="polite">
              <h2 className="text-sm font-semibold">{deliveryName}</h2>
              <p className="mt-1 text-sm leading-relaxed text-muted-foreground">{deliveryStatus}</p>
              {!isLoggedIn && !isManual && !isRecharge && <p className="mt-2 text-sm">{zh
                ? "游客请保存订单收据，之后可用它找回卡密。"
                : "Save your guest order receipt to retrieve your codes later."}</p>}
            </div>
          </div>
        </section>
        {(product.description || product.detail_md) && <ProductDescription product={product} />}
      </div>

      <section className="min-w-0 rounded-2xl border border-border bg-card p-4 shadow-sm sm:p-6 lg:p-8" aria-label={zh ? "购买配置" : "Configure your purchase"}>
        <CheckoutRecovery/>
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <h2 className="text-xl font-semibold tracking-tight">{zh ? "确认购买" : "Review purchase"}</h2>
            {selectedSpec && <p className="mt-1 text-sm text-muted-foreground">{selectedSpec.name}</p>}
          </div>
          <p className="text-right">
            <span className="text-2xl font-bold tabular-nums">{symbol}{currentPrice.toFixed(2)}</span>
            <span className="ml-1 text-xs text-muted-foreground">{zh ? "/ 份" : "/ unit"}</span>
          </p>
        </div>
        {!customerPrices.ready && <p className="mt-3 text-sm text-muted-foreground" role="status">{zh ? "正在读取账户价格…" : "Loading account pricing…"}</p>}
        {customerPrices.error && <p className="mt-3 text-sm text-destructive" role="alert">{customerPrices.error} <button type="button" className="underline" onClick={customerPrices.refresh}>{zh ? "重新读取" : "Retry"}</button></p>}
        {customerPrices.ready && !customerPrices.error && (selectedSpec?.price_source || product.price_source) === "COMPANY" && <p className="text-sm text-primary">{product.company_name} · {zh ? "企业协议价" : "Company pricing"}</p>}

        <div className="mt-5 space-y-5 border-t border-border pt-5">
          {specs.length > 1 && (
            <fieldset>
              <legend className="mb-2 text-sm font-semibold">{t("product.selectSpec")}</legend>
              <div className="grid gap-2 sm:grid-cols-2">
                {specs.map(spec => (
                  <button type="button" key={spec.id} disabled={spec.stock_available === 0} aria-pressed={spec.id === selectedSpec?.id}
                    onClick={() => { setSelectedSpecId(spec.id); setQuantity(1) }}
                    className={cn("flex min-h-11 items-center justify-between gap-2 rounded-lg border px-3 py-2 text-left text-sm disabled:opacity-55",
                      spec.id === selectedSpec?.id ? "border-primary bg-primary/5 text-primary" : "border-border hover:border-primary/50")}>
                    <span className="break-words">{spec.name}{!spec.stock_available ? <span className="ml-1 text-xs">({t("product.outOfStock")})</span> : spec.purchase_availability?.available === false && <span className="ml-1 text-xs">({zh ? "暂不可买" : "Unavailable"})</span>}</span>
                    {spec.id === selectedSpec?.id && <Check aria-hidden className="h-4 w-4 shrink-0" />}
                  </button>
                ))}
              </div>
            </fieldset>
          )}
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div>
              <label htmlFor="purchase-quantity" className="text-sm font-semibold">{t("product.quantity")}</label>
              {!isManual && <p className="text-xs text-muted-foreground">{t("product.stock")} {currentStock}</p>}
            </div>
            <div className="inline-flex items-center rounded-lg border border-border">
              <button type="button" onClick={() => setQuantity(Math.max(1, quantity - 1))} disabled={quantity <= 1}
                aria-label={zh ? "减少数量" : "Decrease quantity"} className="grid h-10 w-10 place-items-center disabled:opacity-35"><Minus className="h-4 w-4"/></button>
              <input id="purchase-quantity" type="number" inputMode="numeric" min={1} max={currentStock || 1} value={quantity}
                onChange={e => setQuantity(Math.max(1, Math.min(parseInt(e.target.value) || 1, currentStock || 1)))}
                className="h-10 w-14 border-x border-border bg-background text-center text-sm [appearance:textfield] [&::-webkit-inner-spin-button]:appearance-none [&::-webkit-outer-spin-button]:appearance-none"/>
              <button type="button" onClick={() => setQuantity(Math.min(quantity + 1, currentStock || 1))} disabled={quantity >= currentStock}
                aria-label={zh ? "增加数量" : "Increase quantity"} className="grid h-10 w-10 place-items-center disabled:opacity-35"><Plus className="h-4 w-4"/></button>
            </div>
          </div>
          <div>
            <label htmlFor="purchase-email" className="mb-2 block text-sm font-semibold">{t("product.email")}</label>
            <input id="purchase-email" ref={emailInputRef} type="email" autoComplete="email" placeholder={t("product.emailPlaceholder")}
              value={email} onChange={e => handleEmailChange(e.target.value)} aria-invalid={!!emailError} aria-describedby="purchase-email-help"
              className={cn("h-11 w-full rounded-lg border bg-background px-3 text-base focus-visible:outline-primary", emailError ? "border-destructive" : "border-input")} />
            <p id="purchase-email-help" className={cn("mt-1.5 text-xs", emailError ? "text-destructive" : "text-muted-foreground")}>
              {emailError || (zh ? "请填写常用邮箱，用于接收订单通知和找回订单。" : "Use an email address you can access for delivery notices and order lookup.")}
            </p>
          </div>
          <div>
            <h3 className="mb-2 text-sm font-semibold">{t("product.paymentMethod")}</h3>
            <PaymentSelector channels={paymentChannels} selected={selectedPayment} onSelect={setSelectedPayment}/>
            {!paymentChannels.length && selectedPayment !== "wallet" && <p className="text-sm text-muted-foreground">{zh ? "暂无可选外部支付渠道。" : "No external payment methods are available."}</p>}
            {walletAllowed && <WalletCheckout amount={totalPrice.toFixed(2)} method={selectedPayment} select={setSelectedPayment}/>}
            <PurchaseInvoice method={selectedPayment} value={invoiceRequested} change={setInvoiceRequested}/>
          </div>
        </div>

        <div className="mt-6 border-t border-border pt-4">
          <div className="mb-4 flex flex-wrap items-end justify-between gap-2">
            <div><span className="font-semibold">{t("product.totalPrice")}</span><p className="text-xs text-muted-foreground">{symbol}{currentPrice.toFixed(2)} × {quantity}</p></div>
            <strong className="text-3xl font-semibold tracking-tight text-primary tabular-nums">{symbol}{totalPrice.toFixed(2)}</strong>
          </div>
          <Turnstile onSuccess={setTurnstileToken} onError={handleTurnstileReset} className="mb-3" />
          <div className="flex flex-wrap gap-2">
            {loginRequired && !unavailable ? (
              <Link href={loginHref} className="inline-flex min-h-11 flex-1 items-center justify-center rounded-lg bg-primary px-4 text-sm font-semibold text-primary-foreground">{zh ? "登录后购买" : "Sign in to buy"}</Link>
            ) : (
              <button type="button" onClick={handleBuyNow} disabled={submitting || purchaseBlocked || !selectedPayment}
                className="inline-flex min-h-11 flex-1 items-center justify-center gap-2 rounded-lg bg-primary px-4 text-sm font-semibold text-primary-foreground hover:brightness-105 disabled:opacity-50">
                {unavailable ? (zh ? "暂不可购买" : "Unavailable") : isOutOfStock ? t("product.outOfStock") : t("product.buyNow")}
                <ArrowRight aria-hidden className="h-4 w-4"/>
              </button>
            )}
            <button type="button" onClick={handleAddToCart} disabled={purchaseBlocked || loginRequired}
              className="inline-flex min-h-11 items-center justify-center gap-2 rounded-lg border border-border px-4 text-sm font-medium hover:bg-accent disabled:opacity-50">
              <ShoppingCart aria-hidden className="h-4 w-4"/>{t("product.addToCart")}
            </button>
          </div>
        </div>
      </section>
    </div>
  )
}
