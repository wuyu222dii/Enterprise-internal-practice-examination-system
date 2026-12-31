import { useEffect } from 'react'
import { Link, useMatch } from 'react-router-dom'
import { apiFetch, clearAuth, getStoredSession, getToken } from '../api/client'
import { useExamCompatibility } from '../browserSupport'

interface SessionDto {
  displayName: string
  employeeNo: string
}

export default function ExamShell({ children }: { children: React.ReactNode }) {
  const session = getStoredSession<SessionDto>()
  const compat = useExamCompatibility()
  const inExam = useMatch('/attempts/:attemptId')

  useEffect(() => {
    const token = getToken()
    function checkSession() {
      if (token !== getToken()) window.location.reload()
    }
    window.addEventListener('storage', checkSession)
    window.addEventListener('pageshow', checkSession)
    return () => {
      window.removeEventListener('storage', checkSession)
      window.removeEventListener('pageshow', checkSession)
    }
  }, [])

  async function handleLogout() {
    const token = getToken()
    try {
      await apiFetch('/auth/logout', { method: 'POST', signal: AbortSignal.timeout(5000) })
    } catch {
      // Offline logout must still remove this browser's copy of the session.
    } finally {
      if (token === getToken()) clearAuth()
      window.location.replace('/login')
    }
  }

  return (
    <div className={inExam ? 'exam-shell exam-active' : 'exam-shell'}>
      {!inExam && (
        <header className="exam-topbar">
          <Link to="/tasks" className="exam-brand">
            <img src="/favicon.svg" alt="" width="28" height="28" />正式考试端
          </Link>
          <div className="exam-topbar-actions">
            {session && (
              <span className="user-label">
                {session.displayName}（{session.employeeNo}）
              </span>
            )}
            <button type="button" className="btn-text" onClick={handleLogout}>
              退出登录
            </button>
          </div>
        </header>
      )}
      {!compat.ok && (
        <div className="compat-banner" role="status">
          {compat.message}
        </div>
      )}
      <div className="exam-shell-body">{children}</div>
    </div>
  )
}
