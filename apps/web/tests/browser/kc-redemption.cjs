'use strict'
// Browser coverage for the delivered order UI. Only loopback fixtures are accepted.
const test = require('node:test')
const assert = require('node:assert/strict')
const { chromium } = require(process.env.PLAYWRIGHT_PATH || 'playwright')
const base = new URL(process.env.WEB_TEST_URL || 'http://127.0.0.1:13918')
assert.ok(['localhost', '127.0.0.1', '[::1]'].includes(base.hostname))
const orderId = '00000000-0000-4000-8000-000000000002'
const code = 'KC-' + 'A'.repeat(26)
const receipt = 'B'.repeat(43)

test('the redemption center locates a purchased code and opens its receipt without exposing the code in the URL', async () => {
  const browser = await chromium.launch({executablePath:process.env.CHROME_PATH})
  try {
    const page = await browser.newPage()
    const requests = []
    await page.route('**/api/**', async route => {
      const req = route.request(), path = new URL(req.url()).pathname.slice(4)
      let data = {}
      if (path === '/cart') data = {items:[],total_amount:0,item_count:0}
      if (path === '/user/kc/lookup' || path === '/user/kc/orders/'+orderId+'/result') {
        assert.equal(req.method(),'POST')
        assert.deepEqual(req.postDataJSON(),{code})
        requests.push(path)
        data = path.endsWith('/lookup') ? {orderId,title:'Fixture subscription',spec:'One month'} : {status:'awaiting_authorization'}
      }
      await route.fulfill({json:{code:0,data}})
    })
    await page.goto(new URL('/redeem',base).href)
    await page.getByRole('link',{name:'登录下单账号'}).waitFor()
    assert.equal(await page.getByRole('link',{name:'游客购买或找不到卡密？从订单找回'}).getAttribute('href'),'/order/query')
    await page.evaluate(()=>{
      sessionStorage.setItem('auth_token','fixture-token')
      sessionStorage.setItem('userProfile',JSON.stringify({id:'buyer',role:'USER',username:'buyer'}))
    })
    await page.reload()
    const input = page.getByLabel('输入兑换码')
    await input.fill('invalid')
    await page.getByRole('button',{name:'识别兑换码'}).click()
    await page.getByText('请输入完整的 KC 兑换码，包含开头的 KC-。').waitFor()
    assert.deepEqual(requests,[])
    await input.fill(code.toLowerCase())
    await page.getByRole('button',{name:'识别兑换码'}).click()
    await page.getByRole('heading',{name:'Fixture subscription'}).waitFor()
    await page.locator('[data-kc-status="awaiting_authorization"]').waitFor()
    const located = new URL(page.url())
    assert.equal(located.pathname,'/redeem')
    assert.deepEqual([...located.searchParams.entries()],[['order',orderId]])
    assert.ok(requests.includes('/user/kc/lookup') && requests.includes('/user/kc/orders/'+orderId+'/result'))
    assert.equal(await page.getByRole('link',{name:'打开原订单'}).getAttribute('href'),'/order/query?orderId='+orderId)
    await page.getByRole('button',{name:'使用其他兑换码'}).click()
    await input.waitFor()
    assert.equal(await input.inputValue(),'')
    assert.equal(new URL(page.url()).search,'')
  } finally { await browser.close() }
})

