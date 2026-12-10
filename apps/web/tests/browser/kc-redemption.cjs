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

test('delivered codes show the authorized customer the current state and next action', async () => {
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH })
  try {
    for (const identity of ['stranger','guest','buyer']) {
      const context = await browser.newContext()
      const page = await context.newPage()
      let status = 'not_started'
      let transientError = false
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
          if (action === 'authorization') return route.fulfill({status:503,json:{code:503,message:'尚未配置授权入口'}})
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
        await page.getByRole('button',{name:'授权充值账号',exact:true}).click()
        await page.getByText('尚未配置授权入口',{exact:true}).waitFor()
        assert.deepEqual(actions.filter(a=>a!=='result'),['redeem','authorization'])
        assert.equal(await page.getByText('权益已到账',{exact:true}).count(),0)
        transientError = true
        const refresh = page.getByRole('button',{name:'刷新进度',exact:true})
        await refresh.click()
        await page.getByText('暂时无法确认兑换状态，请重新查询。',{exact:true}).waitFor()
        assert.equal(await page.getByRole('button',{name:'授权充值账号',exact:true}).count(),0)
        status = 'authorization_expired'
        await refresh.click()
        await page.getByRole('button',{name:'重新授权充值账号',exact:true}).waitFor()
        status = 'pending'
        await refresh.click()
        await page.getByText('充值处理中',{exact:true}).waitFor()
        status = 'failed'
        await refresh.click()
        await page.getByText('兑换失败',{exact:true}).waitFor()
        status = 'fulfilled'
        await page.reload()
        await page.getByText('权益已到账',{exact:true}).waitFor()
        assert.deepEqual(actions.filter(a=>a!=='result'),['redeem','authorization'])
      }
      await context.close()
    }
  } finally { await browser.close() }
})
