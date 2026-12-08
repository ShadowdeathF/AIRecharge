"use client"

import { useEffect, useState, type FormEvent, type ReactNode } from "react"
import { adminWalletApi as api, type WalletAccount, type WalletEntry, type RechargeEntry, type WalletRules, type Reconciliation } from "@/services/admin-wallet-api"
import { FinanceButton, FinanceField, FinanceMetric, FinanceMoney, FinanceModal, FinancePager, FinanceState, FinanceTabs, useFinanceAction, useFinanceData } from "@/components/admin/finance/ui"

const tabs = [
  {key:"summary",label:"财务统计"}, {key:"accounts",label:"余额账户"}, {key:"entries",label:"资金流水"},
  {key:"recharges",label:"充值订单"}, {key:"reconcile",label:"渠道对账"}, {key:"rules",label:"充值配置"},
]
const uuid = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
const typeLabels: Record<string,string> = {RECHARGE:"充值到账", PURCHASE:"余额消费", REFUND:"订单退款", FREEZE:"冻结", UNFREEZE:"解冻", ADJUST:"余额调整"}
const orderLabels: Record<string,string> = {PENDING:"待支付",PAID:"已付款",DELIVERED:"已完成",EXPIRED:"已关闭",REFUNDED:"已退款"}
const differenceLabels: Record<string,string> = { PLATFORM_ONLY:"仅渠道有记录", STORE_ONLY:"仅商城有记录", REFERENCE_MISMATCH:"交易号不一致", AMOUNT_MISMATCH:"实收金额不一致" }
const metricLabels: Record<string,string> = {
  actual_receipts:"实际收款",credited_amount:"充值到账",surcharge_amount:"开票加价",payment_fees:"支付手续费",
  outstanding_balance:"当前未消费余额",consumed_amount:"余额消费",refunded_amount:"余额退款",sales_revenue:"商品销售收入",
  procurement_cost:"商品采购成本",gross_profit:"商品毛利润",contribution_profit:"经营贡献利润",mock_receipts:"模拟支付金额",
}
function today() {
  const now = new Date()
  return `${now.getFullYear()}-${String(now.getMonth()+1).padStart(2,"0")}-${String(now.getDate()).padStart(2,"0")}`
}
function stringValue(form: FormData, key: string) {return String(form.get(key) || "").trim()}
function DateFields({start,end}:{start:string;end:string}) {
  return <><FinanceField label="开始日期"><input type="date" name="start" defaultValue={start} required/></FinanceField>
    <FinanceField label="结束日期"><input type="date" name="end" defaultValue={end} required/></FinanceField></>
}
function WalletSummary() {
  const [filters,setFilters] = useState<Record<string,string>>(()=>({start:today().slice(0,8)+"01",end:today()}))
  const state = useFinanceData(()=>api.summary(filters),[filters])
  return <>
    <form className="fn-form-grid" onSubmit={e=>{
      e.preventDefault()
      const values=Array.from(new FormData(e.currentTarget),([key,value])=>[key,String(value).trim()])
      setFilters(Object.fromEntries(values))
    }}>
      <DateFields start={filters.start} end={filters.end}/>
      {[["user_id","用户编号"],["product_id","商品编号"],["provider_code","供应商编码"],["payment_method","支付渠道编码"]].map(([name,label])=>
        <FinanceField key={name} label={label}><input name={name} pattern={name.endsWith("_id") ? uuid : undefined} placeholder="全部"/></FinanceField>)}
      <FinanceButton type="submit" primary>查询统计</FinanceButton>
    </form>
    <FinanceState {...state} retry={state.refresh}/>
    {state.data && <>
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">{Object.entries(metricLabels).map(([key,label])=>
        <FinanceMetric key={key} label={label} value={<FinanceMoney value={state.data![key]}/>}/>)}</div>
      <p className="text-sm text-muted-foreground">手续费待核实 {String(state.data.unknown_fee_count ?? 0)} 笔，采购成本待确认 {String(state.data.missing_cost_count ?? 0)} 笔。</p>
    </>}
  </>
}

