"use client"
import Link from "next/link"
import { forwardRef } from "react"
import { motion, useIsPresent } from "motion/react"
import { useMotionPreference } from "@/hooks/use-motion-preference"
import { ArrowRight } from "lucide-react"
import type { ProductCard as ProductCardType } from "@/types"
import { useLocale } from "@/lib/context"
import { cn, getCurrencySymbol } from "@/lib/utils"
import { getProductArtwork } from "@/lib/store-art"
import { ProductArtwork } from "./product-artwork"
export const ProductCard = forwardRef<HTMLElement, { product: ProductCardType; priority?: boolean; featured?: boolean }>(function ProductCard({ product, priority = false, featured = false }, ref) {
  const reduced = useMotionPreference()
  const present = useIsPresent()
  const { locale, t } = useLocale()
  const zh = locale === "zh"
  const url = `/product/${product.id}`
  const available = product.has_purchasable_option ?? product.stock_available > 0
  const stockLabel = available ? (zh ? "可购买" : "Available") : product.stock_available > 0
    ? (zh ? "暂未开放购买" : "Sales unavailable") : (zh ? "暂时缺货" : "Out of stock")
  return <motion.article
    ref={ref}
    tabIndex={-1}
    inert={!present}
    aria-hidden={!present}
    data-motion-presence={present ? "present" : "exit"}
    layout={reduced ? false : "position"}
    initial={false}
    animate={{ opacity: 1, y: 0, scale: 1 }}
    exit={reduced ? { opacity: 0, transition: { duration: 0 } } : { opacity: 0, y: -8, scale: .98, transition: { duration: .16 } }}
    whileTap={reduced ? undefined : { scale: .985 }}
    className={cn("store-product", featured && "store-product-featured")}
    data-testid="catalog-product"
    data-product-id={product.id}
    data-featured={featured || undefined}
  >
    <Link href={url} className="store-product-image" aria-label={product.title}><ProductArtwork src={getProductArtwork(product)} title={product.title} merchant={Boolean(product.cover_url)} priority={priority} contain={featured} /></Link>
    {featured && <span className="store-featured-badge">{zh ? "本期主推" : "Featured"}</span>}
    <div className="store-product-info">
      <Link href={url} className="store-product-title"><h2 title={product.title}>{product.title}</h2></Link>
      <p className="store-product-description">{product.description || ""}</p>
      <div className="store-product-meta"><span className={cn("store-stock", !available && "store-stock-empty")}>{stockLabel}</span><span>{product.has_specs ? (zh ? "查看规格与交付方式" : "See options and delivery") : product.fulfillment_mode === "AUTO_RECHARGE" ? (zh?"账号充值":"Account recharge") : product.fulfillment_mode === "MANUAL_DELIVERY" ? (zh?"人工交付":"Manual delivery") : (zh?"付款后发码":"Code after payment")}</span></div>
      <div className="store-product-bottom"><p className="store-price"><span>{getCurrencySymbol(product.currency)}</span>{product.base_price.toFixed(2)}{product.has_specs && <small>{t("home.startFrom")}</small>}</p><Link href={url} className="store-product-link store-primary-button" title={zh ? `查看 ${product.title} 详情` : `View ${product.title} details`}><span className="store-product-link-label">{zh ? "查看详情" : "View details"}</span><ArrowRight size={16} /></Link></div>
    </div>
  </motion.article>
})
