"use client"
import Link from "next/link"
import { useRequireAuth } from "@/lib/hooks"
import { AccountLinks, WalletFigures, ReadStatus, useAccountData, type Wallet } from "@/components/store/account-data"

export default function AccountPage() {
  const user = useRequireAuth()
  const wallet = useAccountData<Wallet>("/wallet")
  if (!user) return null
  return <main className="mx-auto max-w-3xl space-y-5"><h1 className="text-2xl font-bold">我的账户</h1>
    <AccountLinks/>{wallet.data ? <><WalletFigures wallet={wallet.data}/><p>账户状态 · {wallet.data.status}</p></> : <ReadStatus error={wallet.error} retry={wallet.refresh}/>}
    <Link className="inline-block rounded-lg bg-primary px-5 py-2 text-primary-foreground" href="/my/recharge">账户充值</Link></main>
}