function Adjustment({account,done,close}:{account:WalletAccount;done:()=>void;close:()=>void}) {
  const action = useFinanceAction()
  const [type,setType] = useState("ADJUST")
  const [requestId,setRequestId] = useState(()=>crypto.randomUUID())
  function submit(e:FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const form=new FormData(e.currentTarget)
    if (type==="STATUS") {
      void action.run(()=>api.setStatus(account.user_id,account.status==="ACTIVE"?"SUSPENDED":"ACTIVE",stringValue(form,"reason")),"账户状态已更新",done)
      return
    }
    void action.run(()=>api.adjust(account.user_id,{type,amount:stringValue(form,"amount"),reason:stringValue(form,"reason"),request_id:requestId}),
      "余额变动已登记",done)
  }
  return <FinanceModal title="管理余额账户" onClose={close}>
    <p className="break-all text-sm">用户 {account.user_id} · 可用 <FinanceMoney value={account.available_balance}/> · 冻结 <FinanceMoney value={account.frozen_balance}/></p>
    <form className="fn-form-grid" onSubmit={submit} onChange={()=>setRequestId(crypto.randomUUID())}>
      <FinanceField label="调整类型"><select value={type} onChange={e=>setType(e.target.value)}>
        {["ADJUST","FREEZE","UNFREEZE"].map(k=><option key={k} value={k}>{typeLabels[k]}</option>)}
        <option value="STATUS">{account.status==="ACTIVE"?"暂停余额消费":"恢复余额消费"}</option></select></FinanceField>
      {type!=="STATUS" && <FinanceField label="调整金额（元）" hint={type==="ADJUST"?"正数增加，负数扣减。":undefined}><input name="amount" type="number" step="0.01" min={type==="ADJUST"?undefined:"0.01"} required/></FinanceField>}
      <FinanceField label="调整原因" wide><input name="reason" required maxLength={500}/></FinanceField>
      <FinanceButton type="submit" primary busy={action.busy}>{type==="STATUS"?"确认状态变更":"确认并登记流水"}</FinanceButton>
    </form>
  </FinanceModal>
}

function Refund({entry,done,close}:{entry: WalletEntry;done:()=>void;close:()=>void}) {
  const action=useFinanceAction()
  return <FinanceModal title="退回订单余额" onClose={close} description="仅已付款且符合退款条件的订单可退回原余额账户。">
    <p className="break-all text-sm">订单 {entry.business_order_id} · 消费变动 <FinanceMoney value={entry.amount}/></p>
    <form className="fn-form-grid" onSubmit={e=>{
      e.preventDefault(); const reason=stringValue(new FormData(e.currentTarget),"reason")
      void action.run(()=>api.refund(entry.business_order_id,reason),"退款已登记",done)
    }}><FinanceField wide label="退款原因"><input name="reason" required maxLength={500}/></FinanceField>
      <FinanceButton type="submit" busy={action.busy} primary>确认全额退回余额</FinanceButton>
    </form>
  </FinanceModal>
}

