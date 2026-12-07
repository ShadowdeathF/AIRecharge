export function scaled(value: string | number, places: number): bigint | null {
  const parts = String(value).match(/^(\d{1,12})(?:\.(\d+))?$/)
  if (!parts || (parts[2]?.length ?? 0) > places) return null
  return BigInt(parts[1] + (parts[2] || "").padEnd(places, "0"))
}

export function currency(cents: bigint) {
  const sign = cents < 0 ? "-" : ""
  const digits = (cents < 0 ? -cents : cents).toString().padStart(3, "0")
  return sign + digits.slice(0, -2) + "." + digits.slice(-2)
}

export function rechargeQuote(amount: string, rate: string | number) {
  const cents = scaled(amount, 2)
  const fraction = scaled(rate, 6)
  if (cents === null || fraction === null || cents <= 0) return null
  const fee = (cents * fraction + BigInt(500000)) / BigInt(1000000)
  return { amount: currency(cents), surcharge: currency(fee), total: currency(cents + fee) }
}
