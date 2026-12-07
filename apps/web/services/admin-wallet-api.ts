import { request } from "./api"
import type { PaginatedData } from "@/types"

export type Amount = string | number
export interface WalletAccount {
  user_id: string; available_balance: Amount; frozen_balance: Amount
  total_recharged: Amount; total_spent: Amount; total_refunded: Amount; status: string
}
export interface WalletEntry {
  transaction_no: string; user_id: string; transaction_type: string; business_order_id: string
  amount: Amount; balance_before: Amount; balance_after: Amount; frozen_before: Amount; frozen_after: Amount
  remark?: string; actor_id?: string; created_at: string
}
export interface RechargeEntry {
  user_id: string; order_id: string; credited_amount: Amount; surcharge_amount: Amount; surcharge_rate: Amount
  invoice_type: string; actual_amount: Amount; status: string; payment_method: string; created_at: string
}
export interface WalletRules {
  enabled: boolean; min_amount: Amount; max_amount: Amount; quick_amounts: Amount[]; normal_rate: Amount; special_rate: Amount
}
export interface StatementEntry { order_id: string; trade_no: string; amount: string }
export interface Reconciliation { matched_count: number; differences: {
  order_id?: string; status: string; expected_amount?: Amount; statement_amount?: Amount
}[] }
export type Summary = Record<string, Amount | null>

const base = "/admin/wallet"
const send = <T>(path: string, body: unknown, method = "POST") =>
  request<T>(base + path, { method, body: JSON.stringify(body) })
const list = <T>(path: string, page: number, user: string) => {
  const query = new URLSearchParams({ page: String(page), page_size: "20" })
  if (user) query.set("user_id", user)
  return request<PaginatedData<T>>(base + path + "?" + query)
}
export const adminWalletApi = {
  accounts: (page: number, user: string) => list<WalletAccount>("/accounts",page,user),
  entries: (page: number, user: string) => list<WalletEntry>("/transactions",page,user),
  recharges: (page: number, user: string) => list<RechargeEntry>("/recharges",page,user),
  config: () => request<WalletRules>(base + "/config"),
  configure: (rules: WalletRules) => send<WalletRules>("/config",rules,"PUT"),
  summary: (filters: Record<string,string>) => {
    const query = new URLSearchParams(Object.entries(filters).filter(([,value])=>!!value))
    return request<Summary>(base + "/summary?" + query)
  },
  adjust: (user: string, input: { type: string; amount: string; reason: string; request_id: string }) =>
    send<WalletEntry>(`/accounts/${user}/adjust`,input),
  setStatus: (user: string, status: string, reason: string) =>
    send<WalletAccount>(`/accounts/${user}/status`,{status,reason},"PUT"),
  refund: (order: string, reason: string) => send<{status:string}>(`/orders/${order}/refund`,{ reason }),
  reconcile: (input: { start:string; end:string; payment_method:string; entries:StatementEntry[] }) =>
    send<Reconciliation>("/reconcile",input),
}
