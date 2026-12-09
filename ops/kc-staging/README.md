# 商城与 KC 的 MySQL 8.4 隔离部署

## 启动

在 KC-Middleware 的 **Verify the Orion and KC container stack** 工作流指定公开商城仓库的完整提交 SHA。流水线用 MySQL 8.4 和实际商城、KC 容器运行浏览器验收，然后发布 `orion-kc-staging-images`。包内包含两个仓库的提交 SHA、五个 Linux/amd64 镜像及镜像 ID、部署脚本和 SHA-256 清单。

把通过验收的 artifact 解压到固定的空目录，例如 `/opt/orion-kc-mysql`。服务器需要 x86_64 Linux、Docker Compose v2、Bash、OpenSSL、curl 和 flock。在解压目录运行：

```bash
sudo bash ops/deploy.sh
```

脚本先校验包和镜像 ID，按需载入镜像，再启动独立 Compose 项目 `orion-kc-mysql`。它检查 MySQL 应用账号可执行查询、KC 容器健康以及商城首页和分类 API 可访问。默认入口为 `http://127.0.0.1:13919/`，通过 SSH 隧道访问。需要不同的回环端口时，从首次部署起使用 `sudo env STAGING_PORT=13920 bash ops/deploy.sh`。浏览器实际 origin 与默认回环地址不一致时，同一条命令可显式设置 `STAGING_ORIGIN`。

数据库、上传和 KC 账本各有独立数据卷。网关是唯一发布宿主机端口的服务。商城 API 和 KC 共用一个容器网络命名空间，API 通过 `127.0.0.1:3090` 访问 KC。外部零售支付、邮件和自动充值需要另行配置。默认关闭模拟支付，容器验收工作流显式启用后，使用独立的测试商品和一次性测试买家。

## 重跑与恢复

首次启动在 `ops/secrets/` 生成数据库口令、JWT 密钥、商城和测试履约方签名密钥及账本记录密钥。脚本按容器实际用户设置挂载权限。重复执行同一条部署命令时使用原密钥和数据卷。升级时用新包更新原目录的发布文件，保留 `ops/secrets/`。数据库卷已存在时必须同时保留原口令。

在部署主机用 `sudo docker ps --filter label=com.docker.compose.project=orion-kc-mysql` 查看容器。发布文件、三个卷和密钥目录应一并备份。隔离实例关闭二进制日志，数据库恢复使用单独提供的备份。

## 浏览器验收

CI 从空数据库启动，生成两名买家的随机密码和 BCrypt 哈希，并通过 MySQL 写入独立的 CDK 测试商品和五张签发给该商城的卡密。浏览器完成单份及双份模拟支付、发码、兑换和查单。签名测试履约方只访问回环代理，OrbitCard 使用独立签名校验的 HTTP 模拟端，覆盖首次受理后的断线及同一幂等键恢复。

手动复测从商城根目录执行 `node --test apps/web/tests/browser/kc-live.cjs`。根据测试脚本设置商城和 KC 回环地址、两名测试买家、商品 UUID、商城订单邮箱及履约签名身份。商城使用隔离环境的模拟支付，卡台及订阅结果由测试进程内的 HTTP 服务提供。商城和 KC 使用实际接口、签名、库存和账本。用 `KC_TEST_QUANTITY=1` 验证单份成功，默认双份验证同单一份成功、一份失败。两种场景都验证重复兑换、其他买家访问隔离，以及卡已开出但订阅仍处理时保持待履约。真实付款、开卡、线上账号授权和权益到账需要另行验收。

新建隔离环境时，商城的 KC 身份默认需要账号授权。测试履约方先报告授权过期，浏览器读取原单的过期状态，随后测试履约方提交新的有效授权结果。KC 在授权通过前不放行任务或接受开通确认。复用旧隔离环境时，需要在 `ops/secrets/kc/principals.json` 的商城身份里配置 `requireAccountAuthorization: true` 并重启隔离 KC。签名授权结果由测试服务提供，商城和 KC 均不接收客户的原始 Session。
