# Orion Key PostgreSQL 到 MySQL 数据迁移

脚本从 PostgreSQL 的单个只读快照读取数据，写入预先建好结构的空 MySQL 8 库。所有插入在同一个 InnoDB 事务内执行。脚本核对各表行数、所有源字段的 SHA-256 校验值和外键关系后提交。源库多出的表必须为空，多出的字段必须全为 NULL，否则脚本会报出具体表或字段并回滚目标事务。

## 准备

1. 先在隔离环境演练。正式迁移前备份 PostgreSQL，并确认已有备份可以恢复。关闭源 API、计划任务与支付回调写入，把最终复制和校验安排在同一次停写窗口内。
2. 创建独立 MySQL 数据库，字符集用 `utf8mb4`。`utf8mb4_0900_bin` 可保持大小写和重音差异，避免采用不区分大小写的排序规则时出现唯一键冲突。复制账号应具备该库的数据写入、读取和元数据查看权限（包括检查触发器的权限）。源账号需能读取所选 PostgreSQL schema 的所有表和字段。
3. 用当前 API 在目标库创建表。配置 `APP_BOOTSTRAP_ENABLED=false` 和 `SPRING_SQL_INIT_MODE=never`，并用 `SPRING_JPA_HIBERNATE_DDL_AUTO=update` 在新库初始化结构。确认启动后立即关闭该实例。迁移只接受所有表均为空的 InnoDB 库，初始化时跳过 `data.sql` 和任何配置种子。含 SQL 外键环的结构也可以迁移，脚本在提交前逐项校验源和目标的外键。
4. 如果包含接近上传大小上限的历史发票附件，确认 MySQL 的 `max_allowed_packet` 为附件及其编码留有足够空间。检查目标字段大小和精度能容纳现有数据。迁移账号只在隔离的目标库使用。

## 执行

在仓库根目录用 Python 3.10 或更新版本执行以下命令。使用独立虚拟环境安装依赖。

```sh
python -m venv .local/mysql-migration-venv
. .local/mysql-migration-venv/bin/activate
python -m pip install -r ops/mysql-migration/requirements.txt
```

使用部署环境已有的凭据注入方法设置以下环境变量。PostgreSQL DSN 接受 libpq 格式。远程连接应走受保护的链路，例如数据库 TLS 或本地端口隧道。

| 环境变量 | 用途 |
| --- | --- |
| `ORION_MIGRATION_PG_DSN` | PostgreSQL 源连接 |
| `ORION_MIGRATION_MYSQL_USER` | MySQL 目标账号 |
| `ORION_MIGRATION_MYSQL_PASSWORD` | MySQL 目标密码 |
| `ORION_MIGRATION_MYSQL_HOST` | 默认 `127.0.0.1` |
| `ORION_MIGRATION_MYSQL_PORT` | 默认 `3306` |
| `ORION_MIGRATION_MYSQL_SSL_CA` | 使用 TLS 时指定 CA 文件，脚本同时验证证书及主机名 |

```sh
python ops/mysql-migration/migrate.py copy \
  --source-schema public \
  --target-database orion_migration \
  --confirm-empty-target orion_migration

python ops/mysql-migration/migrate.py verify \
  --source-schema public \
  --target-database orion_migration
```

在保持源、目标都停写的情况下运行独立校验。确认退出码为零，且输出已验证各表行数和外键后，再把 API 的连接指向目标库并启用正常启动流程。随后验证已有用户登录、订单查询、余额与流水、历史发票附件，以及保留原配置的支付回调。站点上传目录独立于数据库，切换应用宿主机时需保留对应存储。

复制失败会返回非零状态并回滚数据。若恰在提交时连接中断，先运行 `verify` 判断提交结果。MySQL 开始接受新订单或资金变更后，切回 PostgreSQL 前需要先处理两库之间的新增数据。

## 数据映射

- UUID 以带连字符的小写字符串写入 `CHAR(36)`。保留布尔值、金额精度和发票文件的原始字节。
- PostgreSQL `timestamp without time zone` 保持原有本地日期和时间，`timestamptz` 转为 UTC 后写入 MySQL。复制和校验都使用 UTC 的数据库会话。
- PostgreSQL 和 MySQL 用同一主键顺序比对每张表。目标库新增字段以其定义的默认值或 NULL 初始化，源字段必须完整通过校验。

## 本地验证

集成测试会在专用 PostgreSQL 和 MySQL 实例中创建并清理临时测试 schema 或库。指向一次性测试实例后运行。

```sh
python -B -m unittest discover -s ops/mysql-migration -v
```

测试使用 `ORION_TEST_PG_DSN`、`ORION_TEST_MYSQL_USER`、`ORION_TEST_MYSQL_PASSWORD`、`ORION_TEST_MYSQL_HOST` 和 `ORION_TEST_MYSQL_PORT`。MySQL 测试账号需要创建和删除 `orion_migrate_test_%` 名称范围内的数据库。
