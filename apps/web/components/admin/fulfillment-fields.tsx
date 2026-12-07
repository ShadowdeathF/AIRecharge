import { fieldStyle } from "@/components/store/account-data"

export interface DeliverySettings { fulfillment_mode?:string; provider_code?:string; upstream_product?:string; upstream_plan?:string }
export function DeliveryFields({value,change,inherit=false}:{value:DeliverySettings;change:(next:DeliverySettings)=>void;inherit?:boolean}){
  const mode=value.fulfillment_mode || (inherit ? "" : "CDK_DELIVERY")
  return <fieldset className="grid w-full gap-2 rounded-lg border p-3 sm:grid-cols-2"><legend className="px-1 text-sm">{inherit?"规格履约配置":"商品履约配置"}</legend>
    <label>交付方式<select className={fieldStyle} value={mode} onChange={e=>change({fulfillment_mode:e.target.value})}>
      {inherit && <option value="">继承商品设置</option>}<option value="CDK_DELIVERY">CDK 邮件交付</option><option value="AUTO_RECHARGE">自动充值</option><option value="MANUAL_DELIVERY">人工交付</option></select></label>
    {(mode==="AUTO_RECHARGE" || inherit && !mode) && <><label>供应商<select className={fieldStyle} value={value.provider_code || ""} onChange={e=>change({provider_code:e.target.value})}>
      <option value="">{inherit?"继承商品设置":"请选择"}</option><option value="MOCK">模拟供应商</option><option value="AI_CLUB">AI Club（只读接口）</option></select></label>
      {(["upstream_product","upstream_plan"] as const).map((key,i)=><label key={key}>{i?"上游套餐编码":"上游商品编码"}<input className={fieldStyle} value={value[key] || ""} onChange={e=>change({[key]:e.target.value})}/></label>)}</>}
  </fieldset>
}
