const {test} = require("node:test")
const assert = require("node:assert/strict")
const fs = require("node:fs")
const path = require("node:path")
const ts = require("typescript")
const mod = {exports:{}}
const source = fs.readFileSync(path.join(__dirname,"../lib/recharge-money.ts"),"utf8")
new Function("module","exports",ts.transpileModule(source,{compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText)(mod,mod.exports)
const {rechargeQuote} = mod.exports

test("quotes use cents, dynamic commercial rates and half-up rounding",()=>{
  for (const [rate,total] of [[0,"1000.00"],[0.05,"1050.00"],[0.1,"1100.00"]]) {
    assert.equal(rechargeQuote("1000",rate).total,total)
  }
  assert.deepEqual(rechargeQuote("0.10","0.05"),{amount:"0.10",surcharge:"0.01",total:"0.11"})
  assert.equal(rechargeQuote("90000000.01","0.012345").total,"91111050.01")
})
test("non-decimal, negative and fractional-cent principal never produce a quote",()=>{
  for(const amount of ["","-1","1e3","1.005","0","Infinity"]) assert.equal(rechargeQuote(amount,"0.05"),null)
})
