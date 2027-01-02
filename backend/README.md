# Exam Backend

Spring Boot 3 单体后端为小程序、桌面正式考试和管理后台提供 [API](../docs/04-接口设计/)。运行环境采用 Java 17、PostgreSQL、Redis 及 Flyway。开发环境可用本地文件存储，部署环境可配置 MinIO。

## 本地 Web 直连

从仓库根目录运行 `./scripts/start-backend.sh`，同时启动管理后台（5173）、考试端（5174）和直连后端（8088）。脚本在 macOS 上可启动 Docker Desktop，等待本项目的 PostgreSQL（5433）和 Redis（6380）健康，再启动应用。服务只监听回环地址，使用默认本地文件存储。[健康检查](http://127.0.0.1:8088/api/v1/actuator/health)应返回 `{"status":"UP"}`。

使用 IDE 调试时，先在根目录运行 `docker compose up -d --wait postgres redis`，再给 `ExamSystemApplication` 设置环境变量 `SPRING_PROFILES_ACTIVE=local` 和启动参数 `--server.address=127.0.0.1`。IDE 和脚本共用 8088，选一种启动方式即可。

若看到 `Connection to localhost:5433 refused`，用 `docker compose ps` 检查本项目两个服务是否为 `healthy`。本机 5432 上的其他 PostgreSQL 实例不能替代本项目数据库。只启动依赖不会自动为 Maven 加载根目录的 `.env`。已有加密库须提供原来的 `EXAM_FIELD_KEY`。

## 本地双入口启动

在仓库根目录运行 `./scripts/start-backend.sh --mini`。如有 Web 直连实例，先在原后端终端按 Ctrl+C。脚本会同时启动两个 Web 前端、后端（8089）、本地模拟微信和临时网关。用 8088 检查服务健康，8087 限定小程序允许的路径。

两种模式均要求 Node.js 22.12+、npm、curl 和 lsof。缺少本地 Vite 时脚本自动执行 `npm ci`。前端端口固定，其他项目占用时会报错。按 Ctrl+C 只关闭本次新启动的应用及网关，保留复用的服务、PostgreSQL 和 Redis。

在另一个终端从仓库根目录运行 `./scripts/stop-backend.sh` 可[停止整个本地项目](../README.md#一键停止)，包括本项目复用的前后端、临时网关和存储容器。脚本保留数据卷和本地文件，可重复运行。

若后端由 Maven 单独启动，收到停止信号后，原终端可能显示退出码 `143`。可结合连接池关闭日志及停止脚本的执行结果确认停机情况。

### 手动启动

以下命令在仓库根目录的同一终端中执行，适用于 Docker Desktop 和全新的隔离开发库。已配置加密的数据库和对象存储须使用原密钥。示例只生成本次本地代理认证用的独立随机值。

```bash
export EXAM_GATEWAY_KEY="$(openssl rand -base64 32)"
docker compose --profile gateway up -d --wait
cd backend
SPRING_PROFILES_ACTIVE=local EXAM_WECHAT_MOCK_OPENID=true \
  mvn spring-boot:run '-Dspring-boot.run.arguments=--server.address=127.0.0.1 --server.port=8089 --server.forward-headers-strategy=native --server.tomcat.remoteip.internal-proxies=127[.]0[.]0[.]1'
```

| 地址 | 用途 |
| --- | --- |
| `http://127.0.0.1:8087/api/v1` | 模拟外网小程序。只转发允许的方法和路径 |
| `http://127.0.0.1:8088/api/v1` | 模拟企业内网。考试端和管理端各自登录 |
| `127.0.0.1:8089` | 网关后端。配置代理密钥后拒绝无认证的直接请求 |

两个入口由同一份 [Nginx 模板](../scripts/ops/exam-gateway.conf.template) 提供。Compose 的网关、数据库、Redis 和 MinIO 端口只映射到宿主机回环地址。密钥只提供给网关和后端。修改密钥后须同步重建网关并重启 API。Linux 宿主网络、端口调整、代理来源及 TLS 见[部署说明](../docs/07-部署运维/00-本地与生产部署.md)。

已启动依赖、没有启用网关时，也可在未设置 `EXAM_GATEWAY_KEY` 的独立终端中手动启动。直连只允许纯 `local` 或 `test` 配置下的回环地址，无法验证真实入口隔离。

```bash
cd backend
SPRING_PROFILES_ACTIVE=local mvn spring-boot:run '-Dspring-boot.run.arguments=--server.address=127.0.0.1'
```

## 本地账号与模拟身份

| 工号 | 初始密码 | 示例档案手机号 | 用途 |
| --- | --- | --- | --- |
| `ADMIN001` | `Admin@123` | `13800000001` | 管理员及故障处置人，首登须改密 |
| `EXAM001` | `Admin@123` | `13800000002` | 考试端或小程序员工 |

- 各端登录传入 `adminWeb`、`examWeb` 或 `miniProgram`，同一工号的令牌不能跨端复用。旧版未区分用途的令牌升级后须重新登录。
- 本地默认使用模拟短信，验证码为 `123456`。微信模拟默认关闭，`--mini` 和上面的双入口示例显式启用。开发者工具连接本机时使用 [mini-program/config.js](../mini-program/config.js) 的固定 `localWechatCode`。同一字符串模拟同一微信。调试真实微信时关闭模拟、清空该值并配置后端微信凭据，登录和绑定分别向 `wx.login` 获取新码。
- 小程序首次登录依次检查改密、绑定状态及当前微信身份。绑定和解绑的短信发送、验证都需要当前小程序令牌。详见[认证、会话与错误处理](../docs/04-接口设计/01-认证与会话.md)。

## 正式环境初始化

1. 在限制访问的环境中完成数据库迁移，核对受保护备份和密钥。向网关、API 和存储分别注入所需配置。代理、字段、文件和短信密钥必须独立，均使用 32 字节随机值的 Base64 编码。使用专用 Redis，避免带入开发会话。
2. 对新库，在开放入口前通过受控初始化操作给 `ADMIN001` 设置独立的临时密码，数据库只保存 BCrypt 散列，保留 `must_change_password=true`。通过管理端完成改密并维护真实档案电话。停用无需保留访问权的演示账号。已有库须先核对管理员和处置人资格，保留已安全初始化的凭据与原始档案。
3. 正式环境拒绝使用 `Admin@123`、`Admin@12345` 登录或设置新密码。Flyway V10 曾向空档案填入示例号码。系统仅屏蔽 `emp_admin` 与 `13800000001`、`emp_exam` 与 `13800000002` 各自匹配时的短信流程。更新档案请走管理端，确保加密字段与检索索引一致。
4. 使用真实微信配置，设 `EXAM_WECHAT_MOCK_OPENID=false`，短信选择 `EXAM_SMS_PROVIDER=aliyun` 或 `tencent`。正式配置混入测试模式、使用模拟通道或代理密钥不合规时，后端拒绝启动。真实通道配置不完整时相应操作返回 503。
5. 确认网络只允许可信网关访问 API，分别验证小程序入口和内网入口。仅在企业内网部署两套 Web 页面。发版与回退步骤、真实通道和跨节点检查见[部署与运维文档](../docs/07-部署运维/)。

### 短信通道

- [阿里云 SendSms](https://help.aliyun.com/zh/sms/developer-reference/api-dysmsapi-2017-05-25-sendsms) 要求成功 HTTP 响应且 `Code=OK`。
- [腾讯云 SendSms](https://cloud.tencent.com/document/product/382/55981) 的地域参数 `EXAM_SMS_TENCENT_REGION` 默认为 `ap-guangzhou`。每次请求一个手机号，响应须无 `Response.Error` 且唯一状态项的 `Code=Ok`。
- 可在上述任一适配器下配置 `EXAM_SMS_WEBHOOK_URL` 统一投递。接收端须使用 HTTPS，接收 `phone`、`purpose`、`code`，以 HTTP 2xx 及 JSON `{"success":true}` 确认受理。投递失败不回退到其他通道。

通道受理后才签发验证码。真实到达情况需经授权的手机号及通道回执另行核实。禁止将号码原文、验证码、令牌或完整通道响应写入日志。

## 针对性验证

在 `backend/` 下按改动选择现有用例。以下命令使用 H2、内存会话和模拟回执，不会请求真实短信通道。

```bash
mvn -Dtest=AuthIntegrationTest,SecurityIntegrationTest,OrganizationIntegrationTest,PracticeMockIntegrationTest,SmsReceiptTest test
```

## 代码位置

- `security/` 与 `modules/auth/` 负责入口、会话、改密、微信和短信。
- `modules/organization/`、`modules/question/`、`modules/importjob/` 负责人员、题库和导入。
- `modules/practice/`、`modules/mock/`、`modules/learning/` 负责练习、模拟、学习报告和统计。
- `modules/exam/`、`modules/scoring/`、`modules/reminder/` 与 `modules/report/` 负责考试、评分、提醒和报表。
- `modules/outage/`、`modules/audit/` 和 `modules/retention/` 负责故障、审计和保留策略。

以上 Java 包均位于 `src/main/java/com/examsystem/`。[迁移脚本](./src/main/resources/db/migration/)和[数据库设计](../docs/05-数据库设计/)分别记录实际升级步骤与表结构。

## 后端开发约定

项目沿用 Java 17 和 Spring Boot 模块化单体。代码审查参考[阿里巴巴 Java 开发手册](https://github.com/alibaba/p3c)、[Spring Boot 代码组织](https://docs.spring.io/spring-boot/3.3/reference/using/structuring-your-code.html)和 [Spring 声明式事务](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html)。以下是本项目采用的具体约定。

| 修改内容 | 实现位置与审查重点 |
| --- | --- |
| HTTP 接口 | 控制器负责映射、参数校验和返回值。复用 `ApiResponse`、`MetaFactory` 和全局异常处理器。固定字段用 `dto/` 中的请求或响应类型。校对路由、权限、状态码、错误码、文件名和字段是否出现。 |
| 业务规则 | 按业务动作拆分服务，使用构造器注入。单一实现直接使用具体类。跨模块优先调用明确的业务方法或批量查询，避免把整个服务传入公共工具。 |
| 数据访问 | 实体放在 `entity/`，查询与锁交给仓储。复杂查询可用专用读写类。已分配主键的大批新记录可用 `EntityManager.persist`，避免对每行先查后写。题目版本一次批量读取。 |
| 命名与布局 | 四空格缩进、显式导入。类名用大驼峰，方法及变量用小驼峰，常量用大写下划线。只在有调用需求时扩大可见性。注释解释锁顺序、兼容和回滚约束。 |
| 异常和日志 | 预期拒绝用 `BusinessException` 和 `ErrorCode`。保留 403、409、410、422 的区别。用请求标识和业务对象编号定位问题，审计详情统一脱敏。禁止输出密码、验证码、令牌、完整手机号及答案正文。 |
| 入口与配置 | `AuthenticationPolicy` 校验入口，`TokenAuthenticationFilter` 区分会话用途，服务再校验角色与归属。密钥经运行环境提供。沿用原端口、配置覆盖方式和 Flyway 迁移链。 |

### 兼容例外

- 考试向导局部更新、冻结快照、逐题披露和审计详情有动态字段。保留映射，在对应模块集中解析。旧字段缺失、显式 `null` 和 `false` 含义不同。例如员工复盘依赖明确的 `canStartNewAttempt=false`。
- 对已有的字符串映射请求，改用 DTO 时要保留反序列化边界。可参考 `CancelExamRequest`。数据库中的状态原值保持不变，例如正式考试的 `inProgress` 和模拟考试的 `in_progress` 分开定义。
- 静态入口与项目脚本都依赖既有路由。两份 OpenAPI、实际映射和三个客户端一起核对，保留 `POST /admin/outage-events` 兼容入口。

### 事务与并发

| 场景 | 必须保持的行为 |
| --- | --- |
| 发布 | `ExamPublicationService` 锁定考试和组织，重新校验预检标识。`ExamSnapshotWriter` 在同一事务保存版本、候选题和名单。 |
| 开卷 | `AttemptController` 在事务外获取 8 个公平并发名额之一。`ExamOpeningService` 先锁定员工名单行，再检查幂等键与在途卷。新卷写入先刷新，再写共享审计。 |
| 保存和交卷 | `ExamAttemptService` 使用同一答卷锁。同版本同答案返回原确认，冲突返回 409。定时交卷经 Spring 代理逐卷开启独立事务。评分异常回滚后由 `ExamAttentionService` 单独记账。 |
| 复盘与导出 | 首次披露要写入时间和审计，保留写事务。导出任务提交后才启动异步生成，下载时重新核对取消和锁定状态。 |
| 导入 | 员工确认绑定原文件与预览标识。导题的 `StalePreview` 允许保存需重新校验的状态，其他写入异常须整批回滚。 |
| 健康探测 | `CoreFlowCheck` 在 5 秒事务内走真实开卷、保存、交卷调用，最终整体回滚并收回临时会话。勿在这些调用中另开独立提交事务。 |

修改这些路径时优先选用既有回归用例。最近的[后端重构验收](../docs/06-测试验收/后端重构验收.md)记录了命令、旧数据复测、并发样本和回退方法。
