"use client"

import { useEffect, useState } from "react"
import { Input } from "@/components/ui/input"
import { invoiceApi, type InvoiceDetails, type InvoiceProfile } from "@/services/invoice-api"

const fields: [keyof InvoiceDetails, string][] = [
  ["title","发票抬头"], ["email","接收邮箱"], ["tax_id","纳税人识别号"],
  ["address","注册地址"], ["phone","注册电话"], ["bank_name","开户银行"], ["bank_account","银行账号"],
]
export const invoiceSelect = "h-10 w-full rounded-md border border-input bg-background px-3 text-sm"

export function InvoiceFields({ invoiceType, value, onChange, showProfiles = true }: {
  invoiceType: string
  value: InvoiceDetails
  onChange: (value: InvoiceDetails) => void
  showProfiles?: boolean
}) {
  const [profiles, setProfiles] = useState<InvoiceProfile[]>([])
  useEffect(() => {
    if (!showProfiles || invoiceType === "NONE") return
    let active = true
    invoiceApi.profiles().then(rows => { if (active) setProfiles(rows) }).catch(() => {})
    return () => { active = false }
  }, [invoiceType, showProfiles])
  if (invoiceType === "NONE") return null
  const special = invoiceType === "SPECIAL"
  const options = profiles.filter(profile => profile.invoice_type === invoiceType)
  return <div className="grid gap-3 sm:grid-cols-2">
    {options.length > 0 && <label className="space-y-1 text-sm sm:col-span-2">常用发票抬头
      <select className={invoiceSelect} value="" onChange={e => {
        const selected = options.find(profile => profile.id === e.target.value)
        if (selected) onChange(selected.details)
      }}><option value="">选择已保存的抬头</option>
        {options.map(profile => <option key={profile.id} value={profile.id}>{profile.details.title} · {profile.details.email}</option>)}
      </select>
    </label>}
    {fields.filter(([key]) => special || ["title","email","tax_id"].includes(key)).map(([key, label]) => {
      const required = special || key !== "tax_id"
      return <label key={key} className="space-y-1 text-sm">{label}{!required && "（个人可留空）"}
        <Input type={key === "email" ? "email" : "text"} required={required} maxLength={key === "tax_id" ? 20 : 255}
          value={value[key] || ""} onChange={e => onChange({ ...value, [key]: e.target.value })} />
      </label>
    })}
  </div>
}
