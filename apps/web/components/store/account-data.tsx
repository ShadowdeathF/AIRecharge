"use client"

import { useEffect, useState } from "react"
import Link from "next/link"
import { useAuth } from "@/lib/context"
import { request } from "@/services/api"

export interface Wallet {
  available_balance: number; frozen_balance: number; total_recharged: number; total_spent: number; total_refunded: number; status: string
}
export interface WalletConfig {
  enabled: boolean; min_amount: number; max_amount: number; quick_amounts: number[]; normal_rate: number; special_rate: number
}
export interface PageData<T> { list: T[]; pagination: { total: number; page_size: number; page: number } }

export function useAccountData<T>(path: string | null, poll = 0) {
  const { user } = useAuth()
  const key = path && user ? user.id + path : null
  const [state, setState] = useState<{key:string; data?:T; error?:string}>()
  const [version, setVersion] = useState(0)
  useEffect(() => {
    if (!path || !key) return
    let active = true
    let timer: ReturnType<typeof setTimeout>
    async function fetchData() {
      try {
        const data = await request<T>(path!)
        if (active) setState({ key:key!, data })
      } catch (error) {
        if (active) setState({key:key!, error:error instanceof Error ? error.message : "读取失败"})
      } finally {
        if (active && poll) timer = setTimeout(fetchData, poll)
      }
    }
    fetchData()
    return () => { active = false; clearTimeout(timer) }
  }, [path, key, version, poll])
  return {data: state?.key === key ? state?.data : undefined, error: state?.key === key ? state?.error : undefined,
    refresh: () => setVersion(v => v + 1)}
}

export function AccountLinks() {
  return <nav aria-label="账户导航" className="my-4 flex flex-wrap gap-x-5 gap-y-2 text-sm text-primary">
    <Link href="/my/account">我的账户</Link><Link href="/my/recharge">账户充值</Link>
    <Link href="/my/transactions">资金明细</Link><Link href="/my/orders">我的订单</Link>
    <Link href="/my/recharge-tasks">充值进度</Link><Link href="/my/invoices">发票管理</Link>
  </nav>
}

export const fieldStyle = "w-full rounded-lg border border-input bg-background px-3 py-2 text-sm"
export const primaryStyle = "rounded-lg bg-primary px-4 py-2 text-sm font-medium text-primary-foreground disabled:opacity-50"

export function ReadStatus({error, retry}: {error?:string; retry:()=>void}) {
  if (!error) return <p role="status" className="text-sm text-muted-foreground">正在读取…</p>
  return <p role="alert" className="text-sm text-destructive">{error} <button type="button" className="underline" onClick={retry}>重新读取</button></p>
}

export function WalletFigures({wallet}: {wallet:Wallet}) {
  const figures = [["可用余额",wallet.available_balance],["冻结余额",wallet.frozen_balance],["累计充值",wallet.total_recharged],["累计消费",wallet.total_spent],["累计退款",wallet.total_refunded]] as const
  return <dl className="grid grid-cols-2 gap-3 sm:grid-cols-3">{figures.map(([label,value]) =>
    <div key={label} className="rounded-lg border bg-card p-4"><dt className="text-sm text-muted-foreground">{label}</dt>
      <dd className="mt-1 text-xl font-semibold tabular-nums">¥{Number(value).toFixed(2)}</dd></div>)}</dl>
}
