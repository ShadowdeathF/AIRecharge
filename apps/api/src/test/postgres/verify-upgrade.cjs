// Run against an isolated in-memory PostgreSQL engine. The fixture contains only cc21649 DDL.
const { PGlite } = require("@electric-sql/pglite")
const { readFileSync, readdirSync } = require("node:fs")
const { join } = require("node:path")
const { randomUUID } = require("node:crypto")
const assert = require("node:assert/strict")

async function main() {
  const db = new PGlite()
  const scripts = join(__dirname, "../../main/resources/db/migrations")
  const user = randomUUID(), order = randomUUID(), channel = randomUUID()
  try {
    console.log((await db.query("SELECT version() AS version")).rows[0].version)
    await db.exec(readFileSync(join(__dirname,"baseline-cc21649.sql"),"utf8"))
    await db.query("INSERT INTO users(id,username,email,password_hash,role,is_deleted,points,failed_login_attempts) VALUES ($1,'upgrade','fixture@example.invalid','unused','USER',0,0,0)",[user])
    await db.query("INSERT INTO orders(id,user_id,order_type,status,actual_amount,total_amount,payment_method,paid_at,points_deducted) VALUES ($1,$2,'DIRECT','DELIVERED',15,15,'alipay',now(),0)",[order,user])
    await db.query("INSERT INTO payment_channels(id,channel_code,channel_name,provider_type,config_data,is_deleted,sort_order) VALUES ($1,'alipay','fixture','epay','{}',0,0)",[channel])
    const files = readdirSync(scripts).filter(file=>file.startsWith("20261207_")).sort()
    assert.equal(files.length,5)
    for (let pass = 1; pass <= 2; pass++) {
      for (const file of files) {
        await db.exec(readFileSync(join(scripts,file),"utf8"))
        console.log("Pass",pass,file)
      }
    }
    const row = (await db.query("SELECT actual_amount,payment_fee_amount,available_balance,epay_revision_id FROM orders JOIN user_wallet USING(user_id) WHERE id=$1",[order])).rows[0]
    assert.equal(row.actual_amount,"15.00")
    assert.equal(row.payment_fee_amount,null)
    assert.equal(row.available_balance,"0.00")
    assert.equal(row.epay_revision_id,channel)
    await db.query("INSERT INTO orders(id,user_id,order_type,status,actual_amount,payment_method,points_deducted) VALUES ($1,$2,'WALLET_RECHARGE','REFUNDED',1,'wallet',0)",[randomUUID(),user])
    await assert.rejects(db.query("UPDATE user_wallet SET available_balance=-1 WHERE user_id=$1",[user]),error=>error.code==="23514")
    console.log("PASS historical balances, fees, channel revision, new states and nonnegative constraint")
  } finally {
    await db.close()
  }
}
main().catch(error=>{console.error(error);process.exitCode=1})