function WalletRecords({tab,initialUser}:{tab:string;initialUser:string}) {
  const [user,setUser] = useState(initialUser)
  const [page,setPage] = useState(1)
  const [account,setAccount] = useState<WalletAccount|null>(null)
  const [refund,setRefund] = useState<WalletEntry|null>(null)
  type Row = WalletAccount | WalletEntry | RechargeEntry
  const list=useFinanceData<{list:Row[];pagination:{total:number}}>(()=>
    tab==="accounts"?api.accounts(page,user):tab==="entries"?api.entries(page,user):api.recharges(page,user),[tab,page,user])
  const done=()=>{setAccount(null);setRefund(null);list.refresh()}
  function cells(row:Row): [string,ReactNode][] {
    if ("available_balance" in row) return [
      ["可用余额",<FinanceMoney value={row.available_balance}/>],["冻结余额",<FinanceMoney value={row.frozen_balance}/>],
      ["累计充值",<FinanceMoney value={row.total_recharged}/>],["累计消费",<FinanceMoney value={row.total_spent}/>],
      ["累计退款",<FinanceMoney value={row.total_refunded}/>],["状态",row.status==="ACTIVE"?"正常":row.status==="SUSPENDED"?"已暂停消费":row.status],
    ]
    if ("transaction_type" in row) return [
      ["流水号",row.transaction_no],["类型",typeLabels[row.transaction_type]||row.transaction_type],["业务编号",row.business_order_id],
      ["变动金额",<FinanceMoney value={row.amount}/>],["变动前可用",<FinanceMoney value={row.balance_before}/>],
      ["变动后可用",<FinanceMoney value={row.balance_after}/>],["变动前冻结",<FinanceMoney value={row.frozen_before}/>],
      ["变动后冻结",<FinanceMoney value={row.frozen_after}/>],["时间",new Date(row.created_at).toLocaleString()],
      ["备注",row.remark || "—"],["操作员",row.actor_id||"系统"],
    ]
    return [["订单号",row.order_id],["状态",orderLabels[row.status]||row.status],["支付渠道",row.payment_method],
      ["应付金额",<FinanceMoney value={row.actual_amount}/>],["充值面额",<FinanceMoney value={row.credited_amount}/>],
      ["开票加价",<FinanceMoney value={row.surcharge_amount}/>],["发票类型",row.invoice_type==="NONE"?"无需发票":row.invoice_type==="SPECIAL"?"专票":"普票"],
      ["创建时间",new Date(row.created_at).toLocaleString()]]
  }
  return <>
    <form className="fn-form-grid" onSubmit={e=>{
      e.preventDefault();setUser(stringValue(new FormData(e.currentTarget),"user"));setPage(1)
    }}><FinanceField label="按用户编号筛选"><input name="user" defaultValue={initialUser} pattern={uuid} placeholder="全部用户"/></FinanceField>
      <FinanceButton type="submit">查询</FinanceButton>
    </form>
    <FinanceState {...list} retry={list.refresh} empty={list.data?.list.length===0}/>
    {list.data?.list.map(row=><article className="space-y-3 rounded-lg border bg-card p-4" key={"transaction_no" in row?row.transaction_no:"order_id" in row?row.order_id:row.user_id}>
      <h3 className="break-all text-sm font-semibold">用户 {row.user_id}</h3>
      <dl className="grid gap-3 sm:grid-cols-3">{cells(row).map(([label,value])=><div key={label}><dt className="text-xs text-muted-foreground">{label}</dt><dd className="break-all text-sm">{value}</dd></div>)}</dl>
      {"available_balance" in row && <FinanceButton onClick={()=>setAccount(row)}>管理账户</FinanceButton>}
      {"transaction_type" in row && row.transaction_type==="PURCHASE" && <FinanceButton onClick={()=>setRefund(row)}>申请余额退款</FinanceButton>}
    </article>)}
    {list.data && <FinancePager page={page} onPage={setPage} total={list.data.pagination.total}/>}
    {account && <Adjustment account={account} done={done} close={()=>setAccount(null)}/>}
    {refund && <Refund entry={refund} done={done} close={()=>setRefund(null)}/>}
  </>
}

