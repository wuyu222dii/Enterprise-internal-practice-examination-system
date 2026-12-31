# 考试容量与并发验证

正式验收用独立压测机，经企业内网 HTTPS 入口访问隔离环境。脚本复用 k6，完整执行使用 Bash 3.2 及以上、psql 15 及以上、curl、jq、Python 3 和 k6。所有命令从仓库根目录执行。将接口、浏览器与数据库证据分别记入[验收追踪](../../docs/06-测试验收/验收追踪.md)。

## 准备隔离数据

用新建的专用 PostgreSQL 库、Redis、文件目录和测试密钥。禁止连接生产或共享环境。设置指向该库的 `PGHOST`、`PGPORT`、`PGUSER`、`PGDATABASE`，通过本机受保护的 PostgreSQL 凭据文件连接。确认该库和 `BASE_URL` 对应同一个隔离实例。

首次用 `local` 启动迁移至 V16，暂不启用字段加密。造数会新增 5,000 个合成员工、专用管理员 `CAPADMIN`、5 个各含 10,000 题的题库。脚本不清空数据，不修改演示管理员。仅接受刚迁移的样本库，重复执行会拒绝。

**测试口令。** 非本地配置拒绝演示口令。正式性能复核前，在隔离会话内生成两份临时口令和对应的 bcrypt 散列。示例使用 `openssl` 和 `htpasswd`，也可通过受保护的测试配置注入相同变量。仅限本地开发短测时，可省去这段并使用默认演示样本。

```bash
set -euo pipefail
export BASE_URL=http://127.0.0.1:8088/api/v1
CAPACITY_PASSWORD="T9!$(openssl rand -hex 16)"
ADMIN_PASSWORD="Z8!$(openssl rand -hex 16)"
CAPACITY_PASSWORD_HASH=$(printf '%s\n' "$CAPACITY_PASSWORD" | htpasswd -iBnC 10 load | cut -d: -f2)
ADMIN_PASSWORD_HASH=$(printf '%s\n' "$ADMIN_PASSWORD" | htpasswd -iBnC 10 load | cut -d: -f2)
export CAPACITY_PASSWORD ADMIN_PASSWORD CAPACITY_PASSWORD_HASH ADMIN_PASSWORD_HASH
```

在字段加密首次启用前执行下列命令，保留专用导出场次编号。短测只需要第一条命令。若还要在同一隔离环境复核导出，须提前填好独立场次。

```bash
psql -X -v isolated=1 -f scripts/load-test/seed-capacity.sql
EXPORT_EXAM_ID=$(scripts/load-test/setup-capacity-exam.sh)
psql -X -v isolated=1 -v exam_id="$EXPORT_EXAM_ID" -f scripts/load-test/seed-capacity-attempts.sql
unset CAPACITY_PASSWORD_HASH ADMIN_PASSWORD_HASH
```

导出样本有 2,000 人，每人 10 次成绩，每次含 100 条逐题统计，前 9 次均未通过，第 10 次通过。该专用样本仅用于统计和导出，不生成可作答试卷。已有旧版合成分数样本的环境可显式设 `LEGACY_EXPORT_FIXTURE=1`，沿用旧分布核对。

随后按[部署说明](../../docs/07-部署运维/00-本地与生产部署.md)用独立密钥启用字段加密，完成首次迁移。已加密的库不得直接写合成答案或成绩。缺少样本时通过应用接口准备，或另建全新的隔离库。测试账号、测试密钥和合成数据只用于这套隔离环境。

## 一次运行 PERF-01 到 PERF-04 和 CAP-01

切换到隔离内网入口，使用同一份环境变量。运行账号需要读取测试表以及调整专用到期场次 `exam_attempts.expires_at` 的权限。完整命令会核对导出样本、字段加密状态和题库数量，再通过管理端接口新建三个独立场次。只有集中开卷与交卷使用同一批试卷。脚本在发现数据缺失、接口异常、样本不足或指标超限时以非零状态退出。

```bash
export BASE_URL=https://exam-internal.example.test/api/v1
ISOLATED_LOAD_TEST=1 EXPORT_EXAM_ID="$EXPORT_EXAM_ID" scripts/load-test/run-full-perf.sh
```

