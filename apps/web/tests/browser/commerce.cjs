/**
 * Run against a local Next.js server. All browser API calls use the synthetic
 * fixture. Install Playwright in the test environment and set CHROME_PATH to
 * use a system Chromium alternative to Playwright's installed browser.
 */
const test = require("node:test")
const assert = require("node:assert/strict")
const fs = require("node:fs/promises")
const { chromium } = require(process.env.PLAYWRIGHT_PATH || "playwright")
const { createFixture, ids, pdf } = require("./commerce-fixture.cjs")
const origin = new URL(process.env.WEB_TEST_URL || "http://127.0.0.1:3103")
assert.ok(["localhost","127.0.0.1","[::1]"].includes(origin.hostname),"Use a local test server")

async function go(page,path) {
  if (process.env.UI_TEST_TRACE) console.log("Open",path)
  await page.goto(new URL(path,origin).href,{waitUntil:"domcontentloaded"})
}
async function login(page,admin=false) {
  await go(page,"/login?redirect="+encodeURIComponent(admin?"/admin/invoices":"/my/account"))
  await page.locator("#account").fill(admin?"ui-admin":"ui-user")
  await page.locator("#password").fill("fixture-only")
  await page.locator('button[type="submit"]').click()
  await page.waitForURL(new RegExp(admin?"/admin/invoices$":"/my/account$"),{waitUntil:"domcontentloaded"})
}
async function layout(page) {
  await page.locator("h1").first().waitFor()
  const width=await page.evaluate(()=>({viewport:document.documentElement.clientWidth,content:document.documentElement.scrollWidth}))
  assert.ok(width.content<=width.viewport+1,`${page.url()} overflows ${width.viewport}px by ${width.content-width.viewport}px`)
}
const button=(page,name)=>page.getByRole("button",{name,exact:true})
const tab=(page,name)=>page.getByRole("tab",{name,exact:true})

async function topupAndCheckout(page,fixture) {
  await login(page)
  await page.getByText("¥500.00",{exact:true}).first().waitFor()
  await layout(page)
  await go(page,"/my/recharge")
  await button(page,"¥100").click()
  await page.getByLabel("发票类型").selectOption("NORMAL")
  await page.getByLabel("发票抬头",{exact:true}).fill("示例企业")
  await page.getByLabel("接收邮箱",{exact:true}).fill("ap@example.test")
  await page.getByLabel(/纳税人识别号/).fill("913100000000000001")
  await page.getByText("¥105.00",{exact:true}).waitFor()
  await layout(page)
  await button(page,"立即充值").click()
  await page.getByRole("heading",{name:"核对充值订单"}).waitFor()
  const topup=fixture.last("/wallet/recharges")
  assert.equal(topup.amount,"100.00")
  assert.equal(topup.invoice_type,"NORMAL")
  assert.equal(topup.invoice_info.email,"ap@example.test")
  assert.equal(topup.payment_method,"mock")
  assert.ok(topup.idempotency_key)
  await button(page,"前往支付").click()
  await button(page,"模拟支付成功").click()
  await page.getByRole("heading",{name:"账户充值成功"}).waitFor()
  fixture.last("/orders/"+ids.topup+"/mock-pay")
  for (const method of ["mock","wallet"]) {
    await go(page,"/checkout")
    const wallet=page.getByRole("button",{name:/余额支付/})
    await wallet.waitFor()
    await page.locator('input[type="email"]').fill("ui@example.test")
    if(method==="mock") await button(page,"模拟支付").click()
    if (method==="wallet") {
      await wallet.click()
      await page.getByText("支付后余额 ¥420.00",{exact:true}).waitFor()
    }
    await page.getByRole("button",{name:/确认订单/}).click()
    await page.waitForURL(/\/pay\//,{waitUntil:"domcontentloaded",timeout:15000}).catch(async error=>{
      throw new Error("Checkout did not navigate. " + (await page.locator("[data-sonner-toast]").allTextContents()).join(" ") +
        " Recent requests: "+fixture.requests.slice(-5).map(r=>r.method+" "+r.path).join(", "),{cause:error})
    })
    const order=fixture.last("/orders/from-cart")
    await page.getByRole("heading",{name:"商品付款成功"}).waitFor()
    assert.equal(order.payment_method,method)
    assert.equal(order.expected_total,"80.00")
    assert.ok(order.idempotency_key)
  }
  // A dropped HTTP response can leave the cart empty after the merchant order has committed.
  await go(page,"/checkout")
  await page.getByRole("button",{name:/余额支付/}).waitFor()
  await page.locator('input[type="email"]').fill("ui@example.test")
  await button(page,"模拟支付").click()
  let lostRequest
  await page.route("**/api/orders/from-cart",async route=>{
    lostRequest=route.request().postDataJSON()
    await route.abort("connectionreset")
  })
  await page.getByRole("button",{name:/确认订单/}).click()
  await button(page,"找回上次订单").waitFor().catch(async error=>{
    throw new Error("Recovery button missing. Path="+new URL(page.url()).pathname+" email="+await page.locator('input[type="email"]').inputValue()+" intercepted="+Boolean(lostRequest)+
      " receipts="+await page.evaluate(()=>Object.keys(sessionStorage).filter(k=>k.startsWith("unconfirmed-checkout")).length)+
      " notice="+(await page.locator("[data-sonner-toast]").allTextContents()).join(" "),{cause:error})
  })
  await page.route("**/api/cart",route=>route.fulfill({json:{code:0,data:{items:[],item_count:0,total_amount:0}}}))
  await page.reload()
  await page.route("**/api/orders/checkout-receipt",route=>{
    const recovery=route.request().postDataJSON()
    assert.equal(recovery.idempotency_key,lostRequest.idempotency_key)
    assert.equal(recovery.order_type,"CART")
    return route.fulfill({json:{code:0,data:{order_id:ids.external}}})
  })
  await button(page,"找回上次订单").click()
  await page.waitForURL("**/pay/"+ids.external)
  await go(page,"/my/transactions")
  await page.getByText("测试入账",{exact:true}).waitFor()
  await go(page,"/my/orders")
  await page.getByText(/00000000.*00000002/).first().waitFor()
  await page.getByRole("link",{name:"查看交付"}).click()
  await page.waitForURL(/\/order\/query/)
  await page.getByTitle(ids.order,{exact:true}).first().waitFor()
  await page.getByRole("link",{name:"查看授权与充值进度"}).waitFor()
}

