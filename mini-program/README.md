# 考试系统 — 员工小程序

对应 PRD MP-01 ~ MP-12，视觉对齐 Figma「01 员工小程序」。

## 信息架构

底部四 Tab（顺序固定）：**练习 / 模拟 / 考试 / 我的**。

| 路径 | 页面 | 说明 |
| --- | --- | --- |
| `pages/login/login` | M-01 | 工号登录、短信找回密码 |
| `pages/home/home` | M-05 | 练习 Tab：继续会话、题库、四种练习入口 |
| `pages/mock/mock` | M-08 | 模拟 Tab |
| `pages/exam-tasks/exam-tasks` | M-11 | 考试 Tab（仅任务查看，不开卷） |
| `pages/account/account` | M-我的 | 我的 Tab：记录、错题、改密、绑定/解绑 |
| `pages/practice/practice` | M-06 | 专项练习配置（非 Tab） |
| `pages/wrong-book/wrong-book` | M-15 | 错题本 |
| `pages/records/records` | M-14 | 学习记录 |

## 前置条件

- 后端 API 运行于 `http://localhost:8088/api/v1`
- 微信开发者工具（稳定版）
- 演示工号 `ADMIN001` / `Admin@123`（首登须改密）；档案手机种子为 `13800000001`。考试端演示工号 `EXAM001`，档案手机 `13800000002`。

## 本地开发步骤

1. 在隔离的本地环境模拟微信身份时，执行 `cd backend && SPRING_PROFILES_ACTIVE=local EXAM_WECHAT_MOCK_OPENID=true mvn spring-boot:run`（端口 8088）。后端默认关闭模拟。接入真实微信时使用匹配的小程序 AppID，并在后端配置 [微信凭据](../docs/07-部署运维/00-本地与生产部署.md)。

2. 打开微信开发者工具 → **导入项目**，目录选择本仓库 `mini-program/`。

3. 本地模拟时可选择**测试号**，仍需 `wx.login` 成功返回登录码。

4. 右上角 **详情 → 本地设置**，勾选：

   **不校验合法域名、web-view、TLS 版本以及 HTTPS 证书**

   未勾选时，请求 `http://localhost:8088` 会被拦截。

5. 点 **编译**。登录页应显示「企业内部练习与考试」标题，底栏为练习 / 模拟 / 考试 / 我的。

## API 配置

基址在 [`config.js`](config.js)，由 `app.js` 读取：

```js
module.exports = {
  apiBase: 'http://localhost:8088/api/v1',
}
```

真机预览改为电脑局域网 IP（例如 `http://192.168.x.x:8088/api/v1`）。生产改为 HTTPS 域名，并在微信公众平台配置 request 合法域名。不要新增可选的 `config.local.js` 再 `require`：微信会按编译期依赖打包，缺文件即失败。

仅在隔离的 `local` 环境使用 `exam.sms.provider=mock` 时，验证码固定 **123456**，日志中不输出验证码。每个号码跨用途合计 60 秒内仅发一次，单日最多 5 次。验证码 5 分钟内有效，连续输错 5 次或验证成功后失效。解绑或重置密码后所有设备都需重新登录。档案无手机号时须先在管理后台「员工 → 账号设置」保存后再绑定。

## 认证

首次绑定先验证档案手机号，再点击“完成绑定”。小程序通过 `wx.login` 获取登录码，把 `code` 和 `verificationToken` 直接发送到 `POST /auth/mini-program/bind`。后端负责换取微信身份，客户端不保存 OpenID。获取登录码失败可重新点击，绑定请求失败后需重新验证短信。小程序不生成备用身份。

- 登录账号是**工号**，不是手机号
- Token：`wx.setStorageSync('exam_token')`
- 失败提示统一为「工号或密码错误」，不暴露账号是否存在
