import { downloadRequest, request, uploadRequest } from "./api"
import type { PaginatedData } from "@/types"

export type InvoiceType = "NORMAL" | "SPECIAL"
export type InvoiceStatus = "PENDING" | "PROCESSING" | "ISSUED" | "REJECTED" | "CANCELLED"

export const invoiceStatusLabels: Record<InvoiceStatus, string> = {
  PENDING: "待审核", PROCESSING: "待开票", ISSUED: "已开票", REJECTED: "已驳回", CANCELLED: "已撤回",
}
export const invoiceTypeLabels: Record<InvoiceType, string> = { NORMAL: "增值税普通发票", SPECIAL: "增值税专用发票" }
export const emptyInvoiceDetails = { title: "", tax_id: "", email: "", address: "", phone: "", bank_name: "", bank_account: "" }
export type InvoiceDetails = typeof emptyInvoiceDetails
export interface InvoiceProfile { id: string; invoice_type: InvoiceType; details: InvoiceDetails }
export interface InvoiceOrder { id: string; amount: number; paid_at: string }
export interface Invoice extends InvoiceProfile {
  order_id: string
  source: "RECHARGE" | "PRODUCT"
  status: InvoiceStatus
  paid_amount: number
  surcharge: number
  requested_amount: number
  issued_amount?: number
  invoice_number?: string
  reason?: string
  created_at: string
}

function post<T>(path: string, body?: unknown, method = "POST") {
  return request<T>(path, { method, body: body === undefined ? undefined : JSON.stringify(body) })
}

const user = "/user/invoices"
const admin = "/admin/invoices"
export const invoiceApi = {
  list: (page: number) => request<PaginatedData<Invoice>>(`${user}?page=${page}`),
  orders: (page: number) => request<PaginatedData<InvoiceOrder>>(`${user}/orders?page=${page}`),
  profiles: () => request<InvoiceProfile[]>(`${user}/profiles`),
  saveProfile: (id: string | null, invoice_type: InvoiceType, details: InvoiceDetails) =>
    post<InvoiceProfile>(id ? `${user}/profiles/${id}` : `${user}/profiles`, { invoice_type, details }, id ? "PUT" : "POST"),
  deleteProfile: (id: string) => request<void>(`${user}/profiles/${id}`, { method: "DELETE" }),
  apply: (order_id: string, invoice_type: InvoiceType, details: InvoiceDetails) =>
    post<Invoice>(user, { order_id, invoice_type, details }),
  resubmit: (id: string, details: InvoiceDetails) => post<Invoice>(`${user}/${id}/resubmit`, { details }),
  cancel: (id: string) => post<void>(`${user}/${id}/cancel`),
  adminList: (page: number, status: string) =>
    request<PaginatedData<Invoice>>(`${admin}?page=${page}${status ? "&status=" + status : ""}`),
  approve: (id: string) => post<Invoice>(`${admin}/${id}/approve`),
  reject: (id: string, reason: string) => post<Invoice>(`${admin}/${id}/reject`, { reason }),
  issue: (id: string, form: FormData) => uploadRequest<Invoice>(`${admin}/${id}/issue`, form),
  download: (id: string, staff = false) => downloadRequest(`${staff ? admin : user}/${id}/file`),
  export: (status: string) => downloadRequest(`${admin}/export${status ? "?status=" + status : ""}`),
}

export function saveInvoiceFile(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement("a")
  anchor.href = url
  anchor.download = filename
  anchor.click()
  window.setTimeout(() => URL.revokeObjectURL(url), 1000)
}
