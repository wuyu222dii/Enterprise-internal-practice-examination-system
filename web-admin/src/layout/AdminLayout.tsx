import { useEffect } from 'react'
import { Link, Outlet, useLocation, useNavigate } from 'react-router-dom'
import { getStoredSession, logout } from '../api/client'
import { groups, rememberSection, sectionFor, type AdminIdentity } from './navigation'

export default function AdminLayout() {
  const navigate = useNavigate()
  const { pathname } = useLocation()
  const session = getStoredSession<AdminIdentity>()
  const current = sectionFor(pathname)
  const group = groups.find(g => g.items.some(item => item.to === current))
  const section = group?.items.find(item => item.to === current)

  useEffect(() => {
    rememberSection(getStoredSession<AdminIdentity>(), pathname)
    const main = document.getElementById('content')
    main?.focus({ preventScroll: true })
    window.scrollTo(0, 0)
  }, [pathname])

  return (
    <div className="admin-layout">
      <a href="#content" className="skip">跳到主要内容</a>
      <aside className="sidebar">
        <div className="sidebar-brand"><img src="/favicon.svg" alt="" width="29" height="29"/>考试系统<span>管理</span></div>
        <nav className="sidebar-nav" aria-label="后台导航">
          {groups.map(({ label, items }) => (
            <div key={label} className="nav-group">
              <p className="nav-group-label">{label}</p>
              {items.map(item => (
                <Link key={item.to} to={item.to} className="nav-link" aria-current={current === item.to ? 'page' : undefined}>
                  <svg width="19" height="19" viewBox="0 0 24 24" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round"><path d={item.icon}/></svg>
                  {item.label}
                </Link>
              ))}
            </div>
          ))}
        </nav>
      </aside>
      <div className="main-area">
        <header className="top-bar">
          <div className="breadcrumb">{group?.label}<span aria-hidden="true">/</span>{section && <strong>{section.label}</strong>}</div>
          <span className="avatar" aria-hidden="true">{session?.displayName?.slice(0, 1) || '管'}</span>
          <span className="user-name">{session?.displayName || '管理员'}</span>
          <span className="user-no">{session?.employeeNo}</span>
          <button type="button" className="btn-text" onClick={() => { logout(); navigate('/login', { replace: true }) }}>退出</button>
        </header>
        <main id="content" className="main-content" tabIndex={-1}>
          <Outlet />
        </main>
      </div>
    </div>
  )
}
