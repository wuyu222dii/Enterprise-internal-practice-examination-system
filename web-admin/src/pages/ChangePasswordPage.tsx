import LoginFrame from '../layout/LoginFrame'
import { adminHome } from '../layout/navigation'
import { useState, type FormEvent } from 'react'
import { useNavigate } from 'react-router-dom'
import { apiFetch, getStoredSession, getToken, setAuth } from '../api/client'
import { PASSWORD_POLICY_HINT, validatePasswordPolicy } from '../passwordPolicy'

interface SessionDto {
  employeeId: string
  employeeNo: string
  displayName: string
  mustChangePassword: boolean
}

export default function ChangePasswordPage() {
  const navigate = useNavigate()
  const [currentPassword, setCurrentPassword] = useState('')
  const [newPassword, setNewPassword] = useState('')
  const [confirmPassword, setConfirmPassword] = useState('')
  const [error, setError] = useState('')
  const [field, setField] = useState('')
  const [loading, setLoading] = useState(false)
  const session = getStoredSession<SessionDto>()

  async function handleSubmit(e: FormEvent) {
    e.preventDefault()
    setError('')
    setField('')
    if (newPassword !== confirmPassword) {
      setField('confirm')
      document.getElementById('confirm')?.focus()
      setError('两次输入的新密码不一致')
      return
    }
    const policyError = validatePasswordPolicy(newPassword, session?.employeeNo)
    if (policyError) {
      setField('next')
      document.getElementById('next')?.focus()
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
      navigate(adminHome(), { replace: true })
    } catch (err) {
      setError(err instanceof Error ? err.message : '修改失败')
    } finally {
      setLoading(false)
    }
  }

  return (
    <LoginFrame>
        <h1>修改密码</h1>
        <p className="login-subtitle">
          {session?.displayName ? `${session.displayName}，请设置新密码后继续` : '首登须修改密码'}
        </p>
        <p className="login-hint">{PASSWORD_POLICY_HINT}</p>
        <form onSubmit={handleSubmit}>
          <label>
            当前密码
            <input
              type="password"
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
              value={newPassword} id="next" aria-invalid={field === 'next'}
              onChange={(e) => setNewPassword(e.target.value)}
              required
              minLength={8}
              maxLength={64}
              autoComplete="new-password"
            />
            {field === 'next' && <span className="danger" role="alert">{error}</span>}
          </label>
          <label>
            确认新密码
            <input
              type="password"
              value={confirmPassword} id="confirm" aria-invalid={field === 'confirm'}
              onChange={(e) => setConfirmPassword(e.target.value)}
              required
              minLength={8}
              maxLength={64}
              autoComplete="new-password"
            />
            {field === 'confirm' && <span className="danger" role="alert">{error}</span>}
          </label>
          {error && !field && <p className="form-error" role="alert">{error}</p>}
          <button type="submit" className="btn-primary" disabled={loading}>
            {loading ? '提交中…' : '确认修改'}
          </button>
        </form>
      </LoginFrame>
    )
}
