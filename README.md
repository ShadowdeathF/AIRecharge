# AIRecharge

AI Recharge 数字商品商城，前后端在同一仓库管理。

余额、发票、供应商履约的部署、回滚和验收见[商城升级手册](docs/auto-recharge-upgrade.md)。具体变更见[文件清单](docs/auto-recharge-files.md)。

## 项目结构

- `apps/web`：Next.js 16、React 19、TypeScript 商城与管理后台。
- `apps/api`：Java 22、Spring Boot 3.4、JPA 后端。
- `docs`：实施计划与验证说明。

## 当前功能

- 商城：真实商品、规格、搜索筛选、购物车、游客与会员订单、卡密交付。
- 响应式布局，访客可选择语言和亮色/暗色/跟随系统。
- 经营工作台：今天/昨天/近7天/近30天/上月/自定义付款日期，渠道筛选、上一周期比较；点击趋势查看当天订单，明细支持搜索、状态筛选、分页、勾选合计及CSV导出。
- 对账导出：整个筛选范围最多10000笔，勾选导出最多100笔；含渠道支付单号、上海时区付款时间及CNY金额。渠道到账与手续费目前明确为尚未核对。
- 石墨灰后台暗色布局，保留亮色、语言选择、真实低库存提醒和订单详情。
- 站点外观：后台统一配色、电脑和手机横幅、横幅开关、标题、说明和跳转链接。
- 支付：保留易支付接入；真实商户参数需要单独配置。原生微信/支付宝仍未实现。
- 已移除 USDT 和积分业务入口；保留数据库历史字段，不做破坏性数据清理。

## 本地开发

准备 Java 22、Maven 3.9+、Node.js 22、pnpm 10.29.3 和 MySQL 8.4。后端配置见 `apps/api/src/main/resources/application.yml` 和 `.env.example`。通过环境变量配置数据库、JWT 和邮件。现有 PostgreSQL 实例继续使用原 JDBC 地址，迁移样本核对完成后才切换地址。

```powershell
# 后端：在当前终端设置 DB_URL、DB_USERNAME、DB_PASSWORD、JWT_SECRET 等变量
# 本地不发邮件时使用 MAIL_ENABLED=false；密码使用 PASSWORD_PLAIN=false
mvn -f apps/api/pom.xml spring-boot:run

# 前端：另一个终端，项目根目录
pnpm install --frozen-lockfile
pnpm dev:web
```

前端默认代理到 `http://localhost:8083`；可通过 `BACKEND_URL` 指定后端地址。数据库表由现有 JPA 配置创建；全新实例的初始化数据和管理员哈希设置见升级手册。存量实例先执行增量脚本。

本机已有 `start-local.cmd` / `stop-local.cmd` 辅助脚本，依赖本机 `.local` 内的运行环境。`.local`、数据库、上传文件、登录信息和构建产物不进入 Git，新克隆环境使用上面的标准开发方式。

本地启动脚本读取 `.local/runtime-config.json` 中的 `dbUrl`、`dbUsername`、`dbPassword` 和 `jwtSecret`。MySQL 服务独立运行。旧本机配置只包含 `dbName` 时，仍沿用本机 PostgreSQL 连接。更新已有实例时沿用原 JWT 密钥，邮件链接使用 `MAIL_SITE_URL`。

### 模拟支付测试

后端环境变量 `PAYMENT_MOCK_ENABLED=true` 开启测试支付，本机 `start-local.ps1` 已启用。默认配置与生产环境模板为关闭。

选择商品或购物车中的“模拟支付（测试）”下单，在支付页点击“模拟支付成功”，随后进入订单查询与正常发货流程。商品需要有可用库存。测试订单的支付方式为 `mock`，钱包财务报表单列模拟收款。

接口为 `POST /api/orders/{orderId}/mock-pay`，前台封装为 `orderApi.mockPay(orderId)`。会员使用下单账号的 Bearer Token，游客使用下单时的 `X-Session-Token`。首次游客直接下单会返回此响应头，前台自动保存在当前标签页。接口仅接受有效期内的模拟支付订单，已付款或已发货时重复调用返回现有状态。

## 验证

```powershell
mvn -B -ntp -f apps/api/pom.xml -Dspring.mail.host=127.0.0.1 -Dspring.mail.username=ci@example.invalid -Dmail.enabled=false package
pnpm build:web
pnpm --filter @airecharge/web exec tsc --noEmit
```

`verify.yml` 在 push main / Pull Request 时执行前后端验证，不部署网站。原有镜像工作流仅在版本标签或手动触发时运行；服务器发布需要另行配置并明确触发。

镜像工作流默认使用 `/opt/airecharge`。已有 Compose 实例可通过 GitHub 仓库变量 `DEPLOY_DIR` 指向现有部署目录，复用原有环境配置和上传目录。

## Git 管理

业务代码、测试、字体许可和站点静态资源在本仓库提交。真实账号、密钥、数据库和运行数据保存在部署环境，不随代码上传。

建议后续需求从 `feature/功能名` 分支开发，经测试后合并到 `main`。提交信息使用 `feat(web):...`、`fix(api):...` 等格式。

## 开源来源

本项目沿用 MIT 授权的上游代码，基线提交 `217ed2e`。保留原项目 MIT 许可证，见 [LICENSE](LICENSE)。Inter 字体使用 SIL Open Font License，见 `apps/web/public/fonts/Inter-LICENSE.txt`。上游演示截图与赞助宣传素材不纳入二开仓库版本管理。
