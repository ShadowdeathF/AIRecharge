'use strict'

// Run against an isolated deployment with seeded buyers, a CDK product and a signed test fulfiller.
const { test } = require('node:test')
const assert = require('node:assert/strict')
const { readFileSync } = require('node:fs')
const { randomBytes } = require('node:crypto')
const path = require('node:path')
const { chromium } = require(process.env.PLAYWRIGHT_PATH || 'playwright')
const { startCardPlatform } = require('./orbit-card-stage.cjs')

function env(name) {
  const value = process.env[name]
  assert.ok(value, 'Set ' + name)
  return value
}

test('live storefront, inventory and KC persist and recover a test order', {timeout:120000}, async (t) => {
  const quantity = Number(process.env.KC_TEST_QUANTITY ?? '2')
  assert.ok([1,2].includes(quantity),'KC_TEST_QUANTITY must be 1 or 2')
  const base = new URL(env('WEB_TEST_URL'))
  const kc = new URL(env('KC_TEST_URL'))
  for (const address of [base, kc]) assert.ok(['127.0.0.1','localhost','[::1]'].includes(address.hostname))
  const cryptoModule = env('KC_TEST_CRYPTO_MODULE')
  const { signRequest } = require(cryptoModule)
  const orbit = process.env.KC_TEST_CARD_PLATFORM === 'orbitcard'
    ? await startCardPlatform(t,path.dirname(cryptoModule))
    : null
  const privateKey = readFileSync(env('KC_TEST_FULFILLER_KEY'), 'utf8')
  const merchantId = env('KC_TEST_FULFILLER_ID')
  const keyId = env('KC_TEST_FULFILLER_KID')
  async function partner(path, payload) {
    const body = Buffer.from(JSON.stringify(payload))
    const timestamp = String(Math.floor(Date.now() / 1000))
    const nonce = randomBytes(16).toString('base64url')
    const signature = signRequest(privateKey, {merchantId,keyId,method:'POST',path,timestamp,nonce,body})
    const res = await fetch(new URL(path,kc), {method:'POST', headers:{
      'Content-Type':'application/json','X-KC-Principal':merchantId,'X-KC-Key-Id':keyId,
      'X-KC-Timestamp':timestamp,'X-KC-Nonce':nonce,'X-KC-Signature':signature,
    }, body, signal:AbortSignal.timeout(10000)})
    assert.equal(res.status,200)
    return res.json()
  }

  const browser = await chromium.launch({executablePath:process.env.CHROME_PATH})
  try {
    async function login(account, password) {
      const context = await browser.newContext()
      const page = await context.newPage()
      await page.goto(new URL('/login',base).href,{waitUntil:'domcontentloaded'})
      await page.locator('#account').fill(account)
      await page.locator('#password').fill(password)
      const auth = page.waitForResponse(r => new URL(r.url()).pathname === '/api/auth/login' && r.request().method() === 'POST')
      await page.locator('button[type=submit]').click()
      assert.equal((await auth).status(),200)
      await page.waitForURL(url => url.pathname !== '/login')
      return page
    }

    const existing = new Set((await partner('/v1/fulfillment/pending',{after:''})).items.map(x=>x.orderId))
    const page = await login(env('KC_TEST_BUYER'),env('KC_TEST_BUYER_PASSWORD'))
    const sku = env('KC_TEST_PRODUCT_ID')
    await page.goto(new URL('/product/'+encodeURIComponent(sku),base).href,{waitUntil:'domcontentloaded'})
    const buy = page.getByRole('button',{name:'立即购买',exact:true})
    await buy.click({trial:true})
    await page.getByRole('spinbutton').fill(String(quantity))
    await page.locator('input[type=email]').fill(env('KC_TEST_EMAIL'))
    await page.getByRole('button',{name:'模拟支付（测试）',exact:true}).click()
    const creation = page.waitForResponse(r => new URL(r.url()).pathname === '/api/orders'
      && r.request().method() === 'POST', {timeout:15000})
    await buy.click()
    const createResponse = await creation
    const created = await createResponse.json()
    assert.equal(created.code,0,'Order creation returned '+created.code+' '+created.message)
    await page.waitForURL(url=>url.pathname.startsWith('/pay/'))
    const orderId = new URL(page.url()).pathname.split('/').at(-1)
    const paid = page.waitForResponse(r => new URL(r.url()).pathname === '/api/orders/'+orderId+'/mock-pay')
    await page.getByRole('button',{name:'模拟支付成功',exact:true}).click()
    const payment = await paid
    assert.equal(payment.status(),200)
    assert.ok(['PAID','DELIVERED'].includes((await payment.json()).data.status))
    const delivery = new URL('/order/query?orderId='+orderId,base).href
    await page.goto(delivery,{waitUntil:'domcontentloaded'})

    const check = page.getByRole('button',{name:'查看兑换状态',exact:true})
    await check.nth(quantity-1).waitFor()
    assert.equal(await check.count(),quantity)
    const codes = await page.getByText(/^KC-[A-HJ-NP-Z2-9]{26}$/).allTextContents()
    assert.equal(new Set(codes).size,quantity)
    for (let i=0;i<quantity;i++) {
      await check.nth(i).click()
      await page.getByRole('button',{name:'申请兑换',exact:true}).click()
      await page.getByText('已提交，等待履约方确认。',{exact:true}).nth(i).waitFor()
    }
    const repeat = await page.evaluate(async ({orderId, code})=>{
      const headers = {'Content-Type':'application/json',Authorization:'Bearer '+sessionStorage.getItem('auth_token')}
      const response = await fetch('/api/user/kc/orders/'+orderId+'/redeem',{
        method:'POST', headers, body:JSON.stringify({code}),
      })
      return (await response.json()).data?.status
    },{orderId,code:codes[0]})
    assert.equal(repeat,'pending')

    const other = await login(env('KC_TEST_OTHER_BUYER'),env('KC_TEST_OTHER_PASSWORD'))
    const denied = await other.evaluate(async ({orderId, code})=>{
      const result=await fetch('/api/user/kc/orders/'+orderId+'/result',{method:'POST',
        headers:{'Content-Type':'application/json',Authorization:'Bearer '+sessionStorage.getItem('auth_token')},
        body:JSON.stringify({code}),
      })
      return result.status
    },{orderId,code:codes[0]})
    assert.equal(denied,400)

    const newJobs = (await partner('/v1/fulfillment/pending',{after:''})).items.filter(job=>!existing.has(job.orderId))
    assert.equal(newJobs.length,quantity)
    for (const job of newJobs) {
      if (orbit) await orbit.fund(job.orderId)
      // Encode digits as letters so a UUID cannot resemble a card number.
      const reference = 'TEST-' + job.orderId.replace(/[0-9]/g, digit => 'ghijklmnop'[Number(digit)])
      await partner('/v1/fulfillment/confirm',{
        orderId:job.orderId,outcome:'entitlement_confirmed',reference,
      })
    }
    if (orbit) assert.equal(orbit.acceptedCount,quantity)
    const reopenedDelivery = page.waitForResponse(r =>
      new URL(r.url()).pathname === '/api/orders/deliver' && r.request().method() === 'POST')
    await page.reload({waitUntil:'domcontentloaded'})
    const reopenedResponse = await reopenedDelivery
    assert.equal(reopenedResponse.status(),200,'Reopened order delivery request failed')
    assert.equal((await reopenedResponse.json()).data?.[0]?.status,'DELIVERED')
    const recheck = page.getByRole('button',{name:'查看兑换状态',exact:true})
    for (let i=0;i<quantity;i++) {
      await recheck.first().click()
      await page.getByText('履约方已确认权益到账。',{exact:true}).nth(i).waitFor()
    }
    console.log('Store order '+orderId+' delivered '+quantity+' code(s) and recovered the signed test results.')
  } finally {
    await browser.close()
  }
})
