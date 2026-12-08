"use client"

import { useEffect, type RefObject } from "react"
import { animateContent } from "@/lib/motion"

export function useContentMotion(trigger: string, target: RefObject<HTMLElement | null>) {
  useEffect(() => {
    const preference = window.matchMedia("(prefers-reduced-motion: reduce)")
    const animation = animateContent(target.current, preference.matches)
    const handlePreference = () => {
      if (preference.matches) animation?.cancel()
    }
    preference.addEventListener("change", handlePreference)
    return () => {
      preference.removeEventListener("change", handlePreference)
      animation?.cancel()
    }
  }, [trigger, target])
}
