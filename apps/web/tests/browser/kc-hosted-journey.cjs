'use strict'

const test = require('node:test')
const assert = require('node:assert/strict')
const { createHash } = require('node:crypto')
const shop = 'http://127.0.0.1:3103'
const partner = 'http://127.0.0.1:3091'
const preview = {user:{email:'preview@example.invalid'},expires:'2000-01-01T00:00:00Z'}
const manualLabel = '账号资料（Session JSON）'

// Only reads the running local storefront and provider assets. All order data is fictional.
test('manual preview starts empty, clears the source and sends only the order ticket and declared expiry on explicit checks', {
  skip: process.env.KC_TEST_HOSTED_PREVIEW !== '1',
  timeout: 45000,
}, async t => {
  const { chromium } = require(process.env.PLAYWRIGHT_PATH || 'playwright')
  const browser = await chromium.launch({executablePath:process.env.CHROME_PATH})
  t.after(() => browser.close())
  const page = await browser.newPage({locale:'zh-CN',serviceWorkers:'block'})
  page.setDefaultTimeout(10000)
  const orderId = '00000000-0000-4000-8000-000000000002'
  const orderUrl = shop+'/order/query?orderId='+orderId
  const code = 'KC-'+'A'.repeat(26)
  const providerWrites = []
  const unexpectedWrites = []
  const leakedFields = []
  const ticket = 'T'.repeat(43)
  let tickets = 0
  await page.addInitScript(() => {
    sessionStorage.setItem('auth_token','fixture-token')
    sessionStorage.setItem('userProfile',JSON.stringify({id:'buyer',role:'USER',username:'buyer'}))
  })
  await page.route('**/*', async route => {
    const req = route.request()
    const {origin,pathname} = new URL(req.url())
    const requestText = [req.url(),req.postData() || '',JSON.stringify(req.headers())].join(' ')
    if (requestText.includes(preview.user.email) || requestText.includes(encodeURIComponent(preview.user.email))) leakedFields.push(pathname)
    if (origin === partner) {
      if (req.method() === 'GET' && ['/authorize','/authorize.js'].includes(pathname)) return route.continue()
      if (req.method() === 'POST' && pathname === '/preflight') {
        providerWrites.push({path:pathname,payload:req.postDataJSON()})
        return route.fulfill({json:{orderAuthorization:'ready',declaredExpiryStatus:'elapsed',accountVerification:'unavailable'}})
      }
      if (req.method() !== 'GET') unexpectedWrites.push(pathname)
      return route.abort()
    }
    if (origin !== shop) return route.abort()
    if (!pathname.startsWith('/api/') && req.method() === 'GET') return route.continue()
    let data = {}
    if (pathname === '/api/orders/query') data = [{id:orderId,status:'DELIVERED',order_type:'CART',actual_amount:1}]
    else if (pathname === '/api/orders/deliver') data = [{order_id:orderId,status:'DELIVERED',groups:[{product_title:'演示订阅',card_keys:[code]}]}]
    else if (pathname === '/api/cart') data = {items:[],total_amount:0,item_count:0}
    else if (pathname === '/api/visit/track') data = {}
    else if (pathname === '/api/user/kc/orders/'+orderId+'/result') data = {status:'awaiting_authorization'}
    else if (pathname === '/api/user/kc/orders/'+orderId+'/authorization') {
      tickets++
      data = {authorizationUrl:partner+'/authorize#'+ticket}
    } else if (req.method() !== 'GET') {
      unexpectedWrites.push(pathname)
      return route.abort()
    }
    return route.fulfill({json:{code:0,data}})
  })
  await page.goto(orderUrl)
  const open = page.getByRole('button',{name:'核对充值账号',exact:true})
  const panel = page.getByRole('region',{name:'充值账号确认',exact:true})
  await open.waitFor()
  assert.equal(tickets,0)
  await open.click()
  const form = panel.frameLocator('iframe')
  const input = form.getByRole('textbox',{name:manualLabel,exact:true})
  const samples = form.getByText('测试示例',{exact:true})
  const confirm = form.getByRole('button',{name:'确认测试充值',exact:true})
  async function expectManual() {
    await input.waitFor()
    assert.equal(await input.inputValue(),'')
    await samples.waitFor()
    assert.equal(await samples.evaluate(summary => summary.parentElement.open),false)
    assert.equal(await form.getByRole('button',{name:/@example\.invalid/}).count(),0)
    assert.equal(await confirm.count(),0)
  }
  await expectManual()
  assert.equal(await page.getByRole('dialog').count(),0)
  await input.fill(JSON.stringify(preview))
  await form.locator('#target').filter({hasText:preview.user.email}).waitFor()
  assert.deepEqual(providerWrites,[])
  const expectedPost = {path:'/preflight',payload:{ticket,declaredExpiry:Date.parse(preview.expires)}}
  for (const label of ['检查本单','重新检查']) {
    const checked = page.waitForResponse(res => res.url() === partner+'/preflight' && res.request().method() === 'POST')
    await form.getByRole('button',{name:label,exact:true}).click()
    await checked
    await form.locator('#order-reply').filter({hasText:'本单票据可用'}).waitFor()
    await form.locator('#account-reply').filter({hasText:'本单仍待授权'}).waitFor()
    assert.equal(await form.locator('#session').inputValue(),'')
    assert.equal(await confirm.count(),0)
  }
  assert.deepEqual(providerWrites,[expectedPost,expectedPost])
  await form.getByRole('button',{name:'重新填写',exact:true}).click()
  await expectManual()
  await input.fill(JSON.stringify(preview))
  await form.locator('#target').filter({hasText:preview.user.email}).waitFor()
  await input.press('Escape')
  await panel.waitFor({state:'detached'})
  await open.and(page.locator(':focus')).waitFor()
  assert.equal(tickets,1)
  await open.click()
  await expectManual()
  for (const account of [/buyer@example\.invalid/,/expired@example\.invalid/]) {
    await samples.click()
    await form.getByRole('button',{name:account}).click()
    await form.locator('#target').filter({hasText:account}).waitFor()
    assert.equal(await confirm.isEnabled(),true)
    await form.getByRole('button',{name:'填写自己的资料',exact:true}).click()
    await expectManual()
  }
  await page.getByRole('button',{name:'收起账号确认',exact:true}).click()
  await panel.waitFor({state:'detached'})
  await open.and(page.locator(':focus')).waitFor()
  assert.equal(tickets,2)
  assert.deepEqual(providerWrites,[expectedPost,expectedPost])
  assert.deepEqual(unexpectedWrites,[])
  assert.deepEqual(leakedFields,[])
  assert.equal(page.url(),orderUrl)
})

