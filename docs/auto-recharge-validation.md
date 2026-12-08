# 自动充值升级验证记录

本次在 Windows 工作区、JDK 22.0.2、Maven 3.9.4、Node.js 24.14.0 和 pnpm 10.29.3 下验证。测试使用隔离账户、虚构库存、模拟网关或拦截的浏览器 API。未连接生产数据库、发送真实邮件或发起真实付款、兑换。

| 验证项 | 最终结果 |
| --- | --- |
| Spring Boot 全量干净构建 | 175 项通过，失败 0、错误 0、跳过 0。已生成可运行 JAR。 |
| 前端 Node 测试 | 51 项通过，失败 0。 |
| TypeScript 与 Next.js | `tsc --noEmit` 退出码 0，Next.js 16.1.6 生产构建成功，页面生成阶段 37/37。项目原构建会跳过类型检查，因此单独运行了 tsc。 |
| 浏览器 | 系统 Chrome，桌面 1440×960、移动 390×844 均通过。使用真实页面操作及隔离 API 数据，包括下单响应丢失、刷新空购物车后按原请求找回。 |
| 数据库 | PostgreSQL 17.5 的 PGlite WASM 发行版，从基线 32 张旧表开始，将五份 SQL 顺序执行两遍。历史订单原金额、未知历史手续费、渠道配置关联、钱包补建、退款枚举和禁止负余额断言通过。 |

首次全量合并验证发现了共享测试数据、邮件测试触发时刻和浏览器表单就绪时序问题。已隔离账务测试库、让一次性邮件调度用例明确设置到期时间，并使登录与结账验收等待页面具备交互条件。原生 Windows PostgreSQL 服务受本机企业签名策略限制。部署前还需在目标版本数据库和受控备份上演练升级与恢复。

## 复验命令

在仓库根目录运行。Maven 测试使用 H2，独立的 PostgreSQL 升级验证在下方执行。生产打包不会运行浏览器用例。

```powershell
mvn -B -ntp -f apps/api/pom.xml '-Dspring.mail.host=127.0.0.1' '-Dspring.mail.username=ci@example.invalid' '-Dmail.enabled=false' clean package
pnpm install --frozen-lockfile
pnpm --filter @airecharge/web build
pnpm --filter @airecharge/web exec tsc --noEmit
Push-Location apps/web
node --test tests/*.test.cjs
Pop-Location
```

```powershell
# 第一个终端，启动本地前端
pnpm --filter @airecharge/web exec next dev --hostname 127.0.0.1 --port 3100
# 第二个终端，使用本地安装的 Playwright 和 Chrome
$env:WEB_TEST_URL = 'http://127.0.0.1:3100'
# 如 Playwright 不在 Node 搜索路径，设置 PLAYWRIGHT_PATH 指向其模块目录。
# 如使用系统 Chrome，设置 CHROME_PATH 指向浏览器可执行文件。
node --test apps/web/tests/browser/commerce.cjs
```

```powershell
# 在独立工具目录安装可选测试依赖，避免更改仓库依赖或锁文件。
$pgCheck = Join-Path $env:TEMP 'airecharge-pglite-check'
npm install --prefix $pgCheck @electric-sql/pglite@0.3.10
$env:NODE_PATH = Join-Path $pgCheck 'node_modules'
node apps/api/src/test/postgres/verify-upgrade.cjs
```

## 验收覆盖

- **资金与支付**。充值报价、无需发票/普票/专票、重复与伪造通知、金额和商户绑定、主动查单、逾期付款、渠道轮换、外部支付回包丢失、同请求找回、余额并发扣款、幂等退款、停用后的已收款入账。
- **履约与库存**。旧 CDK 交付、商品与规格快照、模拟预检、账号限制、库存竞争和不足、重复通知、提交超时和 429、按原请求恢复、人工验证、权益延迟、失败释放、已付款未生效保留核实、通知失败重试。
- **发票与财务**。申请来源、资料快照、重复开票保护、管理员审核和登记、本人 PDF 下载、导出、资金变动审计、历史价格与成本、账单差异。
- **界面与权限**。桌面和手机登录，充值与购买、进度、领取、流水、发票全流程及后台管理，标签页隔离、游客收据找回、禁止跨账户访问、停用账号拒绝新操作。

商户实际到账时间、原平台退款和结算、真实 AI Club 授权及权益、真实 SMTP 投递、税务发票真实性需要相应外部系统及负责人进一步核验。代码仅在单事务余额退款完成后记为 `REFUNDED`。第三方异步退款协议确认前，未开放持续中的 `REFUNDING` 流程。正式支付上线条件和操作步骤见[升级手册](auto-recharge-upgrade.md)。
