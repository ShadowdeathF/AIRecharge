# 商城自动充值升级与验收

分支 `feature/auto-recharge` 以 `cc21649` 为基线。商城继续使用 Java 22、Spring Boot 3.4、PostgreSQL、Next.js 16 和现有组件。支付到账、供应商扣款和订阅权益分别记录。用户可直接购买，也可先充值余额。

## 易支付核查

| 项目 | 仓库核查结果 |
| --- | --- |
| 服务商身份 | 原代码接入易支付兼容聚合协议。商户参数来自部署数据库的 `payment_channels.config_data`。仓库无法确定生产运营商名称、实际域名、商户号或密钥有效性。没有访问生产数据库。 |
| 下单 | 服务端向已配置 HTTPS 网关的 `mapi.php` 提交已签名表单。商城 `alipay` 对应网关 `alipay`，`wechat` 对应 `wxpay`。商品及充值订单先落库，再使用本地订单号作为 `out_trade_no`。 |
| 二维码、跳转 | 从服务端结果读取二维码、H5 链接或允许的支付 App 路径。浏览器回跳只进入订单查询。 |
| 到账 | `GET /api/payments/webhook/epay` 收到通知，核验 MD5 签名、商户号、渠道、商城单号、网关交易号、成功状态、金额，并通过网关 `api.php?act=order` 查单。补查按原商户订单号验证。重复通知复用原入账记录。 |
| 配置 | 管理后台设置商户 `pid`、`key`、`api_url`、`notify_url`、`return_url`、费率、启停、排序。通知 URL 指向上面的公网 HTTPS 接口，同步回跳设为本站 HTTPS 的 `/order/query`。后台读取密钥返回掩码。 |
| 费用与对账 | 下单保存配置版本及手续费报价，到账后可按渠道账单核对单号、网关交易号及实付。历史费率、采购价缺失时标记未知。 |
| 关单、退款 | 超时关闭本地订单。迟到并已核验的成功通知进入 `LATE_PAYMENT_REVIEW`，由财务核对原账单办理补偿。未取得生产服务商的远程关单、退款、查询退款协议。余额商品退款可在符合履约撤销条件时原路退回本站余额。 |
| 实测范围 | JVM 内模拟网关 HTTP 响应，验证从下单、通知或主动查单到账务、发票的链路。商户真实签名参数、通知大小写约定、移动端唤起、结算费率须由运营方在服务商测试商户完成联调。 |

原商户密钥用于兼容协议的服务端查单。网关、出站代理及监控不得记录查询字符串、签名、全部回调参数或 `X-Order-Receipt`。若有切换过商户的历史订单，先检查配置归属和旧密钥有效性。[商户版本与迟到支付](payment-channel-operations.md)

## 升级、部署与回滚

1. 在隔离实例复原待升级版本的一份受控 PostgreSQL 备份。记录原 API、Web 镜像摘要、版本号、数据库架构、时间点和支付渠道配置。备份数据库、上传目录及密钥管理系统中的 JWT 和履约加密密钥。使用 `pg_dump --format=custom --file=before-upgrade.dump` 可备份由 PG 环境变量指定的库。运行 `pg_restore --list before-upgrade.dump`，并在独立空库执行一次完整恢复。
2. 升级窗口停止新下单和后台写入，记录未结订单、在途支付和平台余额。安排回调重试和账单核对。对存量库在应用启动前按文件名升序执行下列五份 SQL。停止遇错的示例命令见下方。保留默认 `CDK_DELIVERY`、关闭钱包业务开关、模拟支付及自动履约后再启动新 API 和 Web。将反向代理的 `/api` 指向同一版本 API。
3. 开启新业务前，核对历史订单金额、库存和发票数据，核对已有用户的钱包补建数，抽查旧商品与订单查询。按下节完成测试库验收。原有采购批次、企业协议价继续生效。
4. 回滚前关闭新业务入口、暂停调度，保存最新备份和平台账单，记录已收款未处理、进行中授权、已分配卡以及待发送通知。新版本已有资金变动时保留升级后的库。先在兼容版本处理在途交易，或冻结这些业务并由财务逐单核实。旧程序的订单和卡密枚举无法读取部分新状态，存在新类型数据时应保持新后端运行并关闭新增功能，或部署经过该库验证的修复版本。
5. 可先回滚前端及兼容服务。确认升级以来没有新增业务写入时，方可在独立库复原升级前备份、核实后切换旧应用。恢复后按平台时间区间补核付款。不要通过删除流水、发票、任务或库存绑定回退。

