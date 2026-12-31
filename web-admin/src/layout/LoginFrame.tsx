import type { ReactNode } from 'react'

export default function LoginFrame({ children }: { children: ReactNode }) {
  return (
    <main className="login-page">
      <div className="entry-panel">
        <section className="entry-aside">
          <div className="login-brand">
            <img src="/favicon.svg" alt="" width="30" height="30" />
            企业内部练习与考试系统
          </div>
          <img className="login-art" src="/login-book.svg" alt="" />
          <div>
            <strong>管理员入口</strong>
            <p>请连接企业内网，使用管理员工号登录。首次登录后需修改临时密码。</p>
          </div>
        </section>
        <section className="login-card">{children}</section>
      </div>
    </main>
  )
}
