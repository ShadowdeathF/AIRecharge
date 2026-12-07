import { invoiceStatusLabels, invoiceTypeLabels, type Invoice } from "@/services/invoice-api"

export const invoicePanel = "rounded-xl border border-border bg-card p-4 text-card-foreground sm:p-5"
export const money = (value: number) => "¥" + Number(value).toFixed(2)

export function InvoiceSummary({ row, staff = false }: { row: Invoice; staff?: boolean }) {
  const details = row.details
  return <div className="space-y-3 text-sm">
    <div className="flex flex-wrap items-center justify-between gap-2">
      <h3 className="break-all font-semibold">{details.title}</h3>
      <span className="rounded-full bg-muted px-3 py-1 text-xs">{invoiceStatusLabels[row.status]}</span>
    </div>
    <p>{invoiceTypeLabels[row.invoice_type]} · {row.source === "RECHARGE" ? "账户充值" : "商品购买"}</p>
    <p className="break-all text-muted-foreground">关联订单 {row.order_id}</p>
    <dl className="grid grid-cols-2 gap-2 sm:grid-cols-4">
      {[["实付金额",row.paid_amount], ["开票加价",row.surcharge], ["申请金额",row.requested_amount], ["实开金额",row.issued_amount]]
        .map(([label,value]) => <div key={label}><dt className="text-xs text-muted-foreground">{label}</dt><dd>{value == null ? "—" : money(Number(value))}</dd></div>)}
    </dl>
    <p className="break-all text-muted-foreground">{details.email} · {new Date(row.created_at).toLocaleString()}</p>
    {staff && <dl className="grid gap-2 sm:grid-cols-2">
      {[["税号",details.tax_id],["注册地址",details.address],["注册电话",details.phone],["开户银行",details.bank_name],["银行账户",details.bank_account]]
        .filter(([,v]) => v).map(([label,value]) => <div key={label}><dt className="text-xs text-muted-foreground">{label}</dt><dd className="break-all">{value}</dd></div>)}
    </dl>}
    {row.invoice_number && <p>发票号码 {row.invoice_number}</p>}
    {row.reason && <p className="break-words text-destructive">驳回原因　{row.reason}</p>}
  </div>
}
