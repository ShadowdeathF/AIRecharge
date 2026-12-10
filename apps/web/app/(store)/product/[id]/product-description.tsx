"use client"

import ReactMarkdown from "react-markdown"
import { useLocale } from "@/lib/context"
import type { ProductDetail } from "@/types"

export function ProductDescription({ product }: { product: ProductDetail }) {
  const { t } = useLocale()

  return (
    <details className="rounded-xl border border-border bg-background p-4">
      <summary className="cursor-pointer text-sm font-semibold">{t("product.description")}</summary>

      {product.detail_md ? (
        <div className="prose prose-sm mt-3 max-w-none text-muted-foreground dark:prose-invert">
          <ReactMarkdown>{product.detail_md}</ReactMarkdown>
        </div>
      ) : (
        <p className="mt-3 text-sm leading-relaxed text-muted-foreground">{product.description}</p>
      )}
    </details>
  )
}