test('delivered codes show the authorized customer the current state and next action', async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH })
  try {
    for (const identity of ['stranger','guest','buyer']) {
      const context = await browser.newContext()
      const page = await context.newPage()
      let status = 'not_started'
      let transientError = false
      let hostedOrigin = ''
      const actions = []
      if (identity === 'buyer') await context.addInitScript(() => {
        sessionStorage.setItem('auth_token','fixture-token')
        sessionStorage.setItem('userProfile',JSON.stringify({id:'buyer',role:'USER',username:'buyer'}))
      })
      await context.route('**/api/**', async route => {
        const req = route.request()
        const path = new URL(req.url()).pathname.slice(4)
        const authenticated = req.headers().authorization === 'Bearer fixture-token'
        const guest = req.headers()['x-order-receipt'] === receipt
        let data = {}
        if (path === '/orders/query') data = authenticated || guest ? [{
          id:orderId,status:'DELIVERED',order_type:'CART',total_amount:1,actual_amount:1,created_at:'2026-01-01',
        }] : []
        if (path === '/orders/deliver') {
          assert.ok(authenticated || guest)
          data = [{order_id:orderId,status:'DELIVERED',groups:[{product_title:'Fixture',card_keys:[code,'ordinary-test-code']}]}]
        }
        if (path === '/cart') data = {items:[],total_amount:0,item_count:0}
        if (path.includes('/kc/')) {
          assert.ok(authenticated || guest)
          const action = path.split('/').at(-1)
          const expected = authenticated ? '/user/kc/orders/'+orderId : '/orders/'+orderId+'/kc'
          assert.equal(path,expected+'/'+action)
          assert.equal(req.method(),'POST')
          assert.deepEqual(req.postDataJSON(),{code})
          actions.push(action)
          if (action === 'redeem') status = 'awaiting_authorization'
          if (action === 'authorization') return hostedOrigin ?
            route.fulfill({json:{code:0,data:{authorizationUrl:hostedOrigin+'/authorize#'+'T'.repeat(43)}}}) :
            route.fulfill({status:503,json:{code:503,message:'尚未配置授权入口'}})
          if (transientError) {
            transientError = false
            return route.fulfill({status:503,json:{code:503,message:'Test service unavailable'}})
          }
          data = {status}
        }
        return route.fulfill({json:{code:0,message:'OK',data}})
      })
      await page.goto(new URL('/order/query?orderId='+orderId+(identity==='guest'?'#receipt='+receipt:''),base).href)
      if (identity === 'stranger') {
        await page.getByText('未找到订单',{exact:true}).waitFor()
        assert.equal(await page.getByText('ordinary-test-code').count(),0)
        assert.deepEqual(actions,[])
      } else {
        await page.getByText('待兑换',{exact:true}).waitFor()
        assert.ok(actions.length && actions.every(a=>a==='result'))
        assert.equal(await page.getByText(code,{exact:true}).count(),0)
        await page.getByRole('button',{name:'显示',exact:true}).click()
        await page.getByText(code,{exact:true}).waitFor()
        await page.getByRole('button',{name:'核对充值账号',exact:true}).click()
        await page.getByText('尚未配置授权入口',{exact:true}).waitFor()
        assert.deepEqual(actions.filter(a=>a!=='result'),['redeem','authorization'])
        if (identity === 'buyer') {
          hostedOrigin = 'https://partner.example.invalid'
          const open = page.getByRole('button',{name:'核对充值账号',exact:true})
          await open.click()
          const panel = page.getByRole('region',{name:'充值账号确认',exact:true})
          await panel.getByText('此履约方使用独立授权页。完成后返回订单即可查看进度。').waitFor()
          assert.equal(await panel.locator('iframe').count(),0)
          assert.equal(new URL(await panel.getByRole('link',{name:'单独打开授权页'}).getAttribute('href')).origin,hostedOrigin)
          await page.getByRole('button',{name:'收起账号确认',exact:true}).click()
          await panel.waitFor({state:'detached'})
          await open.and(page.locator(':focus')).waitFor()
        }
        assert.equal(await page.getByText('履约方已确认',{exact:true}).count(),0)
        transientError = true
        const refresh = page.getByRole('button',{name:'刷新进度',exact:true})
        await refresh.click()
        await page.getByText('暂时无法确认兑换状态，请重新查询。',{exact:true}).waitFor()
        assert.equal(await page.getByRole('button',{name:'核对充值账号',exact:true}).count(),0)
        status = 'authorization_expired'
        await refresh.click()
        await page.getByRole('button',{name:'重新核对充值账号',exact:true}).waitFor()
        status = 'pending'
        await refresh.click()
        await page.getByText('充值处理中',{exact:true}).waitFor()
        status = 'failed'
        await refresh.click()
        await page.getByText('兑换失败',{exact:true}).waitFor()
        status = 'fulfilled'
        await page.reload()
        await page.getByText('履约方已确认',{exact:true}).waitFor()
        assert.equal(await page.locator('[data-kc-status="fulfilled"] time').count(),0)
        assert.deepEqual(actions.filter(a=>a!=='result'),identity === 'buyer' ? ['redeem','authorization','authorization'] : ['redeem','authorization'])
      }
      await context.close()
    }
  } finally { await browser.close() }
})

