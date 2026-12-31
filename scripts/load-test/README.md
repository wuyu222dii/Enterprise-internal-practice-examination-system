# 容量压测（PERF-01~04）

脚本默认按 **500 人** 规模设计，必须在**独立压测机**上跑满，禁止用本机抽样数字作为验收。

## 样本口径

仅在一次性隔离环境运行。直接写库脚本需要显式 `local` 且尚未启用字段加密的测试库。脚本会重建样本并重置演示管理员，禁止对共享库或在用系统运行。需要加密环境数据时，通过应用接口准备数据，或在空白隔离库填入合成样本后启动首次加密迁移。

容量样本为 5 个题库各 10,000 道，每题一个最新可选版本。50 个互斥分类各抽 2 题。导出样本包含 20,000 次尝试，每次 100 条答题统计明细。另建一场全新的考试跑导出，避免与开卷和到期数据混用。

## 前置

- PostgreSQL :5433、API :8088、造数见 `seed-capacity.sql`
- 安装 [k6](https://k6.io/)
- 先看连接池（`hikari.maximum-pool-size=60`）与考试端保存 debounce（600ms）是否把保存尾延迟压回 1s

```bash
docker exec -i exam_system-postgres-1 psql -U exam -d exam_system < scripts/load-test/seed-capacity.sql
EXAM_ID=$(scripts/load-test/setup-capacity-exam.sh | tail -1)

# 压测机一次性跑满 PERF-01~03（默认 VUS=500 DURATION=30m）
EXAM_ID=$EXAM_ID scripts/load-test/run-full-perf.sh

# PERF-01 500 VU × 30min
EXAM_ID=$EXAM_ID k6 run scripts/load-test/perf01-sustained.js

# PERF-02 500 开卷 + 500 交卷
EXAM_ID=$EXAM_ID PHASE=open k6 run scripts/load-test/perf02-burst.js
EXAM_ID=$EXAM_ID PHASE=submit k6 run scripts/load-test/perf02-burst.js

# PERF-03 500 同秒到期
EXAM_ID=$EXAM_ID k6 run scripts/load-test/perf03-expiry.js
```

结果写入 [docs/06-测试验收/验收追踪.md](../../docs/06-测试验收/验收追踪.md) 的 P50/P95/P99 与失败明细。

## 同一时刻登录复测

复用 `login-smoke.js`。只需要隔离库已准备好 CAP00001 至 CAP00500，无需创建考试。按[部署说明](../../docs/07-部署运维/00-本地与生产部署.md#500-人同时登录)启动网关。在仓库根目录执行以下命令，冷启动复核应在重启应用后、其他登录前执行。

```bash
network=$(docker inspect -f '{{range $k,$v := .NetworkSettings.Networks}}{{$k}}{{end}}' \
  "$(docker compose --profile gateway ps -q gateway)")
run_id=login$(date +%s)
docker run --rm -i --network "$network" -e K6_NO_USAGE_REPORT=true \
  -e BASE_URL=http://gateway:8080/api/v1 -e LOGIN_BURST=1 -e RUN_ID="$run_id" \
  grafana/k6:1.2.3 run -q --summary-trend-stats='min,med,p(95),p(99),max,count' - \
  < scripts/load-test/login-smoke.js
```

500 人各登录一次，不错峰、不重试、不跟随重定向。要求 `login_launch_ms` 最大值小于 1 秒，`verified_users` 恰好 500，HTTP 失败为零。每人核对登录响应和令牌查回的工号。`login_elapsed_ms` 包含建连和排队时间。按 `request_id` 前缀 `$run_id-` 查询 `audit_logs`，应有 500 条成功的 `auth.login` 和 500 个不同员工。若使用自定义测试密码，通过环境变量 `CAPACITY_PASSWORD` 传入容器。

需要复现登录后立即开卷、每 20 秒保存的 100 秒短测时，沿用上面的网络与隔离库。每次使用新场次，单独统计会话建立失败和保存延迟。此脚本会在会话失败后重试，首登结论以上面的单次请求和登录审计为准。

```bash
EXAM_ID=$(BASE_URL=http://127.0.0.1:8088/api/v1 bash scripts/load-test/setup-capacity-exam.sh)
docker run --rm --network "$network" -v "$PWD/scripts/load-test:/load:ro" \
  -e K6_NO_USAGE_REPORT=true -e BASE_URL=http://gateway:8080/api/v1 \
  -e EXAM_ID="$EXAM_ID" -e VUS=500 -e DURATION=100s grafana/k6:1.2.3 \
  run -q --summary-trend-stats='min,med,p(95),p(99),max,count' /load/perf01-sustained.js
```

短测要同时保留以下数据，避免开卷时的慢请求被后续保存掩盖。

- `login_launch_ms` 记录首轮登录的发起时间，检查 500 人是否在同一秒内发起。网关排队时间计入登录，不给客户端加错峰等待。
- `first_answer_save_duration` 只统计开卷后立即发起的首轮保存，应有 500 条。`answer_save_duration` 统计全程保存，包含首轮。两者均为 k6 的 PUT 请求耗时，未覆盖浏览器的输入防抖和界面更新。
- `session_setup_failures`、`answer_save_failures` 和 `http_req_failed` 应分别核对。每次成功需确认题目 ID、答案版本和保存状态，再用新场次核对 500 份试卷、已确认答案及审计。401 与 409 等非成功响应要单列。

正式复核时在独立压测机将 `BASE_URL` 指向用户实际访问的 HTTPS 入口。未设置 `LOGIN_BURST=1` 时登录脚本沿用原有的 10 人管理员冒烟模式。
