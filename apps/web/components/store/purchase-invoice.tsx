"use client"
import { useAuth } from "@/lib/context"

export function PurchaseInvoice({method,value,change}:{method:string;value:boolean;change:(value:boolean)=>void}) {
  const {user}=useAuth()
  if (!user || method==="wallet") return null
  return <label className="mt-4 flex items-center gap-2 text-sm"><input type="checkbox" checked={value} onChange={e=>change(e.target.checked)}/> 付款后申请商品发票</label>
}
