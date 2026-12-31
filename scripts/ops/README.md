# 备份、恢复与监控

## 入口与告警

按[部署说明](../../docs/07-部署运维/00-本地与生产部署.md)配置网关和后端使用同一独立入口密钥。两个入口按监听端口区分，禁止转发客户端提供的入口标识。只从内网采集 `/api/v1/actuator/prometheus`，使用管理员会话。关注 `exam_core_unavailable`、`exam_core_requests_total`、`exam_core_probes_total` 和采集目标存活状态。另用外部监测核对实际入口和 15 秒告警时限。

## 加密备份

要求 OpenSSL 3 的 CMS AES-256-GCM、PostgreSQL 客户端或 Docker Compose。备份机只放接收方的公开证书，恢复私钥、应用密钥与业务数据分开保管。使用受信任且受访问控制的备份源，滚动保留至少 90 天，每季度恢复到空库核对。脚本不会自动删除旧备份。

```bash
export EXAM_BACKUP_CERT=/secure/recipient.pem
export BACKUP_DIR=/protected/backups
export EXAM_OBJECT_ROOT=/protected/exam-objects
export PGHOST=127.0.0.1 PGPORT=5433 PGUSER=exam PGDATABASE=exam_system
scripts/ops/backup.sh
```

脚本输出 UTC 时间目录。数据库为 `database.cms`。对象备份只纳入逻辑目录 `imports/` 和 `exports/`，有对象时生成 `objects.cms`。不复制 Redis 会话、`credentials/` 或 MinIO 的底层数据卷。使用 MinIO 时应提供相同目录结构的只读逻辑副本，或使用已排除凭据的独立加密备份。省略 `EXAM_OBJECT_ROOT` 只备份 PostgreSQL。备份时协调文件写入和清理以获得一致的副本。

## 恢复演练

使用新的空数据库、新对象目录及空的 Redis 会话库。设置 `PGHOST` 时使用本机 PostgreSQL 客户端，否则在仓库 Compose 的 postgres 服务内执行。使用 PostgreSQL 的标准凭据机制。下面假设数据库已由运维人员创建。

```bash
export PGDATABASE=exam_recovery
export EXAM_RESTORE_KEY=/offline/recipient.key
export EXAM_RESTORE_OBJECTS=/protected/recovery/new-objects
scripts/ops/restore.sh /protected/backups/已核对的时间目录
```

恢复脚本先校验密文，拒绝覆盖已有业务表，数据库在单个事务中恢复。启动恢复实例时指向新库和新对象目录，提供原来的字段与对象密钥，仅首次设置脚本返回的 `EXAM_RESTORE_ID`。应用校验审计链并追加 `data.restore`。恢复失败在运维端保留退出码和日志，不能指望离线数据库写入失败审计。不得将离线私钥交给业务服务。

## 生产窗口检查单

- [ ] 验证备份、密钥隔离、对象目录白名单、至少 90 天保留和上次季度演练记录。
- [ ] 在空库演练，复核同一场考试重登、原卷、确认答案版本、保存、交卷、成绩及恢复审计。
- [ ] DR-01 单独验证同步持久化，在四个确认点切换主节点，逐笔比对事务、快照、答案、结果和日志。周期备份不能证明 RPO 为零。
- [ ] DR-02 从首次告警和最早影响中较早者开始计时，至登录、续答、保存与交卷全部恢复为止。
- [ ] 核对生产 HTTPS、MinIO、短信、微信、CORS 及内网认证监控。独立压测机完成 PERF 后按[生产检查单](../../docs/07-部署运维/01-生产非功能关门检查单.md)执行切换。
- [ ] 切换前保留旧库、旧对象和旧版本的回退路径。切换后先比对确认点和新增写入，再决定回退，禁止用旧备份直接覆盖在线库。

## 分钟可用性

运行 `python3 scripts/ops/availability.py --demo` 查看模拟月报，`--demo-input` 查看输入样例，`--scenario 文件路径` 复核其他月份。输入采用已核对的中断、维护公告及考试开放和收尾区间。真实监控需另接入核心流程探针、请求结果和告警值班。
