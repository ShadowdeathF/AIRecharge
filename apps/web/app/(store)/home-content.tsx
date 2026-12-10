"use client"
import Link from "next/link"
import { useAccountData, type Wallet } from "@/components/store/account-data"
import { useEffect, useId, useMemo, useRef, useState, useSyncExternalStore } from "react"
import { AnimatePresence, LayoutGroup, motion } from "motion/react"
import { Search, SlidersHorizontal, Ticket, ReceiptText, ArrowRight, X } from "lucide-react"
import styles from "./shop-home.module.css"
import { useLocale, useSiteConfig, useSearch, type SortKey } from "@/lib/context"
import { ProductCard } from "@/components/store/product-card"
import { CatalogPagination } from "@/components/store/catalog-pagination"
import { paginateCatalog } from "@/lib/catalog-pagination"
import { cn } from "@/lib/utils"
import { useCustomerCatalog } from "@/hooks/use-customer-pricing"
import { SelectionIndicator } from "@/components/ui/selection-indicator"
import type { ProductCard as Product, Category } from "@/types"

interface HomeContentProps { products: Product[]; categories: Category[]; siteSlogan: string; siteDescription: string; catalogFailed?: boolean }
const mobileQuery = "(max-width: 600px)"
const subscribeMobile = (callback: () => void) => { const query = window.matchMedia(mobileQuery); query.addEventListener("change", callback); return () => query.removeEventListener("change", callback) }
const getMobile = () => window.matchMedia(mobileQuery).matches
const getServerMobile = () => false