test('an embedded provider finishes inside the originating order and KC supplies the displayed state', async () => {
  const browser = await chromium.launch({executablePath:process.env.CHROME_PATH})
  const storefront = 'http://127.0.0.1:3103'
  const provider = 'http://127.0.0.1:3091'
  try {
    const context = await browser.newContext()
    const page = await context.newPage()
    if (base.origin !== storefront) {
      await context.route(storefront+'/**', async route => {
        const target = new URL(route.request().url())
        const response = await route.fetch({url:new URL(target.pathname+target.search,base).href})
        await route.fulfill({response})
      })
    }
    await context.addInitScript(() => {
      sessionStorage.setItem('auth_token','fixture-token')
      sessionStorage.setItem('userProfile',JSON.stringify({id:'buyer',role:'USER',username:'buyer'}))
    })
    let state = 'awaiting_authorization', ready = true, failStatusRead = false
    let authorizations = 0
    const finishedAt = '2026-12-10T08:07:06Z'
    const testSubscriptionOrder = 'SIM-SUB-ABCDEF0123456789'
    await context.route('**/api/**', async route => {
      const req = route.request(), path = new URL(req.url()).pathname.slice(4)
      let data = {}
      if (path === '/orders/query') data = [{id:orderId,status:'DELIVERED',order_type:'CART',actual_amount:1}]
      if (path === '/orders/deliver') data = [{order_id:orderId,status:'DELIVERED',groups:[{product_title:'Subscription',card_keys:[code]}]}]
      if (path === '/cart') data = {items:[],total_amount:0,item_count:0}
      if (path.endsWith('/result')) {
        if (failStatusRead) return route.fulfill({status:503,json:{code:503,message:'Test connection interrupted'}})
        data = state === 'fulfilled' ? {status:state,fulfillmentMode:'test',finishedAt,testSubscriptionOrder} : {status:state}
      }
      if (path.endsWith('/authorization')) {
        assert.deepEqual(req.postDataJSON(),{code})
        authorizations++
        data = {authorizationUrl:provider+'/authorize#'+'T'.repeat(43)}
      }
      await route.fulfill({json:{code:0,data}})
    })
    // This transport fixture emits the partner message only after the test's explicit action.
    // The hosted preview suite checks the real form's manual entry and request payloads.
    await context.route(provider+'/authorize', route => route.fulfill({contentType:'text/html',body:
      '<button id="finish">Report fixture result</button><script>const send=type=>parent.postMessage({type},"'+storefront+'");'+
      (ready?'send("kc-authorization-ready");':'')+'document.getElementById("finish").onclick=()=>send("kc-authorization-finished");</script>'}))
    const orderUrl = storefront+'/order/query?orderId='+orderId
    await page.goto(orderUrl)
    const tracker = page.getByRole('list',{name:'充值步骤'})
    await tracker.locator('[aria-current="step"]').getByText('确认账号').waitFor()
    const otherOrders = page.getByRole('button',{name:'查其他订单'})
    await otherOrders.click()
    await page.getByRole('textbox',{name:'请输入订单号 / 邮箱'}).waitFor()
    await otherOrders.click()
    const panel = page.getByRole('region',{name:'充值账号确认',exact:true})
    assert.equal(authorizations,0)
    await page.getByRole('button',{name:'核对充值账号',exact:true}).click()
    await panel.frameLocator('iframe').getByRole('button',{name:'Report fixture result'}).waitFor()
    await panel.getByRole('link',{name:'单独打开授权页'}).waitFor({state:'hidden'})
    assert.equal(await page.getByRole('dialog').count(),0)
    assert.equal(await page.evaluate(() => [document.body, document.documentElement]
      .some(el => ['hidden','clip'].includes(getComputedStyle(el).overflowY))),false)
    assert.equal(authorizations,1)
    await otherOrders.focus()
    await page.keyboard.press('Escape')
    assert.equal(await panel.isVisible(),true)
    const sibling = await page.evaluateHandle(origin => {
      const frame = document.createElement('iframe')
      frame.src = origin+'/authorize'
      frame.hidden = true
      document.body.appendChild(frame)
      return frame
    }, provider)
    const siblingFrame = await sibling.asElement().contentFrame()
    await siblingFrame.waitForURL(provider+'/authorize')
    await siblingFrame.evaluate(origin => parent.postMessage({type:'kc-authorization-finished'},origin),storefront)
    await page.evaluate(() => window.postMessage({type:'kc-authorization-finished'},location.origin))
    assert.equal(await panel.isVisible(),true)
    state = 'authorization_expired'
    await panel.frameLocator('iframe').getByRole('button',{name:'Report fixture result'}).click()
    await page.getByText('授权已过期',{exact:true}).waitFor()
    assert.equal(page.url(),orderUrl)
    assert.equal(await panel.count(),0)
    assert.equal(authorizations,1)
    ready = false
    const reopen = page.getByRole('button',{name:'重新核对充值账号',exact:true})
    await reopen.click()
    await panel.getByText('授权页未就绪，可以单独打开。').waitFor({timeout:15000})
    await panel.getByRole('link',{name:'单独打开授权页'}).focus()
    await page.keyboard.press('Escape')
    await panel.waitFor({state:'detached'})
    await reopen.and(page.locator(':focus')).waitFor()
    assert.equal(authorizations,2)
    assert.equal(page.url(),orderUrl)
    state = 'pending'
    await page.reload()
    await page.locator('[data-kc-status="pending"]').waitFor()
    await tracker.locator('[aria-current="step"]').getByText('充值结果').waitFor()
    failStatusRead = true
    await page.getByRole('button',{name:'刷新进度'}).click()
    await page.getByRole('alert').filter({hasText:'暂时无法确认兑换状态'}).waitFor()
    assert.equal(await page.locator('[data-kc-status="pending"]').count(),1)
    failStatusRead = false
    state = 'fulfilled'
    await page.getByText('测试履约已完成',{exact:true}).waitFor({timeout:16000})
    assert.equal(await page.locator('[data-kc-status="fulfilled"] time').getAttribute('datetime'),finishedAt)
    await page.getByText('测试上游单号',{exact:true}).waitFor()
    assert.equal(await page.locator('[data-kc-status="fulfilled"] dd').innerText(),testSubscriptionOrder)
    assert.equal(await page.getByText('履约方已确认',{exact:true}).count(),0)
    assert.equal(await tracker.locator('[aria-current="step"]').count(),0)
    await context.close()
  } finally { await browser.close() }
})