```powershell
# 测试或升级环境预设 PGHOST、PGPORT、PGDATABASE、PGUSER 和受控认证文件。
Get-ChildItem apps/api/src/main/resources/db/migrations/20261207_*.sql |
  Sort-Object Name | ForEach-Object {
    psql -X -v ON_ERROR_STOP=1 -f $_.FullName
    if ($LASTEXITCODE -ne 0) { throw "迁移失败 $($_.Name)" }
  }
```

全新测试库先按 README 启动隔离 API，让既有 JPA 架构初始化表，关闭 API，再执行增量脚本。初始化演示配置可手动运行 `data.sql`。需要创建首个管理员时，在同一 psql 会话中将 `airecharge.bootstrap_admin_hash` 设置为管理员独立生成的 BCrypt 哈希；缺少哈希则跳过管理员种子。存量库无需重新运行初始化数据。

## 环境与开关

| 配置 | 含义 |
| --- | --- |
| `DB_URL`、`DB_USERNAME`、`DB_PASSWORD`、`JWT_SECRET` | 各环境使用独立数据源和随机 JWT 密钥。旧环境如果仍依赖内置 JWT 示例值，升级时设置新值，用户需重新登录。 |
| `PASSWORD_PLAIN=false` | 新密码使用哈希保存。如老库有明文密码，短期启用兼容读取；该用户成功登录后升级存储。管理员先更换历史公共初始化密码，再开放外部访问。 |
| `RECHARGE_ENABLED=false`、`PAYMENT_MOCK_ENABLED=false` | 在隔离测试库启用两者后使用 Mock 履约及模拟支付。生产环境保留模拟支付关闭。 |
| `RECHARGE_TOKEN_KEY` | 32 个随机字节的 Base64 编码，例 `openssl rand -base64 32`。用于持久化任务查询、预检及验证凭证。所有实例使用同一受控密钥。保留可恢复备份。 |
| `AI_CLUB_API_KEY` | 服务端 Bearer Key。只读能力使用附件指定的固定 HTTPS 根路径，Mock 测试无需此 Key。真实资格检测、兑换因上游要求完整 Session 而关闭。 |
| `MAIL_ENABLED`、`MAIL_HOST`、`MAIL_PORT`、`MAIL_USERNAME`、`MAIL_PASSWORD`、`MAIL_SITE_URL` | 测试邮件使用隔离的 SMTP 邮箱或模拟发送器。收据链接指向本站。独立邮件线程默认连接、读取、写入超时分别为 5000、10000、10000 毫秒，可用 `MAIL_SMTP_CONNECT_TIMEOUT_MS`、`MAIL_SMTP_READ_TIMEOUT_MS`、`MAIL_SMTP_WRITE_TIMEOUT_MS` 调整。 |
| 管理后台 | 钱包启停、金额范围、快捷金额、普票与专票商业加价在「余额与财务」设置。供应商、轮询间隔、并发限制、商品及规格履约方式分别在「供应商」与「商品管理」设置。 |

## 数据库变更

| 增量脚本 | 表和主要字段 |
| --- | --- |
| `20261207_01_payment_fees.sql` | `payment_channels.fee_rate`、`orders.invoice_requested`。 |
| `20261207_02_wallet.sql` | 新增 `user_wallet`、`wallet_transaction`、`wallet_recharge_order`。保存可用及冻结余额、累计款项、流水唯一业务关联、操作人、前后金额、充值本金、加价与开票快照。`orders` 增加费率和手续费快照，扩展订单类型及退款状态约束。 |
| `20261207_03_invoices.sql` | 新增 `invoice_profiles`、`invoice_applications`、`invoice_files`、`invoice_events`。记录资料快照、源订单、实付/申请/实开金额、票号、PDF 和审核记录。 |
| `20261207_04_recharge.sql` | 新增 `recharge_provider`、`recharge_task`、`recharge_task_log`、`recharge_mock_redemption`、`recharge_notification`。`products/product_specs/order_items` 增加交付方式、供应商及上游商品套餐，`card_keys` 增加供应商归属、库存指纹和状态，`orders` 增加履约检查时间和游客收据盐。 |
| `20261207_05_epay_channel_history.sql` | 新增 `epay_channel_revision` 及 `payment_channels.epay_revision_id`、`orders.epay_revision_id`。为可确定商户归属的存量单回填版本。 |

完整字段、类型、约束和索引见[迁移目录](../apps/api/src/main/resources/db/migrations)。

## 页面与服务入口

