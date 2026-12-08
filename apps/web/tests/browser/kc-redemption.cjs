'use strict'
// Run against the local storefront built with NEXT_PUBLIC_KC_REDEMPTION_ENABLED=true.
const test = require('node:test')
const assert = require('node:assert/strict')
const { chromium } = require(process.env.PLAYWRIGHT_PATH || 'playwright')
const base = new URL(process.env.WEB_TEST_URL || 'http://127.0.0.1:13918')
assert.ok(['localhost', '127.0.0.1', '[::1]'].includes(base.hostname))
const orderId = '00000000-0000-4000-8000-000000000002'
const code = 'KC-' + 'A'.repeat(26)

test('buyer requests redemption explicitly and recovers from an uncertain result', async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH })
  try {
    for (const loggedIn of [false, true]) {
      const context = await browser.newContext()
      const page = await context.newPage()
      let status = 'not_started'
      let transientError = false
      const calls = []
      if (loggedIn) await context.addInitScript(() => {
        sessionStorage.setItem('auth_token', 'fixture-token')
        sessionStorage.setItem('userProfile', JSON.stringify({id:'buyer', role:'USER', username:'buyer'}))
      })
      await context.route('**/api/**', async route => {
        const req = route.request()
        const path = new URL(req.url()).pathname.slice(4)
        let data = {}
        if (path === '/orders/query') data = [{
          id: orderId, status:'DELIVERED', order_type:'CART', total_amount:1, actual_amount:1, created_at:'2026-01-01',
        }]
        if (path === '/orders/deliver') data = [{
          order_id:orderId, status:'DELIVERED', groups:[{product_title:'Fixture',card_keys:[code,'ordinary-test-code']}],
        }]
        if (path === '/cart') data = {items:[],total_amount:0,item_count:0}
        if (path.startsWith('/user/kc/orders/')) {
          const action = path.split('/').at(-1)
          assert.equal(path, '/user/kc/orders/' + orderId + '/' + action)
          assert.equal(req.method(), 'POST')
          assert.equal(req.headers().authorization, 'Bearer fixture-token')
          assert.deepEqual(req.postDataJSON(), {code})
          calls.push(action)
          if (action === 'redeem') status = 'pending'
          if (transientError) {
            transientError = false
            return route.fulfill({status:503,json:{code:503,message:'Test service unavailable'}})
          }
          data = {status}
        }
        return route.fulfill({json:{code:0,message:'OK',data}})
      })
      await page.goto(new URL('/order/query?orderId=' + orderId, base).href, {waitUntil:'domcontentloaded'})
      await page.getByText('ordinary-test-code', {exact:true}).waitFor()
      const query = page.getByRole('button', {name:'查看兑换状态',exact:true})
      const redeem = page.getByRole('button', {name:'申请兑换',exact:true})
      assert.equal(await query.count(), loggedIn ? 1 : 0)
      assert.equal(await redeem.count(), 0)
      assert.deepEqual(calls, [])
      if (loggedIn) {
        await query.click()
        await redeem.click()
        await page.getByText('已提交，等待履约方确认。', {exact:true}).waitFor()
        transientError = true
        await query.click()
        await page.getByText('暂时无法确认兑换状态，请重新查询。', {exact:true}).waitFor()
        assert.equal(await redeem.count(), 0)
        status = ['fulfilled']
        await query.click()
        await query.waitFor()
        assert.equal(await page.getByText('履约方已确认权益到账。', {exact:true}).count(), 0)
        status = 'failed'
        await query.click()
        await page.getByText('履约方已确认兑换失败，请联系商家。', {exact:true}).waitFor()
        assert.equal(await redeem.count(), 0)
        status = 'fulfilled'
        await query.click()
        await page.getByText('履约方已确认权益到账。', {exact:true}).waitFor()
        assert.deepEqual(calls, ['result','redeem','result','result','result','result'])
      }
      await context.close()
    }
  } finally { await browser.close() }
})