async function applyInvoice(page,fixture) {
  await go(page,"/my/invoices")
  await button(page,"常用抬头").click()
  await page.getByLabel("发票抬头",{exact:true}).fill("示例企业")
  await page.getByLabel("接收邮箱",{exact:true}).fill("ap@example.test")
  await page.getByLabel(/纳税人识别号/).fill("913100000000000001")
  await button(page,"保存抬头").click()
  await page.getByRole("heading",{name:"示例企业"}).waitFor()
  await button(page,"申请发票").click()
  await page.getByLabel("常用发票抬头").selectOption(ids.profile)
  await page.getByLabel("选择可申请订单").selectOption(ids.external)
  await layout(page)
  await button(page,"提交申请").click()
  await page.getByText("待审核",{exact:true}).waitFor()
  const submission=fixture.last("/user/invoices")
  assert.equal(submission.order_id,ids.external)
  assert.equal(submission.details.tax_id,"913100000000000001")
  assert.equal(submission.details.email,"ap@example.test")
}

async function issueInvoice(page,fixture) {
  await login(page,true)
  await button(page,"通过审核").click()
  await page.getByText("当前状态暂无申请。").waitFor()
  await page.getByLabel("申请状态").selectOption("PROCESSING")
  await button(page,"登记电子发票").click()
  await page.getByLabel("发票号码",{exact:true}).fill("120000")
  await page.locator('input[type="file"]').setInputFiles({name:"test-invoice.pdf",mimeType:"application/pdf",buffer:pdf})
  await layout(page)
  await button(page,"确认开票并通知用户").click()
  await page.getByText("当前状态暂无申请。").waitFor()
  fixture.last("/admin/invoices/"+ids.invoice+"/issue")
  await page.getByLabel("申请状态").selectOption("ISSUED")
  await page.getByText("发票号码 120000",{exact:true}).waitFor()
  const downloading = page.waitForEvent("download")
  await button(page,"导出当前筛选结果").click()
  const csv=await downloading
  assert.match(await fs.readFile(await csv.path(),"utf8"),/实开金额/)
}

