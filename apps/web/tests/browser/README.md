# 商城浏览器验收

`commerce.cjs` 使用桌面 Chromium（1440 × 960）和移动 Chromium（390 × 844，触摸与 Android 用户代理）执行相同流程。启动本地 Next.js 服务，在已安装 Playwright 的 Node 环境下，从仓库根目录执行：

```powershell
$env:WEB_TEST_URL = 'http://127.0.0.1:3100'
node --test apps/web/tests/browser/commerce.cjs
```

如果 Playwright 位于独立工具目录，将 `PLAYWRIGHT_PATH` 设为该目录的 `node_modules/playwright`；如使用系统浏览器，将 `CHROME_PATH` 设为 Chrome 或 Chromium 可执行文件。验收使用 Playwright 1.62.1。启用 `UI_TEST_TRACE=1` 可以查看页面访问顺序。可用 `node --test --test-name-pattern=390 apps/web/tests/browser/commerce.cjs` 单独复跑移动端。

浏览器中的 API 请求由 `commerce-fixture.cjs` 拦截，测试账号、账单、订单、PDF 和供应商返回值均为合成数据。每个用例独立创建浏览器和数据。本地开发服务启动示例：

```powershell
pnpm --filter @airecharge/web exec next dev --hostname 127.0.0.1 --port 3100
```

验收覆盖用户登录、余额与资金明细、充值报价和模拟付款、外部支付与余额结账、支付成功和订单交付入口、模拟授权与进度、常用发票抬头和开票申请、财务审核与 PDF 上传下载、申请导出、后台钱包调整与配置、支付对账、任务日志、供应商连通检查、库存核对和采购成本页面。脚本在操作后核对表单请求、页面结果或下载内容，并检查关键页面的横向溢出及浏览器运行时错误。后端鉴权、数据库事务、支付确认和邮件交付由 Java 集成测试覆盖。