| 项目 | 采样及核对 |
| --- | --- |
| PERF-01 | 500 个工号各首登一次，1 秒内发起。每人首次开卷立即保存，此后每 20 秒保存，每 10 秒读回状态和全部确认版本。登录排队与开卷预留 60 秒，要求全员在共同窗口前就绪，继而共同作答至少 30 分钟。 |
| PERF-02 | 在 60 秒内取得 500 份新卷。统一填好每卷 100 条确认答案，再在单独的 60 秒窗口内交卷。两个窗口内均在前 55 秒发起请求，保留 5 秒完成。新开卷与交卷接口 P95 各 ≤ 3 秒。 |
| PERF-03 | 每人先确认第 1 题。只为本轮新场次设置同一个未来到期秒。到期后立刻尝试修改，要求 409 和观察窗状态，读回原版本。按数据库时间核查 20 秒观察窗、60 秒内唯一提交、原答案得分、唯一结果和对应审计。 |
| PERF-04 | 独立场次导出完成 ≤ 5 分钟。统计生成和下载耗时，另用 Python 标准库重新下载到内存，检查官方成绩汇总 2,000 行、全部尝试明细 20,000 行、每人最高分、正确题数、错误题数和未答题数。 |
| CAP-01 | 保存应考范围到预检返回 2,000 人预览 ≤ 10 秒，预检到发布完成 ≤ 30 秒。按 50 条规则、50,000 个冻结候选核对每卷 100 题的唯一性、顺序、配额和分值。对同一导出场次取 20 次成绩统计，P95 ≤ 3 秒，核对人数、平均分和最高最低分。 |

`VUS` 和 `DURATION` 可用于缩小演练规模，缺少 500 人或 30 分钟的结果只能作抽样。受控业务拒绝单列，网络失败、超时、服务端错误与未知失败计入 `service_failures`，要求 ≤ 0.1%。到期场景的预期 409 会影响 k6 默认 HTTP 失败率。任何未确认、过期登录或冲突都不会计入确认保存次数。保留各场次编号、请求标识、样本数、P50、P95、P99、最大值和失败明细。

**另测浏览器。** 接口样本不含输入防抖和渲染。按需求 §17.2 在相同负载下用受支持浏览器核对首次冷缓存进入至可操作 P95 ≤ 2 秒，修改至页面确认同一题最新版本 P95 ≤ 1 秒。考试页用 `performance.getEntriesByName("exam.answer.confirmed")` 读取当前页面样本。每条 `duration` 是本次修改至确认界面更新的毫秒数，`detail.first` 标记首条，`waitMs`、`requestMs`、`renderMs` 分别包含防抖等待、接口往返和页面更新。另对照同一时段服务端请求指标。未成功确认的请求须单列。页面证据和正式环境记录齐全后才能判断 PERF-01。

## 同一时刻登录复测

沿用内网网关和隔离环境。若仅复核 500 人同时登录，重启应用后执行下列命令。每人只发一次，核对登录和会话工号、500 次成功审计，`login_launch_ms` 最大值应小于 1 秒，`verified_users` 应为 500。未设 `LOGIN_BURST=1` 时仍为旧的 10 人管理员检查，账号可用 `ADMIN_NO` 指定。

```bash
LOGIN_BURST=1 RUN_ID="login$(date +%s)" k6 run -q scripts/load-test/login-smoke.js
```

如需直接复现登录、开卷、保存，使用全新场次。冷启动复核应在创建场次后重新启动应用再发起 k6。按需要另开终端进行重启，保留当前终端中的变量。

```bash
EXAM_ID=$(scripts/load-test/setup-capacity-exam.sh)
RUN_ID="save$(date +%s)"
EXAM_ID="$EXAM_ID" RUN_ID="$RUN_ID" VUS=500 DURATION=100s k6 run -q \
  --summary-trend-stats='min,med,p(95),p(99),max,count' scripts/load-test/perf01-sustained.js
psql -X -v exam_id="$EXAM_ID" -v employees=500 -v scenario=sustained -v run_id="$RUN_ID" \
  -f scripts/load-test/verify-capacity.sql
```

这次短测从每个人取卷后计时 100 秒，登录排队和开卷时间另计。每人 5 次保存、10 次读回，`first_answers_confirmed` 应为 500，`answers_confirmed` 应为 2,500，`verified_employees` 应为 500。首轮和全程接口 P95 分别查看 `first_answer_save_duration` 与 `answer_save_duration`。k6 的全程值包含首轮。SQL 核对 `RUN_ID-CAP00001` 等首登审计、每人一份在途试卷、冻结题池及已确认记录。切勿将同机数据写成正式验收结果。

若使用 Docker 运行 k6，请将 `scripts/load-test` 只读挂到容器，设置内网网关网络、`BASE_URL`、`RUN_ID`、`EXAM_ID`、`VUS`、`DURATION` 和对应测试口令。复核完成后清理当前终端中的临时口令，按隔离环境责任人的安排处理专用样本库。
