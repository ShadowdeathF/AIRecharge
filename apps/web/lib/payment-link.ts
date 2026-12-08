export function paymentLink(value?: string): string {
  if (!value || value.trim() !== value || /[\\\s]/.test(value)) return ""
  try {
    const url = new URL(value)
    if (!url.hostname || url.username || url.password || url.hash) return ""
    if (url.protocol === "https:") return url.href
    if (url.port || !url.search) return ""
    const wechat = url.protocol === "weixin:" && url.hostname === "wxpay" && url.pathname === "/bizpayurl"
    const alipay = url.protocol === "alipays:" && url.hostname === "platformapi" && url.pathname === "/startapp"
    return wechat || alipay ? url.href : ""
  } catch {
    return ""
  }
}
