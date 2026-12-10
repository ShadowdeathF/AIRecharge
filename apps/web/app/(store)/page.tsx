import { getCatalogProducts, getCategories, getSiteConfig } from "@/services/api-server"
import { HomeContent } from "./home-content"
import type { Metadata } from "next"
import { SITE_BRAND } from "@/lib/brand"

export async function generateMetadata(): Promise<Metadata> {
  try {
    const config = await getSiteConfig()
    const siteName = config.site_name || SITE_BRAND
    return {
      title: { absolute: siteName },
      description: config.site_description || config.site_slogan || "",
      alternates: { canonical: "/" },
      openGraph: {
        title: siteName,
        siteName,
        description: config.site_description || config.site_slogan || "",
        url: "/",
        ...(config.logo_url ? { images: [{ url: config.logo_url }] } : {}),
      },
    }
  } catch {
    return { title: { absolute: SITE_BRAND } }
  }
}

export default async function HomePage() {
  const [products, categories, config] = await Promise.all([
    getCatalogProducts().catch(() => null),
    getCategories().catch(() => []),
    getSiteConfig().catch(() => null),
  ])

  const jsonLd = {
    "@context": "https://schema.org",
    "@type": "WebSite",
    name: config?.site_name || SITE_BRAND,
    description: config?.site_description || config?.site_slogan || "",
  }

  return (
    <>
      <script
        type="application/ld+json"
        dangerouslySetInnerHTML={{ __html: JSON.stringify(jsonLd) }}
      />
      <HomeContent
        products={products ?? []}
        catalogFailed={products === null}
        categories={categories}
        siteSlogan={config?.site_slogan || ""}
        siteDescription={config?.site_description || ""}
      />
    </>
  )
}