export function HomeContent({ products: initialProducts, categories, siteSlogan, siteDescription, catalogFailed }: HomeContentProps) {
  const wallet = useAccountData<Wallet>("/wallet", 30000)
  const selectionId = useId()
  const customerPrices = useCustomerCatalog(initialProducts)
  const products = customerPrices.value
  const { locale, t } = useLocale()
  const zh = locale === "zh"
  const { config } = useSiteConfig()
  const { searchQuery, setSearchQuery, sortBy, setSortBy, inStockOnly, setInStockOnly, priceMin, setPriceMin, priceMax, setPriceMax } = useSearch()
  const [category, setCategory] = useState<string | null>(null)
  const [filtersOpen, setFiltersOpen] = useState(false)
  const [page, setPage] = useState(1)
  const catalog = useRef<HTMLElement>(null)
  const mobile = useSyncExternalStore(subscribeMobile, getMobile, getServerMobile)
  const pageSize = 3
  useEffect(() => setPage(1), [category, searchQuery, sortBy, inStockOnly, priceMin, priceMax, pageSize])
  const filtered = useMemo(() => {
    let result = products.filter(p => (!category || p.category_id === category) && (!searchQuery.trim() || p.title.toLowerCase().includes(searchQuery.trim().toLowerCase())) && (!inStockOnly || (p.has_purchasable_option ?? p.stock_available > 0)))
    const min = Number.parseFloat(priceMin), max = Number.parseFloat(priceMax)
    if (!Number.isNaN(min)) result = result.filter(p => p.base_price >= min)
    if (!Number.isNaN(max)) result = result.filter(p => p.base_price <= max)
    switch (sortBy) {
      case "hot": result.sort((a,b) => (b.sales_count || 0) + (b.initial_sales || 0) - (a.sales_count || 0) - (a.initial_sales || 0)); break
      case "price_low": result.sort((a,b) => a.base_price - b.base_price); break
      case "price_high": result.sort((a,b) => b.base_price - a.base_price); break
      case "new": result.sort((a,b) => new Date(b.created_at || 0).getTime() - new Date(a.created_at || 0).getTime()); break
    }
    return result
  }, [products, category, searchQuery, inStockOnly, priceMin, priceMax, sortBy])
  const activeFilters = Boolean(inStockOnly || priceMin || priceMax)
  // Default merchandising follows the merchant's product order within each category.
  // Search, filters and explicit sorting keep every matching result compact and in order.
  const featured = filtered.length > 0 && sortBy === "default" && !searchQuery.trim() && !activeFilters ? filtered[0] : null
  const compactProducts = featured ? filtered.slice(1) : filtered
  const pagination = paginateCatalog(compactProducts, page, pageSize)
  const changePage = (next: number) => {
    setPage(next)
    catalog.current?.scrollIntoView({ block: "start", behavior: window.matchMedia("(prefers-reduced-motion: reduce)").matches ? "auto" : "smooth" })
  }
  const reset = () => { setCategory(null); setSearchQuery(""); setInStockOnly(false); setPriceMin(""); setPriceMax(""); setSortBy("default") }
  // The local starter's generic English copy is replaced, merchant-written copy is preserved.
  const heading = !siteSlogan || siteSlogan === "Instant Keys, Anytime" ? (zh ? "订阅与兑换" : "Subscriptions and redemption") : siteSlogan
  const description = !siteDescription || siteDescription === "Automated delivery, available 24/7." ? (zh ? "选购套餐，或继续处理已经购买的订单。" : "Choose a plan or continue with an existing order.") : siteDescription
  const kcEnabled = process.env.NEXT_PUBLIC_KC_REDEMPTION_ENABLED === "true"
  const heroImage = config?.hero_image_url || "/images/store/hero-key.webp"
  const heroContent = <>
    <picture>{config?.hero_mobile_image_url && <source media="(max-width: 600px)" srcSet={config.hero_mobile_image_url} />}<img className="store-hero-art" src={heroImage} alt="" fetchPriority="high" /></picture>
    <div className="store-hero-copy"><h1>{heading}</h1><p>{description}</p>
      {!config?.hero_link_url && <a className={styles.browse} href="#catalog">{zh ? "选购商品" : "Shop products"} <ArrowRight size={17}/></a>}
    </div>
  </>
  return <div className="store-home">
    <div className={cn(styles.entry, config?.hero_enabled === false && styles.noHero)}>
    {config?.hero_enabled !== false && <section className={cn("store-hero", styles.banner)} data-testid="store-hero">
      {config?.hero_link_url ? <a href={config.hero_link_url} className="block h-full" aria-label={zh ? "查看横幅推荐" : "Explore featured content"}>{heroContent}</a> : heroContent}
    </section>}
    <nav className={styles.tasks} aria-label={zh ? "已购服务" : "After purchase"}>
      {kcEnabled && <Link href="/redeem"><Ticket/><span><strong>{zh ? "使用兑换码" : "Redeem a code"}</strong><small>{zh ? "找到对应商品，继续兑换" : "Find the purchase for your code"}</small></span><ArrowRight/></Link>}
      <Link href="/order/query"><ReceiptText/><span><strong>{zh ? "查询订单" : "Find an order"}</strong><small>{zh ? "取回卡密、查看付款与交付进度" : "Recover codes and check delivery"}</small></span><ArrowRight/></Link>
    </nav></div>
    {wallet.data && <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border bg-card px-4 py-3 text-sm">
      <Link href="/my/account">{zh ? "可用余额" : "Available balance"}　<strong>¥{Number(wallet.data.available_balance).toFixed(2)}</strong></Link>
      <Link className="text-primary underline" href="/my/recharge">{zh ? "账户充值" : "Top up"}</Link>
    </div>}
    <section ref={catalog} id="catalog" className="store-catalog" aria-label={zh ? "商品目录" : "Product catalog"}>
      <h2 className={styles.catalogTitle}>{zh ? "商品目录" : "Product catalog"}</h2>
      {customerPrices.error && <p role="alert" className="text-sm text-destructive mb-3">{customerPrices.error}</p>}
      <div className="store-catalog-toolbar">
        <LayoutGroup id={selectionId}><div className="store-categories" role="group" aria-label={zh ? "商品分类" : "Categories"}>
          <motion.button type="button" whileTap={{ scale: .96 }} onClick={() => setCategory(null)} aria-pressed={!category} className={cn(!category && "active")}>{!category && <SelectionIndicator />}{t("home.allCategories")}</motion.button>
          {categories.map(cat => <motion.button type="button" whileTap={{ scale: .96 }} key={cat.id} onClick={() => setCategory(cat.id)} aria-pressed={category === cat.id} className={cn(category === cat.id && "active")}>{category === cat.id && <SelectionIndicator />}{cat.name}</motion.button>)}
        </div></LayoutGroup>
        <div className="store-catalog-actions">
          <label className="store-catalog-search"><Search size={16} aria-hidden="true" /><input type="search" aria-label={zh ? "搜索商品" : "Search products"} placeholder={zh ? "搜索商品名称" : "Search products"} value={searchQuery} onChange={e => setSearchQuery(e.target.value)} /></label>
          <button type="button" className={cn("store-filter-toggle", (filtersOpen || activeFilters) && "active")} aria-expanded={filtersOpen} aria-controls="catalog-filters" onClick={() => setFiltersOpen(!filtersOpen)}><SlidersHorizontal size={16} /><span>{zh ? "筛选" : "Filters"}</span>{activeFilters && <span className="store-filter-dot" />}</button>
        </div>
      </div>
      {filtersOpen && <div id="catalog-filters" className="store-filters">
        <label>{zh ? "排序" : "Sort"}<select aria-label={zh ? "商品排序" : "Sort products"} value={sortBy} onChange={e => setSortBy(e.target.value as SortKey)}><option value="default">{t("home.sortDefault")}</option><option value="hot">{t("home.sortHot")}</option><option value="price_low">{t("home.sortPriceLow")}</option><option value="price_high">{t("home.sortPriceHigh")}</option><option value="new">{t("home.sortNew")}</option></select></label>
        <label>{zh ? "最低价格" : "Minimum price"}<input type="number" min="0" aria-label={zh ? "最低价格" : "Minimum price"} placeholder="0" value={priceMin} onChange={e => setPriceMin(e.target.value)} /></label>
        <label>{zh ? "最高价格" : "Maximum price"}<input type="number" min="0" aria-label={zh ? "最高价格" : "Maximum price"} placeholder={zh ? "不限" : "Any"} value={priceMax} onChange={e => setPriceMax(e.target.value)} /></label>
        <label className="store-stock-filter"><input type="checkbox" checked={inStockOnly} onChange={e => setInStockOnly(e.target.checked)} />{t("home.filterInStock")}</label>
        <button type="button" className="store-reset" onClick={reset}><X size={15} />{zh ? "重置筛选" : "Reset filters"}</button>
      </div>}
      {catalogFailed && products.length === 0 ? <div className="store-empty" role="alert"><h2>{zh ? "商品目录暂时无法加载" : "Catalog unavailable"}</h2><button onClick={()=>window.location.reload()}>{zh ? "重新加载" : "Try again"}</button></div> :
       filtered.length > 0 ? <div className={cn("store-merchandise", !featured && "store-merchandise-compact", featured && filtered.length === 1 && styles.single)} data-testid="catalog-grid">
        {featured && <ProductCard product={featured} featured priority />}
        <div className="store-product-list">
          <AnimatePresence initial={false} mode="popLayout">{pagination.items.map((product, index) => <ProductCard key={product.id} product={product} priority={!featured && index === 0} />)}</AnimatePresence>
        </div>
      </div> : <div className="store-empty" data-testid="catalog-empty"><Search size={36} strokeWidth={1.3} /><h2>{t("home.noProducts")}</h2><p>{zh ? "试试其他关键词，或调整筛选条件。" : "Try another keyword or adjust your filters."}</p><button type="button" onClick={reset}>{zh ? "重置筛选" : "Reset filters"}</button></div>}
      <CatalogPagination page={pagination.page} totalPages={pagination.totalPages} totalProducts={filtered.length} mobile={mobile} featured={Boolean(featured)} onPage={changePage} />
    </section>
  </div>
}
