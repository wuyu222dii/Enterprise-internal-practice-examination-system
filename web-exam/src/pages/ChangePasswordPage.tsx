import { useState, type FormEvent } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'
import { ApiError, apiFetch, examDestination, getStoredSession, getToken, setAuth } from '../api/client'
import { PASSWORD_POLICY_HINT, validatePasswordPolicy } from '../passwordPolicy'

interface SessionDto {
  employeeId: string
  employeeNo: string
  displayName: string
  mustChangePassword: boolean
}

export default function ChangePasswordPage() {
  const navigate = useNavigate()
  const next = examDestination(useLocation().search)
  const [currentPassword, setCurrentPassword] = useState('')
  const [newPassword, setNewPassword] = useState('')
  const [confirmPassword, setConfirmPassword] = useState('')
  const [error, setError] = useState('')
  const [loading, setLoading] = useState(false)
  const session = getStoredSession<SessionDto>()

  const mismatch = Boolean(confirmPassword && newPassword !== confirmPassword)

  async function handleSubmit(e: FormEvent) {
    e.preventDefault()
    const form = e.currentTarget
    setError('')
    if (newPassword !== confirmPassword) {
      form.querySelector<HTMLInputElement>('#confirmation')?.focus()
      return
    }
    const policyError = validatePasswordPolicy(newPassword, session?.employeeNo)
    if (policyError) {
      form.querySelector<HTMLInputElement>('#new-password')?.focus()
      setError(policyError)
      return
    }
    setLoading(true)
    try {
      await apiFetch('/auth/change-password', {
        method: 'POST',
        body: JSON.stringify({ currentPassword, newPassword }),
      })
      const { data } = await apiFetch<{ session: SessionDto }>('/auth/session')
      setAuth(getToken() ?? '', data.session)
      navigate(next, { replace: true })
    } catch (err) {
      if (err instanceof ApiError && err.code === 'AUTH_INVALID_CREDENTIALS') {
        form.querySelector<HTMLInputElement>('#current-password')?.focus()
      } else if (err instanceof ApiError && err.code === 'AUTH_PASSWORD_POLICY_VIOLATION') {
        form.querySelector<HTMLInputElement>('#new-password')?.focus()
      }
      setError(err instanceof Error ? err.message : '修改失败')
    } finally {
      setLoading(false)
    }
  }

  return (
    <main className="password-page">
      <div className="login-card card">
        <h1>修改密码</h1>
        <p className="login-hint">
          {session?.displayName ? `${session.displayName}，请设置新密码后继续` : '首登须修改密码'}
        </p>
        <form onSubmit={handleSubmit} onInput={() => setError('')}>
          <label>
            当前密码
            <input
              type="password"
              id="current-password"
              value={currentPassword}
              onChange={(e) => setCurrentPassword(e.target.value)}
              required
              autoComplete="current-password"
            />
          </label>
          <label>
            新密码
            <input
              type="password"
              id="new-password"
              aria-describedby="password-policy"
              value={newPassword}
              onChange={(e) => setNewPassword(e.target.value)}
              required
              minLength={8}
              maxLength={64}
              autoComplete="new-password"
            />
          </label>
          <p className="login-hint" id="password-policy">{PASSWORD_POLICY_HINT}</p>
          <label>
            确认新密码
            <input
              type="password"
              id="confirmation"
              aria-invalid={mismatch}
              aria-describedby={mismatch ? 'mismatch' : undefined}
              value={confirmPassword}
              onChange={(e) => setConfirmPassword(e.target.value)}
              required
              minLength={8}
              maxLength={64}
              autoComplete="new-password"
            />
          </label>
          {mismatch && <p className="form-error" role="alert" id="mismatch">两次输入的新密码不一致</p>}
          {error && <p className="form-error" role="alert">{error}</p>}
          <button type="submit" className="btn-primary" disabled={loading}>
            {loading ? '提交中…' : '确认修改'}
          </button>
        </form>
      </div>
    </main>
  )
}
