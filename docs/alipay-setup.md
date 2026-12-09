# 商城直连支付宝配置

商城通过支付宝官方收银台收取人民币货款。直连不会产生易支付这一层的通道费，支付宝的签约费率及适用条件以商户签约页面为准。OrbitCard 的供卡和订阅费用单独结算。

## 1. 在支付宝开放平台开通

1. 登录 [支付宝开放平台](https://open.alipay.com/)，按主体类型完成认证，创建用于本商城的网页应用，并开通电脑网站支付。
2. 需要在手机浏览器打开收银台时，为同一个应用开通手机网站支付。从该应用的能力页面检查两个产品是否已签约。
3. 在应用的开发设置里选择 RSA2 普通公钥模式，将**应用公钥**配置到支付宝。记录应用 App ID、收款账户 PID，下载**支付宝公钥**，自行保存与应用公钥配对的应用私钥。
4. 提交应用审核时按控制台要求填写实际经营类目和网站地址。若控制台要求使用已审核域名，使用绑定商城的 HTTPS 域名。使用沙箱时另取沙箱 App ID、买家、卖家及公钥，按沙箱控制台配置。

[电脑网站支付](https://aipay.alipay.com/article/3743) · [手机网站支付](https://developer.alibaba.com/docs/doc.htm?articleId=105288&docType=1&treeId=203) · [沙箱账号与网关](https://aipay.alipay.com/article/3725)

## 2. 在服务器添加商户配置

商城 API 读取环境变量 `ALIPAY_PROFILE_DIR` 指向的只读目录。目录下每个子目录代表一套不可覆盖的商户配置。用新的配置名称轮换密钥，保留原配置用于老订单的回调和对账。

```text
ALIPAY_PROFILE_DIR/
  merchant-live-v1/
    profile.json
    merchant-private.pem
    alipay-public.pem
```

`merchant-private.pem` 保存 PKCS#8 应用私钥，首行是 `-----BEGIN PRIVATE KEY-----`。`alipay-public.pem` 保存支付宝提供的 X.509 公钥，首行是 `-----BEGIN PUBLIC KEY-----`。使用 RSA 2048 位或以上。两个 PEM 文件及其父目录仅允许运维账号和商城 API 的容器用户读取。以只读方式挂载到 API 容器，KC 和前端均无需该挂载。

```json
{
  "app_id": "2026000000000001",
  "seller_id": "2088000000000001",
  "environment": "production",
  "public_origin": "https://shop.example.com",
  "wap_enabled": false
}
```

用控制台实际值替换示例。手机网站支付签约后才将 `wap_enabled` 改为 `true`。沙箱目录填写 `"environment": "sandbox"`，并且仅在隔离环境设置 `ALIPAY_ALLOW_SANDBOX=true`。商户网页地址必须使用 HTTPS。程序根据它生成异步通知地址 `/api/payments/webhook/alipay` 和订单支付页回跳地址。

## 3. 在商城后台启用

1. 打开 **后台 → 支付渠道管理**，选择 **原生支付宝**，渠道编码用 `alipay`。
2. 填入服务器配置名称，例如 `merchant-live-v1`。费率填写该渠道在商城对账中使用的小数费率，实际账单按支付宝结算核对。
3. 同一渠道编码只启用一条配置。切换易支付前先停用对应的支付宝渠道；原订单仍走各自保存的配置。生产保持模拟支付关闭。
4. 启用前确认公网能访问异步通知入口。配置了来源白名单的站点需要按支付宝当前通知来源同步代理和访问控制规则。

## 4. 验收一笔订单

先在沙箱测试专用商品和账号。打开收银台前从浏览器核对网关、订单号和金额。付款后检查支付宝交易记录、异步通知、商城同一订单的收款和库存交付。刷新订单状态会按原单向支付宝主动查单。异步通知重试应返回同一结果，库存只交付一次。

准备正式首单时，先确认受控买家、测试商品、金额上限和履约方。核对到账、订单与资金流水后，再测试真实 KC 卡密的兑换。启用 OrbitCard 或其他卡台前按对应供应商的契约和授权额度单独验收。

运行包升级会给历史支付配置表增加可空的 `provider_type` 列，原有记录默认沿用易支付确认流程。关闭自动建表的环境在发布前对 `epay_channel_revision` 添加 `VARCHAR(32)` 可空列 `provider_type`。
