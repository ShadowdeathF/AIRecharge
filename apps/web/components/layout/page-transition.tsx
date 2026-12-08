"use client"

import { Suspense, useRef, type ReactNode, type RefObject } from "react"
import { usePathname, useSearchParams } from "next/navigation"
import { useContentMotion } from "@/hooks/use-content-motion"

function ContentMotion({ target }: { target: RefObject<HTMLElement | null> }) {
  const pathname = usePathname()
  const searchParams = useSearchParams()
  const query = searchParams.toString()
  useContentMotion(pathname + (query ? `?${query}` : ""), target)
  return null
}

export function PageTransition({ children, className }: { children: ReactNode; className: string }) {
  const ref = useRef<HTMLElement>(null)
  return (
    <main ref={ref} className={`route-content ${className}`}>
      <Suspense fallback={null}><ContentMotion target={ref} /></Suspense>
      {children}
    </main>
  )
}
