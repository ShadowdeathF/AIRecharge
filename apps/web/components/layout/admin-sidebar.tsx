"use client"
import { useEffect, useRef } from "react"
import Link from "next/link"
import { usePathname } from "next/navigation"
import { Box, LayoutDashboard, ShoppingCart, Package, KeyRound, Users, Palette, CreditCard, Settings, ShieldCheck, ScrollText, FolderTree, ChevronLeft, X, LogOut, ExternalLink, ChartNoAxesCombined } from "lucide-react"
import { useAuth, useLocale, useSiteConfig } from "@/lib/context"
import { SITE_BRAND } from "@/lib/brand"
import { cn } from "@/lib/utils"
import { useIsMobile } from "@/hooks/use-mobile"
import { containDialogFocus, lockPageScroll } from "@/lib/dialog-focus"

export const ADMIN_LINKS = [
  { href: "/admin/dashboard", zh: "经营分析", en: "Business overview", icon: LayoutDashboard },
  { href: "/admin/orders", zh: "订单管理", en: "Orders", icon: ShoppingCart },
  { href: "/admin/products", zh: "商品管理", en: "Products", icon: Package },
  { href: "/admin/categories", zh: "商品分类", en: "Categories", icon: FolderTree },
  { href: "/admin/card-keys", zh: "卡密库存", en: "Inventory", icon: KeyRound },
  { href: "/admin/users", zh: "用户管理", en: "Users", icon: Users },
  { href: "/admin/reconciliation", zh: "对账与利润", en: "Reconciliation", icon: ChartNoAxesCombined },
  { href: "/admin/procurement", zh: "采购与成本", en: "Procurement", icon: Package },
  { href: "/admin/profit-sharing", zh: "分成与风险", en: "Profit sharing", icon: Users },
  { href: "/admin/appearance", zh: "站点外观", en: "Site appearance", icon: Palette },
  { href: "/admin/wallet", zh: "余额与资金", en: "Wallet finance", icon: CreditCard },
  { href: "/admin/recharge", zh: "充值履约", en: "Fulfillment", icon: Package },
  { href: "/admin/providers", zh: "充值供应商", en: "Providers", icon: Settings },
  { href: "/admin/invoices", zh: "发票管理", en: "Invoices", icon: ScrollText },
  { href: "/admin/payment-channels", zh: "支付渠道", en: "Payments", icon: CreditCard },
  { href: "/admin/site-config", zh: "网站设置", en: "Site settings", icon: Settings },
  { href: "/admin/risk", zh: "风控管理", en: "Risk controls", icon: ShieldCheck },
  { href: "/admin/operation-logs", zh: "操作日志", en: "Activity log", icon: ScrollText },
]
export function AdminSidebar({ collapsed, mobileOpen, onCollapse, onClose }: { collapsed: boolean; mobileOpen: boolean; onCollapse: () => void; onClose: () => void }) {
  const pathname = usePathname()
  const { locale } = useLocale()
  const { config } = useSiteConfig()
  const { logout } = useAuth()
  const sidebar = useRef<HTMLElement>(null)
  const isMobile = useIsMobile()
  const zh = locale === "zh"
  useEffect(() => {
    if (!isMobile || !mobileOpen || !sidebar.current) return
    const releaseScroll = lockPageScroll()
    const releaseFocus = containDialogFocus(sidebar.current)
    const frame = requestAnimationFrame(() => sidebar.current?.querySelector<HTMLElement>('[aria-current="page"]')?.focus({ preventScroll: true }))
    const escape = (event: KeyboardEvent) => {
      if (event.key === "Escape") { event.preventDefault(); onClose() }
    }
    document.addEventListener("keydown", escape)
    return () => {
      document.removeEventListener("keydown", escape)
      cancelAnimationFrame(frame)
      releaseFocus()
      releaseScroll()
    }
  }, [isMobile, mobileOpen, onClose])
  useEffect(() => { if (!isMobile) onClose() }, [isMobile, onClose])
  return <>
    {mobileOpen && <button type="button" className="admin-nav-backdrop" onClick={onClose} aria-label={zh ? "关闭导航" : "Close navigation"} />}
    <aside ref={sidebar} id="admin-navigation" role={isMobile && mobileOpen ? "dialog" : undefined} aria-modal={isMobile && mobileOpen ? true : undefined} aria-label={zh ? "后台导航" : "Admin navigation"} tabIndex={-1} inert={isMobile && !mobileOpen} className={cn("admin-sidebar", collapsed && "is-collapsed", mobileOpen && "is-mobile-open")}>
      <div className="admin-brand-row"><Link href="/" className="admin-brand" title={config?.site_name || SITE_BRAND}>
        {config?.logo_url ? <img src={config.logo_url} alt="" /> : <Box size={27} strokeWidth={1.8} />}<span>{config?.site_name || SITE_BRAND}</span>
      </Link><button type="button" className="admin-sidebar-close" aria-label={zh ? "关闭导航" : "Close navigation"} onClick={onClose}><X size={19} /></button></div>
      <nav className="admin-nav" aria-label={zh ? "后台导航" : "Admin navigation"}>
        {ADMIN_LINKS.map((link,i) => <Link key={link.href} href={link.href} onClick={onClose} title={zh ? link.zh : link.en} aria-current={pathname === link.href ? "page" : undefined} className={cn(pathname === link.href && "active", i === 6 && "admin-nav-section")}><link.icon size={18} strokeWidth={1.7} /><span>{zh ? link.zh : link.en}</span></Link>)}
      </nav>
      <div className="admin-sidebar-footer"><Link href="/"><ExternalLink size={17} /><span>{zh ? "查看商城" : "View store"}</span></Link><button type="button" onClick={logout}><LogOut size={17} /><span>{zh ? "退出登录" : "Sign out"}</span></button><button type="button" className="admin-collapse" onClick={onCollapse} aria-expanded={!collapsed} aria-label={collapsed ? (zh ? "展开侧栏" : "Expand sidebar") : (zh ? "收起侧栏" : "Collapse sidebar")}><ChevronLeft size={17} className={cn(collapsed && "rotate-180")} /><span>{zh ? "收起侧栏" : "Collapse"}</span></button></div>
    </aside>
  </>
}
