"use client"
import Link from "next/link"
import { useAuth } from "@/lib/context"
import { currency, scaled } from "@/lib/recharge-money"
import { useAccountData, type Wallet, type WalletConfig } from "./account-data"

export function WalletCheckout({amount,method,select}: {amount:string;method:string;select:(method:string)=>void}) {
  const {user} = useAuth()
  const rules = useAccountData<WalletConfig>(user ? "/wallet/config" : null)
  const account = useAccountData<Wallet>(rules.data?.enabled ? "/wallet" : null)
  if (!user || !rules.data?.enabled || !account.data) return null
  const balance = scaled(account.data.available_balance,2)
  const total = scaled(amount,2)
  if (balance === null || total === null) return null
  const enough = balance >= total
  return <div className="mt-3 space-y-2 text-sm"><button type="button" aria-pressed={method==="wallet"} disabled={!enough}
    className={"rounded-lg border px-3 py-2 disabled:opacity-50 "+(method==="wallet"?"border-primary text-primary":"")} onClick={()=>select("wallet")}>余额支付 · ¥{currency(balance)}</button>
    {!enough ? <p>余额不足，<Link className="text-primary underline" href="/my/recharge">前往充值</Link></p>
    : method==="wallet" && <p>支付后余额 ¥{currency(balance-total)}</p>}
    <p className="text-muted-foreground">{method==="wallet"?"余额消费的发票按充值订单管理。":"开票需求可在付款后通过发票管理提交。"}</p>
  </div>
}
