'use strict'

const assert = require('node:assert/strict')
const { createHash, createHmac } = require('node:crypto')
const { createServer } = require('node:http')
const { mkdtempSync, rmSync, writeFileSync } = require('node:fs')
const { tmpdir } = require('node:os')
const path = require('node:path')

async function startCardPlatform(t, sourceDirectory) {
  const { openCardPlatform } = require(path.join(sourceDirectory,'card-platforms.cjs'))
  const { CardOperations } = require(path.join(sourceDirectory,'card-operations.cjs'))
  const directory = mkdtempSync(path.join(tmpdir(),'orion-orbit-stage-'))
  const key = 'orbit-stage-account'
  const secret = 'orbit-stage-hmac-secret'
  const config = path.join(directory,'profiles.json')
  writeFileSync(path.join(directory,'api-key'),key,{mode:0o600})
  writeFileSync(path.join(directory,'secret'),secret,{mode:0o600})
  const profile='stage-orbit'
  writeFileSync(config,JSON.stringify({platforms:{
    [profile]:{provider:'orbitcard',apiKeyFile:'api-key',secretFile:'secret',maxWriteAmount:'10.00'},
  }}),{mode:0o600})

  const accepted = new Map()
  const nonces = new Set()
  const subscriptions = new Map()
  const authorizationAttempts = new Set()
  const backend = createServer(async (req,res)=>{
    try {
      if (req.method === 'GET' && req.url?.startsWith('/fixture/authorizations/')) {
        const orderId = req.url.slice('/fixture/authorizations/'.length)
        if (!/^[0-9a-f-]{36}$/.test(orderId)) { res.writeHead(400).end(); return }
        const outcome = authorizationAttempts.has(orderId) ? 'accepted' : 'expired'
        authorizationAttempts.add(orderId)
        res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify({orderId,outcome}))
        return
      }
      if (req.method === 'GET' && req.url?.startsWith('/fixture/subscriptions/')) {
        const orderId = req.url.slice('/fixture/subscriptions/'.length)
        const subscription = subscriptions.get(orderId)
        if (!subscription) { res.writeHead(404).end(); return }
        const status = subscription.checked ? subscription.outcome : 'processing'
        subscription.checked = true
        res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify({
          orderId, status, ...(status !== 'processing' ? { reference: subscription.reference } : {}),
        }))
        return
      }
      const chunks = []
      for await (const chunk of req) chunks.push(chunk)
      const body = Buffer.concat(chunks)
      const headers = req.headers
      const idempotency = headers['idempotency-key']
      const nonce = headers['x-nonce']
      assert.equal(req.method,'POST')
      assert.equal(req.url,'/api/open/v1/createCard')
      assert.equal(headers['x-api-key'],key)
      assert.ok(!nonces.has(nonce))
      assert.ok(Math.abs(Date.now()/1000-Number(headers['x-timestamp']))<30)
      assert.match(idempotency,/^[0-9a-f-]{36}$/)
      assert.equal(headers['x-signature'],createHmac('sha256',secret).update([
        'ORBITCARD-HMAC-SHA256-V1', key, headers['x-timestamp'], nonce, 'POST',
        'orbitcard.cc',req.url,'',createHash('sha256').update(body).digest('hex'),idempotency,
      ].join('\n')).digest('hex'))
      assert.deepEqual(JSON.parse(body),{product_code:'STAGE-PREPAID',amount:'10.00'})
      nonces.add(nonce)
      if (!accepted.has(idempotency)) {
        accepted.set(idempotency,accepted.size+1)
        // Simulate an accepted upstream order whose first HTTP response was lost.
        req.socket.destroy()
        return
      }
      const cardId = accepted.get(idempotency)
      res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify({
        code:0,data:{order_no:'STAGE-OPEN-'+cardId,card_id:cardId,product_code:'STAGE-PREPAID',
          initial_amount:'10.00',status:'success',completed:true},
      }))
    } catch {
      res.writeHead(400).end()
    }
  })
  const funding = new CardOperations(path.join(directory,'funding.sqlite'),()=>now)
  let now=Date.now()
  t.after(async ()=>{
    funding.close()
    if (backend.listening) await new Promise(resolve=>{
      backend.close(resolve)
      backend.closeAllConnections()
    })
    rmSync(directory,{recursive:true,force:true})
  })
  await new Promise(resolve=>backend.listen(0,'127.0.0.1',resolve))
  const platform = openCardPlatform(config,profile,(destination,options)=>{
    const url = new URL(destination)
    assert.equal(url.origin,'https://orbitcard.cc')
    return fetch(new URL(url.pathname,'http://127.0.0.1:'+backend.address().port),options)
  },{writes:true})

  async function orderResult(resource, orderId) {
    const url = new URL('/fixture/'+resource+'/'+encodeURIComponent(orderId), 'http://127.0.0.1:'+backend.address().port)
    const reply = await fetch(url,{signal:AbortSignal.timeout(5000),redirect:'error'})
    assert.equal(reply.status,200)
    const result = await reply.json()
    assert.equal(result.orderId,orderId)
    return result
  }

  return {
    authorizationResult(orderId) {
      return orderResult('authorizations', orderId)
    },
    async fund(redemptionId, shouldDecline) {
      const request = {id:redemptionId,profile,action:'issue',product:'STAGE-PREPAID',amount:'10.00'}
      const pending = await funding.execute(request,platform)
      assert.equal(pending.state,'pending')
      assert.equal(pending.cardId,undefined)
      now += 5000
      const result = await funding.execute(request,platform)
      assert.equal(result.state,'succeeded')
      assert.equal(result.id,redemptionId)
      assert.ok(Number.isSafeInteger(result.cardId) && result.cardId > 0)
      assert.ok(!subscriptions.has(redemptionId))
      subscriptions.set(redemptionId,{
        outcome: shouldDecline ? 'rejected' : 'active',
        reference: 'TEST-ENTITLEMENT-' + redemptionId.replace(/[0-9]/g, digit => 'ghijklmnop'[Number(digit)]),
        checked: false,
      })
    },
    subscriptionResult(orderId) {
      return orderResult('subscriptions', orderId)
    },
    get acceptedCount() { return accepted.size },
  }
}

module.exports = { startCardPlatform }