async function taskProgress(page,fixture) {
  await go(page,"/my/recharge-tasks?order_id="+ids.order)
  await button(page,"授权并检测模拟账号").click()
  await page.locator("article").getByText("等待充值",{exact:true}).waitFor()
  fixture.last("/user/recharge-tasks/"+ids.task+"/authorize")
  await layout(page)
  assert.equal(await page.locator("textarea").count(),0)
}
async function administer(page,fixture) {
  await go(page,"/admin/recharge")
  const query=button(page,"查询原任务")
  await query.waitFor()
  const box=await query.boundingBox()
  // At 390px Next's development indicator overlaps the left half of this button.
  await query.click({position:{x:box.width-3,y:box.height/2}})
  await page.getByText(/41%/).waitFor()
  await button(page,"历史日志与售后").click()
  await page.getByText(/正在查询原任务/).waitFor()
  await layout(page)
  await go(page,"/admin/providers")
  const checking=page.waitForResponse(response=>response.url().endsWith("/admin/recharge/providers/MOCK/test"))
  await button(page,"测试连接").click()
  await checking
  fixture.last("/admin/recharge/providers/MOCK/test")
  await page.getByLabel(/TEST-\*\*\*\*/).check()
  await page.getByRole("button",{name:/核对选中库存/}).click()
  await page.getByText(/AVAILABLE → AVAILABLE/).waitFor()
  assert.deepEqual(fixture.last("/admin/recharge/reconcile").card_ids,[ids.card])
  await layout(page)
  await go(page,"/admin/wallet")
  await page.getByText("实际收款",{exact:true}).waitFor()
  await tab(page,"余额账户").click()
  await button(page,"管理账户").click()
  await page.getByLabel(/调整金额/).fill("15.00")
  await page.getByLabel("调整原因").fill("模拟账务核对")
  await button(page,"确认并登记流水").click()
  await page.getByText("¥515.00",{exact:true}).waitFor()
  const adjusted=fixture.last("/admin/wallet/accounts/"+ids.user+"/adjust")
  assert.ok(adjusted.request_id)
  assert.equal(adjusted.reason,"模拟账务核对")
  await tab(page,"充值订单").click()
  await page.getByText(ids.topup,{exact:true}).waitFor()
  await tab(page,"资金流水").click()
  await page.getByText("测试入账",{exact:true}).waitFor()
  await tab(page,"渠道对账").click()
  await page.getByLabel(/渠道账单/).fill(ids.external+",fixture-trade,80.00")
  await button(page,"核对账单").click()
  await page.getByRole("heading",{name:"匹配 1 笔，差异 0 笔"}).waitFor()
  assert.equal(fixture.last("/admin/wallet/reconcile").entries[0].amount,"80.00")
  await tab(page,"充值配置").click()
  await page.getByLabel(/普票加价比例/).fill("0.06")
  const saving=page.waitForResponse(response=>response.url().endsWith("/api/admin/wallet/config") && response.request().method()==="PUT")
  await button(page,"保存配置").click()
  await saving
  assert.equal(fixture.last("/admin/wallet/config","PUT").normal_rate,"0.06")
  await layout(page)
  await go(page,"/admin/procurement")
  await tab(page,"采购成本批次").click()
  await page.getByRole("heading",{name:"采购与成本"}).waitFor()
  await layout(page)
}

for (const viewport of [{width:1440,height:960},{width:390,height:844}]) {
  test(`commerce workflow at ${viewport.width}px`,{timeout:300_000}, async t=>{
    const browser=await chromium.launch({executablePath:process.env.CHROME_PATH || undefined,headless:true})
    t.after(()=>browser.close())
    const mobile=viewport.width<500
    const context=await browser.newContext({viewport,isMobile:mobile,hasTouch:mobile,acceptDownloads:true,serviceWorkers:"block",
      ...(mobile ? {deviceScaleFactor:2,userAgent:"Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"} : {})})
    const fixture=createFixture()
    await fixture.install(context)
    const page=await context.newPage()
    page.setDefaultTimeout(12_000)
    const errors=[]
    page.on("pageerror",error=>errors.push(error.message))
    await topupAndCheckout(page,fixture)
    await taskProgress(page,fixture)
    await applyInvoice(page,fixture)
    const admin=await context.newPage()
    admin.setDefaultTimeout(12_000)
    admin.on("pageerror",error=>errors.push(error.message))
    await issueInvoice(admin,fixture)
    await go(page,"/my/invoices")
    const downloading=page.waitForEvent("download")
    await button(page,"下载电子发票").click()
    const download=await downloading
    assert.deepEqual(await fs.readFile(await download.path()),pdf)
    await administer(admin,fixture)
    assert.deepEqual(errors,[])
  })
}
