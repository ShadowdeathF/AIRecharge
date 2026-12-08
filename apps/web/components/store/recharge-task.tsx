"use client"

import { useState } from "react"
import { request } from "@/services/api"
import { ReadStatus, primaryStyle } from "./account-data"

const checkLabels = {
  authorization_valid: "授权有效", email_verified: "邮箱已验证", personal_account: "个人账号",
  active_subscription: "已有有效订阅", grace_period: "处于宽限期", account_restricted: "账号受限",
  task_in_progress: "已有进行中任务",
} as const

const reasons:Record<string,string> = {
  credentials_expired:"授权已失效，请重新授权。", email_verification_required:"邮箱尚未验证，请完成邮箱验证后重新授权。",
  account_not_personal:"请改用个人账号重新授权。", account_restricted:"账号受限，请解除限制后重新授权。",
  account_in_use:"账号有其他在途任务，待其结束后再检测。", already_active:"账号已有订阅，请联系售后。",
  subscription_grace_period:"订阅仍处于宽限期，请联系售后。", mock_verification_expired:"模拟验证已过期，上游确认未扣款。",
}

export interface RechargeTask {
  eligibility_checks?:Partial<Record<keyof typeof checkLabels,boolean>>;
  user_id?:string; id:string; order_id:string; product_title:string; spec_name?:string; provider_code:string; status:string;
  payment_state:string; upstream_payment_state:string; entitlement_state:string; qualification_state:string;
  account_email?:string; progress?:number; failure_message?:string; verification_url?:string; verification_expires_at?:string;
  upstream_task_id?:string; created_at:string; completed_at?:string; card_mask?:string
}
export const taskLabels:Record<string,string> = {
  WAIT_AUTHORIZATION:"等待授权", CHECKING:"检测资格中", QUEUED:"等待充值", PROCESSING:"充值中", VERIFYING:"等待人工验证",
  ENTITLEMENT_PENDING:"等待权益生效", COMPLETED:"权益已确认", FAILED:"充值失败", MANUAL_REVIEW:"人工核实", CLOSED:"已关闭"
}
export function TaskStatus({task,refresh,admin=false}: {task:RechargeTask;refresh:()=>void;admin?:boolean}) {
  const [working,setWorking] = useState(false)
  const [verifiedTask,setVerifiedTask] = useState("")
  const [error,setError] = useState("")
  async function act(action:"authorize"|"mock-verify") {
    setWorking(true); setError("")
    try {
      await request("/user/recharge-tasks/"+task.id+"/"+action,{method:"POST"})
      if(action==="mock-verify") setVerifiedTask(task.id)
      refresh()
    }
    catch (err) { setError(err instanceof Error ? err.message : "操作失败") }
    finally { setWorking(false) }
  }
  const verify = task.verification_url && task.verification_expires_at && Date.parse(task.verification_expires_at)>Date.now()
    && /^https:\/\/cdk\.ai-club\.win\/verify\/[A-Za-z0-9_.~-]+$/.test(task.verification_url)
  return <article className="space-y-3 rounded-lg border bg-card p-4">
    <header className="flex flex-wrap items-center justify-between gap-2"><h2 className="font-semibold">{task.product_title} {task.spec_name}</h2><span className="rounded-full bg-muted px-3 py-1 text-xs">{taskLabels[task.status] || task.status}</span></header>
    <p className="break-all text-xs text-muted-foreground">订单 {task.order_id} · {task.provider_code === "MOCK" ? "模拟充值" : task.provider_code} · {task.created_at}</p>
    <dl className="grid grid-cols-2 gap-2 text-sm sm:grid-cols-4">{[["商城付款",task.payment_state],["账号资格",task.qualification_state],["上游付款",task.upstream_payment_state],["会员权益",task.entitlement_state]].map(([name,value])=><div key={name}><dt className="text-muted-foreground">{name}</dt><dd>{value || "待确认"}</dd></div>)}</dl>
    {task.eligibility_checks && <dl className="grid grid-cols-2 gap-2 text-sm sm:grid-cols-3">
      {(Object.keys(checkLabels) as Array<keyof typeof checkLabels>).map(key=><div key={key}>
        <dt className="text-muted-foreground">{checkLabels[key]}</dt>
        <dd>{task.eligibility_checks?.[key] == null ? "未检查" : task.eligibility_checks[key] ? "是" : "否"}</dd>
      </div>)}
    </dl>}
    {task.account_email && <p className="text-sm">充值账号　{task.account_email}</p>}
    {task.progress != null && <label className="flex items-center gap-2 text-sm">上游进度 <progress value={task.progress} max={100}/> {task.progress}%</label>}
    {task.failure_message && <p className="text-sm text-destructive">{reasons[task.failure_message] || task.failure_message}</p>}
    {task.completed_at && <p className="text-xs">完成时间 {task.completed_at}</p>}
    {!admin && task.status==="WAIT_AUTHORIZATION" && task.provider_code==="MOCK" && <div><p className="mb-2 text-sm">授权后将使用测试账号检查资格并提交模拟兑换。</p><button type="button" className={primaryStyle} disabled={working} onClick={()=>act("authorize")}>{task.qualification_state==="INELIGIBLE" ? "重新授权并检测模拟账号" : "授权并检测模拟账号"}</button></div>}
    {task.status==="VERIFYING" && task.provider_code==="MOCK" && <div className="space-y-2 text-sm">
      <p>模拟供应商正在等待测试验证。{task.verification_expires_at && <>截止 {new Date(task.verification_expires_at).toLocaleString("zh-CN")}。</>}</p>
      {verifiedTask===task.id && <p role="status">已完成模拟验证，等待后台查单。</p>}
      {!admin && verifiedTask!==task.id && task.verification_expires_at && Date.parse(task.verification_expires_at)>Date.now() &&
        <button type="button" className={primaryStyle} disabled={working} onClick={()=>act("mock-verify")}>完成模拟验证</button>}
    </div>}
    {task.status==="VERIFYING" && task.provider_code!=="MOCK" && (verify ? <a className="text-primary underline" target="_blank" rel="noreferrer" href={task.verification_url}>前往上游安全验证 · 截止 {task.verification_expires_at}</a> : <p>正在等待上游验证结果</p>)}
    {admin && <p className="break-all text-xs">用户 {task.user_id} · 上游任务 {task.upstream_task_id || "—"} · 库存 {task.card_mask || "—"}</p>}
    {error && <ReadStatus error={error} retry={refresh}/>}
  </article>
}
