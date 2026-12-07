const assert = require("node:assert/strict")

const ids = Object.fromEntries(["user","order","invoice","profile","topup","tx","task","product","card","external"].map(
  (key,index) => [key, "00000000-0000-4000-8000-" + String(index + 1).padStart(12,"0")]))
const now = "2026-12-01T12:00:00"
const pageOf = list => ({list,pagination:{page:1,page_size:20,total:list.length}})
const pdf = Buffer.from("%PDF-1.7\ncommerce test\n%%EOF","ascii")

function createFixture() {
  const requests=[]
  const user={id:ids.user,username:"UI buyer",email:"buyer@example.test",role:"USER",created_at:now}
  const wallet={user_id:ids.user,available_balance:500,frozen_balance:0,total_recharged:500,total_spent:0,total_refunded:0,status:"ACTIVE"}
  const entry={user_id:ids.user,transaction_no:ids.tx,business_order_id:ids.topup,transaction_type:"RECHARGE",
    amount:500,balance_before:0,balance_after:500,frozen_before:0,frozen_after:0,remark:"测试入账",created_at:now}
  let rules={enabled:true,min_amount:1,max_amount:10000,quick_amounts:[100,500,1000],normal_rate:0.05,special_rate:0.1}
  let invoice, profile, topup
  const task={id:ids.task,order_id:ids.order,status:"WAIT_AUTHORIZATION",provider_code:"MOCK",product_title:"模拟月度订阅",
    payment_state:"PAID",qualification_state:"PENDING",upstream_payment_state:"UNKNOWN",entitlement_state:"PENDING",created_at:now}
  const channel={channel_code:"mock",channel_name:"模拟支付",provider_type:"MOCK",is_enabled:true,sort_order:1}
  const provider={code:"MOCK",name:"本地模拟供应商",enabled:true,poll_seconds:10,timeout_seconds:120,concurrency:1}
  const order={id:ids.order,order_type:"CART",has_recharge_tasks:true,status:"PAID",total_amount:80,actual_amount:80,payment_method:"wallet",paid_at:now,created_at:now}
  const item={id:ids.card,product_id:ids.product,product_title:"模拟月度订阅",quantity:1,unit_price:80,subtotal:80,currency:"CNY"}
  async function install(context) {
    await context.route("**/api/**",async route=>{
      const request=route.request(), url=new URL(request.url()), path=url.pathname.replace(/^\/api/,"")
      const method=request.method()
      const json=request.headers()["content-type"]?.includes("application/json") && request.postData() ? request.postDataJSON() : {}
      requests.push({method,path,json})
      const reply=data=>route.fulfill({json:{code:0,message:"OK",data}})
      if (path==="/auth/login") {
        if (!["ui-user","ui-admin"].includes(json.account) || json.password!=="fixture-only")
          return route.fulfill({status:401,json:{code:10002,message:"Bad fixture credentials"}})
        const role=json.account==="ui-admin"?"ADMIN":"USER"
        return reply({token:"local-fixture-"+role,user:{...user,role}})
      }
      if (path.startsWith("/admin/") && request.headers().authorization!=="Bearer local-fixture-ADMIN")
        return route.fulfill({status:403,json:{code:10003,message:"Fixture requires administrator"}})
      if (path==="/cart") return reply({items:[item],total_amount:80,item_count:1})
      if (path==="/visit/track") return reply(null)
      if (path==="/site/config") return reply({site_name:"UI 测试商城",contact_email:"support@example.test"})
      if (path==="/currencies") return reply([{code:"CNY",symbol:"¥",rate:1}])
      if (path==="/payment-channels") return reply([channel])
      if (path==="/wallet") return reply(wallet)
      if (path.endsWith("/wallet/config")) {
        if(method==="PUT") rules=json
        return reply(rules)
      }
      if (path==="/wallet/transactions" || path==="/admin/wallet/transactions") return reply(pageOf([entry]))
      if (path==="/wallet/recharges" && method==="POST") {
        topup={user_id:ids.user,order_id:ids.topup,credited_amount:100,surcharge_amount:5,
          actual_amount:105,invoice_type:json.invoice_type,payment_method:"mock",status:"PENDING",created_at:now}
        return reply({...topup,order:{id:ids.topup,actual_amount:105,payment_method:"mock"}})
      }
      if (path==="/orders/from-cart") {
        const id=json.payment_method==="wallet"?ids.order:ids.external
        return reply({order:{...order,id,payment_method:json.payment_method},payment:{order_id:id}})
      }
      if (path===`/orders/${ids.external}/status`) return reply({...order,order_id:ids.external,payment_method:"mock",remaining_seconds:0})
      if (path===`/orders/${ids.order}/status`) return reply({...order,order_id:ids.order,remaining_seconds:0})
      if (path===`/orders/${ids.topup}/status`) return reply({order_id:ids.topup,status:topup.status,order_type:"WALLET_RECHARGE",mock_payment:true,remaining_seconds:800})
      if (path===`/orders/${ids.topup}/mock-pay`) {topup.status="PAID";return reply({order_id:ids.topup,status:"PAID",mock_payment:true})}
      if (path==="/orders/query") return reply([order])
      if (path==="/orders/deliver") return reply([{order_id:ids.order,status:"PAID",groups:[]}])
      if (path==="/user/orders") return reply(pageOf([order]))
      if (path==="/user/invoices/orders") return reply(pageOf(invoice?[]:[{id:ids.external,amount:80,paid_at:now}]))
      if (path==="/user/invoices/profiles") {
        if (method==="POST") {profile={...json,id:ids.profile}; return reply(profile)}
        return reply(profile?[profile]:[])
      }
      if (path==="/user/invoices") {
        if (method==="POST") {invoice={id:ids.invoice,...json,source:"PRODUCT",status:"PENDING",requested_amount:80,paid_amount:80,surcharge:0,created_at:now};return reply(invoice)}
        return reply(pageOf(invoice?[invoice]:[]))
      }
      if (path==="/admin/invoices") return reply(pageOf(invoice && (!url.searchParams.get("status")||url.searchParams.get("status")===invoice.status)?[invoice]:[]))
      if (path.endsWith("/approve") && path.includes("/admin/invoices/")) {invoice.status="PROCESSING";return reply(invoice)}
      if (path.endsWith("/issue") && path.includes("/admin/invoices/")) {
        const multipart=request.postDataBuffer().toString("utf8")
        if (!multipart.includes("test-invoice.pdf") || !multipart.includes("%PDF-") || !multipart.includes("120000"))
          return route.fulfill({status:400,json:{code:10001,message:"Missing invoice upload fields"}})
        invoice.status="ISSUED";invoice.invoice_number="120000";invoice.issued_amount=80;return reply(invoice)
      }
      if (path.endsWith("/file") && path.includes("/invoices/")) return route.fulfill({contentType:"application/pdf",body:pdf})
      if (path==="/admin/invoices/export") return route.fulfill({contentType:"text/csv",body:"订单号,实开金额\r\n"+ids.order+",80\r\n"})
      if (path==="/user/recharge-tasks" || path==="/admin/recharge/tasks") return reply(pageOf([task]))
      if (path===`/user/recharge-tasks/${ids.task}/authorize`) {task.status="QUEUED";task.qualification_state="ELIGIBLE";return reply(task)}
      if (path===`/admin/recharge/tasks/${ids.task}/query`) {task.status="PROCESSING";task.progress=41;return reply(task)}
      if (path.endsWith("/logs")) return reply([{id:ids.tx,status:task.status,detail:"正在查询原任务",created_at:now}])
      if (path==="/admin/recharge/stats") return reply({today:1,PROCESSING:1})
      if (path==="/admin/recharge/providers") return reply([provider])
      if (path==="/admin/recharge/providers/MOCK/test") return reply({ok:true})
      if (path==="/admin/recharge/inventory") return reply([{id:ids.card,product_id:ids.product,card_mask:"TEST-****",status:"AVAILABLE"}])
      if (path==="/admin/recharge/reconcile") return reply([{card_id:ids.card,status:"AVAILABLE",upstream_status:"AVAILABLE"}])
      if (path==="/admin/wallet/summary") return reply({actual_receipts:105,credited_amount:100,surcharge_amount:5,payment_fees:0,
        unknown_fee_count:0,outstanding_balance:500,consumed_amount:80,refunded_amount:0,sales_revenue:80,procurement_cost:50,gross_profit:30,contribution_profit:35,missing_cost_count:0})
      if (path==="/admin/wallet/accounts") return reply(pageOf([wallet]))
      if (path===`/admin/wallet/accounts/${ids.user}/adjust`) {wallet.available_balance+=Number(json.amount);return reply(entry)}
      if (path==="/admin/wallet/recharges") return reply(pageOf(topup?[topup]:[]))
      if (path==="/admin/wallet/reconcile") return reply({matched_count:1,differences:[]})
      if (path==="/admin/procurement/purchases" || path==="/admin/products") return reply(pageOf([]))
      if (path==="/admin/procurement/lots") return reply([])
      // Unknown endpoints always stop here, including payments.
      return route.fulfill({status:404,json:{code:10004,message:"Undefined test fixture "+path}})
    })
  }
  function last(path,method="POST") {
    const found=requests.findLast(call=>call.path===path && call.method===method)
    assert.ok(found,`Expected ${method} ${path}`)
    return found.json
  }
  return {install,last,requests}
}
module.exports={createFixture,ids,pdf}