| 角色 | 页面 |
| --- | --- |
| 买家 | `/`、`/product/[id]`、`/checkout`、`/pay/[orderId]`、`/order/query`、`/profile`、`/my/orders`、`/my/account`、`/my/recharge`、`/my/transactions`、`/my/recharge-tasks`、`/my/invoices`。 |
| 运营 | `/admin/wallet` 查用户余额、充值单、全部流水、账单差异、费率与利润；`/admin/users` 定位用户钱包；`/admin/orders` 查订单；`/admin/payment-channels` 管理收款渠道与核验记录。 |
| 履约与财务 | `/admin/products` 配置 SKU，`/admin/card-keys` 导入库存，`/admin/providers` 配置供应商及核对库存，`/admin/recharge` 处理任务和售后，`/admin/invoices` 审核、开票、下载、导出。 |

API 前缀为 `/api`。钱包和发票的逐端点参数及权限分别见[钱包财务](wallet-finance.md)和[发票管理](invoice-operations.md)。

| 模块 | HTTP 入口 |
| --- | --- |
| 下单与收据 | `POST /orders`、`/orders/from-cart`、`/orders/checkout-receipt`、`/orders/{id}/refresh`、`/orders/{id}/repay`、`/orders/{id}/receipt-email`，`GET /orders/{id}/status`。收据权限同步用于查询、领取与导出。 |
| 支付运营 | `GET /admin/payment-channels/callbacks`。现有渠道管理 API 增加费率和新订单的配置版本。 |
| 用户资金 | `GET /wallet`、`/wallet/config`、`/wallet/transactions`，`GET/POST /wallet/recharges`。 |
| 后台资金 | `GET /admin/wallet/{accounts,transactions,recharges,summary}`，`GET/PUT /admin/wallet/config`，`POST /admin/wallet/accounts/{id}/adjust`、`/admin/wallet/orders/{id}/refund`、`/admin/wallet/reconcile`，`PUT /admin/wallet/accounts/{id}/status`。 |
| 用户履约 | `GET /user/recharge-tasks` 支持订单号、状态和分页，`POST /user/recharge-tasks/{id}/authorize`、`/{id}/mock-verify`。模拟动作接受空请求体。 |
| 运营履约 | `GET /admin/recharge/{stats,tasks,providers,inventory}`，`GET /admin/recharge/tasks/{id}/logs`，`POST /admin/recharge/tasks/{id}/{query,review}`。供应商更新和检测为 `PUT /admin/recharge/providers/{code}`、`POST /admin/recharge/providers/{code}/test`，单卡校验/查询为 `POST /admin/recharge/providers/{code}/cards/{id}/{validate,lookup}`，批量对账为 `POST /admin/recharge/reconcile`。 |
| 发票 | `/user/invoices` 下含申请、记录、可开票订单、撤回、重提、抬头 CRUD、本人 PDF；`/admin/invoices` 下含分页、审核、驳回、开具、受控文件下载、CSV 导出。 |

## 负责人测试环境验收

1. 配好独立 PostgreSQL、JWT、Mock 开关和履约加密密钥，按照 README 启动前后端。启用测试钱包和 Mock 供应商，导入虚构测试码。新建一个客户和一个独立管理员账号。
2. 测试充值 1000 元并选专票，核对默认应付 1100、到账 1000、加价 100。模拟付款两次，核对原单号下只有一笔充值流水和一张待审核申请。另试无票、普票和余额不足。
3. 从商品页、购物车分别选直接付款和余额支付。核对企业协议价、订单行快照和扣款后的账户。对未交付且符合撤销条件的余额订单执行两次退款，核对余额、退款流水和审计。游客从邮件新标签打开单笔收据。
4. 在充值进度对测试套餐授权。用 `mock-success` 观察受理、上游付款、最终权益确认，用 `mock-verify` 测人工验证。关闭浏览器再打开，或重启测试 API，核对沿用原任务、库存和请求号。原 CDK 商品照常交付，自动充值单不显示内部卡密。[履约场景](recharge-fulfillment.md)
5. 登录财务后台审核申请，上传测试 PDF，核对实开金额、导出 CSV 和本人下载权限。导入有一笔金额差异的模拟平台账单，检查匹配结果。确认充值本金、商品收入、未消费余额、成本未知项分开列示。
6. 在开启真实收款前，由运营方核对具体网关沙箱字段、账单格式、手续费和退款办法，由财务确认加价、开票时点与实际税费。支付宝/微信官方直连接口、自动税务开票及真实用户完整登录 Session 兑换均未启用。

[复验命令与结果](auto-recharge-validation.md) · [逐文件变更清单](auto-recharge-files.md)
