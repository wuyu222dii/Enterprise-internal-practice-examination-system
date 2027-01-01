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
- `modules/practice/`、`modules/mock/`、`modules/exam/`、`modules/scoring/` 与 `modules/report/` 负责学习、考试、评分和报表。
- `modules/outage/`、`modules/audit/` 和 `modules/retention/` 负责故障、审计和保留策略。

以上 Java 包均位于 `src/main/java/com/examsystem/`。[迁移脚本](./src/main/resources/db/migration/)和[数据库设计](../docs/05-数据库设计/)分别记录实际升级步骤与表结构。
