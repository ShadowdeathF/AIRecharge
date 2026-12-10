'use strict'

const test = require('node:test')
const assert = require('node:assert/strict')

// Opt in on the local demo stack with stocked test cards and KC_LOCAL_TEST_ENTITLEMENTS=1.
// Uses one available card and the storefront's simulated payment channel.
test('a guest pays, receives one code, retries an expired authorization and sees the signed test result', {
  skip: process.env.KC_TEST_HOSTED_JOURNEY !== '1',
  timeout: 120000,
}, async t => {
  const { chromium } = require(process.env.PLAYWRIGHT_PATH || 'playwright')
  const shop = 'http://127.0.0.1:3103'
  const partner = 'http://127.0.0.1:3091'
  const sku = '00000000-0000-4000-8000-000000000042'
  const browser = await chromium.launch({executablePath:process.env.CHROME_PATH})
  t.after(() => browser.close())
  const page = await browser.newPage({locale:'zh-CN'})
  page.setDefaultTimeout(15000)
  await page.route('**/*', route => {
    const url = new URL(route.request().url())
    return url.origin === shop || url.origin === partner ? route.continue() : route.abort()
  })

  function posted(path, origin = shop) {
    return page.waitForResponse(res => res.url() === origin + path && res.request().method() === 'POST')
  }
  async function data(response) {
    assert.equal(response.status(),200, new URL(response.url()).pathname)
    const json = await response.json()
    assert.equal(json.code,0, new URL(response.url()).pathname)
    return json.data
  }

  await page.goto(shop + '/product/' + sku)
  await page.locator('input[type=email]').fill('checkout-journey@example.invalid')
  await page.getByRole('button',{name:'模拟支付（测试）',exact:true}).click()
  const creation = posted('/api/orders')
  await page.getByRole('button',{name:'立即购买',exact:true}).click()
  await data(await creation)
  await page.waitForURL(url => url.origin === shop && url.pathname.startsWith('/pay/'))
  const orderId = new URL(page.url()).pathname.split('/').at(-1)
  assert.match(orderId,/^[a-f\d-]{36}$/)
  const deliveryUrl = shop + '/order/query?orderId=' + orderId
  const delivery = posted('/api/orders/deliver')
  const payment = posted('/api/orders/' + orderId + '/mock-pay')
  await page.getByRole('button',{name:'模拟支付成功',exact:true}).click()
  const paid = await data(await payment)
  assert.equal(paid.order_id,orderId)
  assert.equal(paid.mock_payment,true)
  await page.waitForURL(deliveryUrl)
  const records = await data(await delivery)
  const item = records.find(record => record.order_id === orderId)
  assert.equal(item?.status,'DELIVERED')
  const codes = item.groups.flatMap(group => group.card_keys)
  assert.equal(codes.length,1)
  assert.ok(/^KC-[A-Z0-9]{26}$/.test(codes[0]), 'expected one issued KC code')
  t.diagnostic('Local guest order ' + orderId + ' paid and received one card')

  const resultPath = '/api/orders/' + orderId + '/kc/result'
  function reported(state) {
    return page.waitForResponse(async res => {
      if (res.url() !== shop + resultPath || res.request().method() !== 'POST' || res.status() !== 200) return false
      try { return (await res.json()).data?.status === state } catch { return false }
    },{timeout:45000})
  }
  async function confirm(action, fixture, expected) {
    await page.getByRole('button',{name:action,exact:true}).click()
    const dialog = page.getByRole('dialog',{name:'授权充值账号'})
    const frame = dialog.frameLocator('iframe')
    await frame.getByRole('button',{name:fixture}).click()
    await frame.getByRole('heading',{name:'核对充值账号'}).waitFor()
    const acknowledgment = posted('/confirm',partner)
    const status = reported(expected)
    await frame.getByRole('button',{name:'确认测试账号并授权',exact:true}).click()
    const receipt = await acknowledgment
    assert.equal(receipt.status(),200)
    assert.equal((await receipt.json()).status,expected)
    await status
    await dialog.waitFor({state:'detached'})
    assert.equal(page.url(),deliveryUrl)
  }

  const partnerPosts = []
  const leakedFields = []
  const previewEmail = 'preview@example.invalid'
  function recordRequest(request) {
    const url = new URL(request.url())
    if (url.origin === partner && request.method() === 'POST') partnerPosts.push(url.pathname)
    if (request.url().includes(encodeURIComponent(previewEmail)) || request.postData()?.includes(previewEmail)) {
      leakedFields.push(url.pathname)
    }
  }
  page.on('request',recordRequest)
  for (const [expires,expected,notice] of [
    ['2099-01-01T00:00:00Z','not_elapsed',/尚未到达/],
    ['2000-01-01T00:00:00Z','elapsed',/KC 预检未通过/],
  ]) {
    await page.getByRole('button',{name:'授权充值账号',exact:true}).click()
    const preflightDialog = page.getByRole('dialog',{name:'授权充值账号'})
    const form = preflightDialog.frameLocator('iframe')
    await form.getByText('其他方式 · 仅预检账号资料',{exact:true}).click()
    const preview = {user:{email:previewEmail},account:{planType:'plus'},expires}
    await form.locator('#session').fill(JSON.stringify(preview))
    const checked = posted('/preflight',partner)
    await form.getByRole('button',{name:'确认账号并提交 KC 预检',exact:true}).click()
    const response = await checked
    assert.equal(response.status(),200)
    const payload = response.request().postDataJSON()
    assert.equal(Object.keys(payload).sort().join(','),'declaredExpiry,ticket')
    assert.equal(payload.declaredExpiry,Date.parse(expires))
    assert.deepEqual(await response.json(),{
      orderAuthorization:'ready', declaredExpiryStatus:expected, accountVerification:'unavailable',
    })
    await form.getByText(notice).waitFor()
    await form.getByRole('button',{name:'重新查询 KC 预检',exact:true}).waitFor()
    assert.equal(await form.getByRole('button',{name:'确认测试账号并授权',exact:true}).count(),0)
    const stillWaiting = reported('awaiting_authorization')
    await preflightDialog.getByRole('button',{name:'关闭授权窗口'}).click()
    await stillWaiting
    assert.equal(page.url(),deliveryUrl)
  }
  page.off('request',recordRequest)
  assert.deepEqual(partnerPosts,['/preflight','/preflight'])
  assert.deepEqual(leakedFields,[])

  await confirm('授权充值账号',/expired@example\.invalid/,'authorization_expired')
  await confirm('重新授权充值账号',/buyer@example\.invalid/,'pending')
  const receipt = await data(await reported('fulfilled'))
  assert.equal(receipt.fulfillmentMode,'test')
  assert.match(receipt.testSubscriptionOrder,/^SIM-SUB-[A-F0-9]{16}$/)
  assert.equal(typeof receipt.finishedAt,'string')
  assert.ok(Number.isFinite(Date.parse(receipt.finishedAt)), 'the confirmed receipt must include a valid completion time')

  const completed = page.locator('[data-kc-status="fulfilled"]')
  const time = completed.locator('time')
  const expectedText = await page.evaluate(value => new Date(value).toLocaleString('zh-CN'),receipt.finishedAt)
  async function checkDisplayedReceipt() {
    await completed.getByText('测试履约已完成',{exact:true}).waitFor()
    await completed.getByText('测试上游单号',{exact:true}).waitFor()
    await completed.getByText(receipt.testSubscriptionOrder,{exact:true}).waitFor()
    await time.waitFor({state:'visible'})
    assert.equal(await time.getAttribute('datetime'),receipt.finishedAt)
    assert.equal(await time.innerText(),expectedText)
  }
  await checkDisplayedReceipt()
  const persisted = reported('fulfilled')
  const reissued = posted('/api/orders/deliver')
  await page.reload()
  const refreshed = await data(await persisted)
  assert.equal(refreshed.fulfillmentMode,receipt.fulfillmentMode)
  assert.equal(refreshed.testSubscriptionOrder,receipt.testSubscriptionOrder)
  assert.equal(refreshed.finishedAt,receipt.finishedAt)
  const reopened = (await data(await reissued)).find(record => record.order_id === orderId)
  const sameCards = reopened.groups.flatMap(group => group.card_keys)
  assert.ok(sameCards.length === 1 && sameCards[0] === codes[0], 'the original card must survive reload')
  await checkDisplayedReceipt()
  assert.equal(await page.getByRole('button',{name:'授权充值账号',exact:true}).count(),0)
  t.diagnostic('Observed authorization_expired → pending → fulfilled; reload retained the original card and test subscription order ' + receipt.testSubscriptionOrder + ' at ' + receipt.finishedAt)
})
