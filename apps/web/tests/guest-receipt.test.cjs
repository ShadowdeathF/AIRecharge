const test=require("node:test")
const assert=require("node:assert/strict")
const fs=require("node:fs")
const path=require("node:path")
const ts=require("typescript")
const compiled=ts.transpileModule(fs.readFileSync(path.join(__dirname,"../lib/guest-receipt.ts"),"utf8"),
  {compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2020}}).outputText

test("email fragment is scrubbed and sent only on operations for its exact order",()=>{
  const order="00000000-0000-4000-a000-000000000001", other=order.replace(/1$/,"2")
  const token="A".repeat(43), saved={}, location={pathname:"/order/query",search:"?orderId="+order,hash:"#receipt="+token}
  const window={location,history:{replaceState(_state,_title,url){ assert.equal(url,"/order/query?orderId="+order); location.hash="" }},
    sessionStorage:{setItem(k,v){saved[k]=v},getItem(k){return saved[k]??null},removeItem(k){delete saved[k]}}}
  function freshTabModule() {
    const m={exports:{}};new Function("module","exports","window",compiled)(m,m.exports,window);return m.exports
  }
  const api=freshTabModule();api.captureGuestReceipt();assert.equal(location.hash,"")
  for(const action of ["refresh","repay","status","export","kc/result","kc/redeem","kc/authorization"]) {
    assert.equal(freshTabModule().receiptFor("/orders/"+order+"/"+action),token)
    assert.equal(api.receiptFor("/orders/"+other+"/"+action),undefined)
  }
  for(const path of ["/orders/query","/orders/deliver"]) {
    assert.equal(api.receiptFor(path,JSON.stringify({order_ids:[order]})),token)
    assert.equal(api.receiptFor(path,JSON.stringify({order_ids:[order,other]})),undefined)
    assert.equal(api.receiptFor(path,JSON.stringify({emails:["guest@example.invalid"]})),undefined)
  }
  assert.equal(api.receiptFor("/orders/"+order+"/mock-pay"),undefined)
  assert.equal(api.receiptFor("/user/profile"),undefined)
  assert.equal(api.receiptFor("/user/kc/lookup"),undefined)
  assert.equal(api.receiptFor("/orders/"+order+"/kc/confirm"),undefined)
})
