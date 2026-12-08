# 商城与 KC 隔离实例

联调 Compose 项目使用独立卷，网关只发布到宿主机回环接口。用 SSH 转发进入，不使用原商城的发布目录。使用审核过的镜像摘要设置 STAGING_WEB_IMAGE、STAGING_API_IMAGE、STAGING_KC_IMAGE、STAGING_POSTGRES_IMAGE 和 STAGING_NGINX_IMAGE。PostgreSQL 使用 17 系列镜像，Web 构建时设置 NEXT_PUBLIC_KC_REDEMPTION_ENABLED=true。上游 KC 镜像来自 ShadowdeathF/KC-PAY-GPT 的当前 Dockerfile。

节点部署前准备 secrets/api.env、secrets/orion-signing-private.pem、secrets/postgres-password 和 secrets/kc/。API env 应设置 DB_PASSWORD、JWT_SECRET、KC_MERCHANT_ID、KC_SIGNING_KEY_ID 和精确的 CORS_ALLOWED_ORIGINS，必要时设置 RATE_LIMIT_TRUSTED_PROXIES。数据库密码与 postgres-password 内容一致。KC principals.json 的公钥路径使用 /run/kc-config/ 下的容器路径。生产卡台配置保存在单独的运维目录。按各镜像的运行用户分配最小读取权限，KC 镜像使用 UID 1000。验证 SSH 隧道浏览器实际访问的 origin 后再启动测试。

运行 `docker compose config --quiet` 检查配置，接着执行 `docker compose up -d`。用网关的 `/api/categories` 检查 API，并用 `docker compose ps` 核对 KC 的健康状态。API 和 KC 共用网络命名空间，替换 API 镜像时一起重建这两个服务。浏览器所在机器也需要把宿主机 3090 的联调端口留给本地签名回执验证。该端口只在 API 的容器命名空间内监听，可在容器内运行签名回执步骤，或通过已授权的管理通道做回环转发。

准备互相独立的测试买家、使用普通 CDK 交付的测试商品和至少两张发给同一商城的 KC 卡密。测试需要空闲的测试履约队列，并产生一笔模拟支付订单。两名买家从同一浏览器节点执行时，流量集中在同一 IP。联调实例可将 `rate_limit_per_second` 单独设置至 100 后启动 API。现网限流按实际网关及流量策略设置。

从商城仓库根目录执行 `node --test apps/web/tests/browser/kc-live.cjs`。设置 `WEB_TEST_URL` 和 `KC_TEST_URL` 指向本机回环或回环隧道，设置 `KC_TEST_CRYPTO_MODULE` 指向 KC 仓库的 `src/crypto.cjs`。测试履约方通过 `KC_TEST_FULFILLER_KEY`、`KC_TEST_FULFILLER_ID`、`KC_TEST_FULFILLER_KID` 配置。买家、第二名买家、商品和邮箱使用脚本顶部检查的 `KC_TEST_BUYER`、`KC_TEST_BUYER_PASSWORD`、`KC_TEST_OTHER_BUYER`、`KC_TEST_OTHER_PASSWORD`、`KC_TEST_PRODUCT_ID`、`KC_TEST_EMAIL`。从秘密存储向进程注入测试凭据。已有 Chrome 时可用 `CHROME_PATH` 指定程序，独立安装 Playwright 时可用 `PLAYWRIGHT_PATH` 指定模块。

已用 Windows 的 Next.js 生产构建、Spring Boot 发布包、独立 PostgreSQL 17 和真实 KC 进程执行该用例。设置 `KC_TEST_QUANTITY=1` 可核验单份订单，默认值 `2` 核验双份订单，两种均通过。测试不拦截商城 API，模拟支付经商城后端入账，测试履约方走 KC 的正式签名接口，回执保存在中台账本。真实付款和线上账号授权另行验收。停止时使用 `docker compose stop` 保留测试数据，备份后才清理测试卷。

设置 `KC_TEST_CARD_PLATFORM=orbitcard` 会让该用例在回传权益前执行真实 KC 卡台适配代码。模拟卡台使用本机 HTTP 接口独立校验 OrbitCard 签名，并在首次受理后断开响应。测试要求每份兑换绑定一次开卡，使用同一个幂等键找回原结果之后才回传模拟权益。该用例需要 KC 仓库的卡台写操作模块。浏览器、商城、KC 和数据库仍使用实际进程。测试请求只发给本机模拟卡台。