// Opt in on the local demo stack with stocked test cards and KC_LOCAL_TEST_ENTITLEMENTS=1.
// Uses one available card and the storefront's simulated payment channel.
test('a guest pays, pastes an account, and receives the signed result of the pooled-card test subscription', {
  skip: process.env.KC_TEST_HOSTED_JOURNEY !== '1',
  timeout: 120000,
}, async t => {
  const { chromium } = require(process.env.PLAYWRIGHT_PATH || 'playwright')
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
    const panel = page.getByRole('region',{name:'充值账号确认',exact:true})
    const frame = panel.frameLocator('iframe')
    await frame.getByRole('textbox',{name:manualLabel,exact:true}).waitFor()
    await frame.getByText('测试示例',{exact:true}).click()
    await frame.getByRole('button',{name:fixture}).click()
    const acknowledgment = posted('/confirm',partner)
    const status = reported(expected)
    await frame.getByRole('button',{name:'确认测试充值',exact:true}).click()
    const receipt = await acknowledgment
    assert.equal(receipt.status(),200)
    assert.equal((await receipt.json()).status,expected)
    await status
    await panel.waitFor({state:'detached'})
    assert.equal(page.url(),deliveryUrl)
  }

  const partnerPosts = []
  const leakedFields = []
  const recipient = {user:{email:'Pasted.Customer@example.invalid'},expires:'2099-01-01T00:00:00Z',sessionToken:'unused-local-test-value'}
  function recordRequest(request) {
    const url = new URL(request.url())
    if (url.origin === partner && request.method() === 'POST') partnerPosts.push(url.pathname)
    const raw = [request.url(),request.postData() || '',JSON.stringify(request.headers())].join(' ').toLowerCase()
    if ([preview.user.email,recipient.user.email,recipient.sessionToken].some(value =>
      raw.includes(value.toLowerCase()) || raw.includes(encodeURIComponent(value).toLowerCase()))) {
      leakedFields.push(url.pathname)
    }
  }
  page.on('request',recordRequest)
  await page.getByRole('button',{name:'核对充值账号',exact:true}).click()
  const panel = page.getByRole('region',{name:'充值账号确认',exact:true})
  const form = panel.frameLocator('iframe')
  await form.getByRole('textbox',{name:manualLabel,exact:true}).fill(JSON.stringify(preview))
  for (const label of ['检查本单','重新检查']) {
    const checked = posted('/preflight',partner)
    await form.getByRole('button',{name:label,exact:true}).click()
    const response = await checked
    assert.equal(response.status(),200)
    const payload = response.request().postDataJSON()
    assert.equal(Object.keys(payload).sort().join(','),'declaredExpiry,ticket')
    assert.equal(payload.declaredExpiry,Date.parse(preview.expires))
    assert.deepEqual(await response.json(),{
      orderAuthorization:'ready', declaredExpiryStatus:'elapsed', accountVerification:'unavailable',
    })
    await form.locator('#expiry-reply').filter({hasText:/已过/}).waitFor()
    assert.equal(await form.getByRole('button',{name:'提交本地测试订阅',exact:true}).count(),0)
    await form.getByRole('button',{name:'重新检查',exact:true}).waitFor()
    assert.equal(await form.getByRole('button',{name:'确认测试充值',exact:true}).count(),0)
  }
  const stillWaiting = reported('awaiting_authorization')
  await page.getByRole('button',{name:'收起账号确认',exact:true}).click()
  await stillWaiting
  assert.equal(page.url(),deliveryUrl)
  assert.deepEqual(partnerPosts,['/preflight','/preflight'])
  assert.deepEqual(leakedFields,[])

  await confirm('核对充值账号',/expired@example\.invalid/,'authorization_expired')
  await page.getByRole('button',{name:'重新核对充值账号',exact:true}).click()
  await form.locator('#session').fill(JSON.stringify(recipient))
  await form.locator('#target').filter({hasText:recipient.user.email}).waitFor()
  const acknowledgment = posted('/confirm',partner)
  const processing = reported('pending')
  await form.getByRole('button',{name:'提交本地测试订阅',exact:true}).click()
  const accepted = await acknowledgment
  assert.equal(accepted.status(),200)
  assert.equal((await accepted.json()).status,'pending')
  const submission = accepted.request().postDataJSON()
  assert.deepEqual(Object.keys(submission).sort(),['account','declaredExpiry','targetRef','ticket'])
  assert.equal(submission.account,'preview')
  assert.equal(submission.declaredExpiry,Date.parse(recipient.expires))
  const expectedTarget = createHash('sha256').update(submission.ticket+'\0'+recipient.user.email.toLowerCase()).digest('hex')
  assert.ok(submission.targetRef===expectedTarget,'submitted target must match the pasted recipient for this ticket')
  const firstPending = await data(await processing)
  assert.ok(firstPending.progress?.some(event => event.stage === 'account_checked'))
  await panel.waitFor({state:'detached'})
  assert.deepEqual(partnerPosts,['/preflight','/preflight','/confirm','/confirm'])
  page.off('request',recordRequest)
  assert.deepEqual(leakedFields,[])
  const receipt = await data(await reported('fulfilled'))
  assert.equal(receipt.fulfillmentMode,'test')
  assert.match(receipt.testSubscriptionOrder,/^SIM-SUB-[A-F0-9]{16}$/)
  const expectedStages = ['order_created','account_checked','payment_prepared','upstream_order_created','payment_succeeded','subscription_confirmed']
  assert.deepEqual(receipt.progress.map(event => event.stage),expectedStages)
  assert.ok(receipt.progress.every(event => Number.isFinite(Date.parse(event.at))))
  assert.equal(typeof receipt.finishedAt,'string')
  assert.ok(Number.isFinite(Date.parse(receipt.finishedAt)), 'the confirmed receipt must include a valid completion time')

  const completed = page.locator('[data-kc-status="fulfilled"]')
  const time = completed.locator('time[data-completion-time]')
  const expectedText = await page.evaluate(value => new Date(value).toLocaleString('zh-CN'),receipt.finishedAt)
  async function checkDisplayedReceipt() {
    for (const stage of expectedStages) await completed.locator('[data-kc-stage="'+stage+'"]').waitFor({state:'visible'})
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
  assert.deepEqual(refreshed.progress,receipt.progress)
  assert.equal(refreshed.finishedAt,receipt.finishedAt)
  const reopened = (await data(await reissued)).find(record => record.order_id === orderId)
  const sameCards = reopened.groups.flatMap(group => group.card_keys)
  assert.ok(sameCards.length === 1 && sameCards[0] === codes[0], 'the original card must survive reload')
  await checkDisplayedReceipt()
  assert.equal(await page.getByRole('button',{name:'核对充值账号',exact:true}).count(),0)
  t.diagnostic('Observed authorization_expired → pending → fulfilled; reload retained the original card and test subscription order ' + receipt.testSubscriptionOrder + ' at ' + receipt.finishedAt)
})