function RulesForm({rules,refresh}:{rules:WalletRules;refresh:()=>void}) {
  const action=useFinanceAction()
  function submit(e:FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const form=new FormData(e.currentTarget)
    const data={enabled:form.get("enabled")==="on",min_amount:stringValue(form,"min_amount"),max_amount:stringValue(form,"max_amount"),
      quick_amounts:stringValue(form,"quick_amounts").split(/[，,\s]+/).filter(Boolean),
      normal_rate:stringValue(form,"normal_rate"),special_rate:stringValue(form,"special_rate")}
    void action.run(()=>api.configure(data),"充值规则已保存",refresh)
  }
  return <form className="fn-form-grid" onSubmit={submit}>
    <label className="flex items-center gap-2"><input type="checkbox" name="enabled" defaultChecked={rules.enabled}/>启用账户充值和余额支付</label>
    {(["min_amount","max_amount","normal_rate","special_rate"] as const).map((key,i)=><FinanceField key={key}
      label={["最低充值金额（元）","最高充值金额（元）","普票加价比例","专票加价比例"][i]} hint={i>=2?"按小数填写，如 0.05 表示 5%。":undefined}>
      <input type="number" name={key} min={i<2?"0.01":"0"} max={i<2?undefined:"1"} step={i<2?"0.01":"0.000001"} required defaultValue={rules[key]}/>
    </FinanceField>)}
    <FinanceField label="快捷充值金额（元）" hint="用逗号分隔，每项均须位于充值范围内。"><input name="quick_amounts" defaultValue={rules.quick_amounts.join(", ")}/></FinanceField>
    <FinanceButton type="submit" primary busy={action.busy}>保存配置</FinanceButton>
  </form>
}
function Rules() {
  const state=useFinanceData(api.config)
  return <><FinanceState {...state} retry={state.refresh}/>{state.data && <RulesForm rules={state.data} refresh={state.refresh}/>}</>
}

function Reconcile() {
  const action=useFinanceAction()
  const [result,setResult]=useState<Reconciliation|null>(null)
  function submit(e:FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const form=new FormData(e.currentTarget)
    setResult(null)
    void action.run(async()=>{
      const entries=stringValue(form,"statement").split(/\r?\n/).filter(line=>line.trim()).map((line,i)=>{
        const values=line.trim().split(/[,，\t]/).map(cell=>cell.trim())
        if (values.length!==3 || !new RegExp("^"+uuid+"$").test(values[0]) || !values[1] || !/^\d+(?:\.\d{1,2})?$/.test(values[2])) throw new Error("第 "+(i+1)+" 行格式无效，请核对订单号、交易号和金额")
        return {order_id:values[0],trade_no:values[1],amount:values[2]}
      })
      return api.reconcile({start:stringValue(form,"start"),end:stringValue(form,"end"),payment_method:stringValue(form,"payment_method"),entries})
    },"对账已完成",setResult)
  }
  return <>
    <form className="fn-form-grid" onSubmit={submit}>
      <DateFields start={today()} end={today()}/>
      <FinanceField label="支付渠道"><select name="payment_method"><option value="alipay">支付宝</option><option value="wechat">微信</option></select></FinanceField>
      <FinanceField wide label="渠道账单" hint="每行填写商城订单号、渠道交易号、实收金额。用逗号或制表符分隔，省略表头。">
        <textarea rows={7} name="statement" placeholder="商城订单号,渠道交易号,100.00"/>
      </FinanceField>
      <FinanceButton primary busy={action.busy} type="submit">核对账单</FinanceButton>
    </form>
    {result && <section className="space-y-3"><h2 className="font-semibold">匹配 {result.matched_count} 笔，差异 {result.differences.length} 笔</h2>
      {result.differences.map((row,i)=><article key={i} className="rounded-lg border p-3 text-sm"><strong>{differenceLabels[row.status]||row.status}</strong>
        <p className="break-all">商城订单 {row.order_id || "—"}</p><p>商城金额 <FinanceMoney value={row.expected_amount}/> · 渠道金额 <FinanceMoney value={row.statement_amount}/></p></article>)}
    </section>}
  </>
}

export default function AdminWalletPage() {
  const [tab,setTab]=useState("summary")
  const [user,setUser]=useState("")
  useEffect(()=>{
    const id=new URLSearchParams(window.location.search).get("user_id")
    if(id){setUser(id);setTab("accounts")}
  },[])
  return <main className="finance-page mx-auto max-w-6xl space-y-5 p-4 sm:p-6">
    <h1 className="text-2xl font-bold">钱包与财务</h1>
    <FinanceTabs tabs={tabs} value={tab} onChange={setTab}/>
    {tab==="summary"?<WalletSummary/>:tab==="rules"?<Rules/>:tab==="reconcile"?<Reconcile/>:<WalletRecords key={tab+user} tab={tab} initialUser={user}/>}
  </main>
}
