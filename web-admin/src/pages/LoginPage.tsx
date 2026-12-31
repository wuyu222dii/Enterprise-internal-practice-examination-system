import LoginFrame from '../layout/LoginFrame'
import { adminHome } from '../layout/navigation'
import { useEffect, useState, type FormEvent } from 'react'
import { useNavigate } from 'react-router-dom'
import { apiFetch, logout, setAuth } from '../api/client'
import { PASSWORD_POLICY_HINT, validatePasswordPolicy } from '../passwordPolicy'

interface SessionDto {
  employeeId: string
  employeeNo: string
  displayName: string
  roles: string[]
  isAdmin: boolean
  mustChangePassword: boolean
}

interface LoginResponse {
  session: SessionDto
  token: string
}

interface SmsVerifyResponse {
  verificationToken: string
  expiresAt: string
}

type Mode = 'login' | 'reset'
type ResetStep = 'phone' | 'verify' | 'password'

export default function LoginPage() {
  const navigate = useNavigate()
  const [mode, setMode] = useState<Mode>('login')
  const [resetStep, setResetStep] = useState<ResetStep>('phone')
  const [employeeNo, setEmployeeNo] = useState('')
  const [password, setPassword] = useState('')
  const [phone, setPhone] = useState('')
  const [smsCode, setSmsCode] = useState('')
  const [newPassword, setNewPassword] = useState('')
  const [confirmPassword, setConfirmPassword] = useState('')
  const [verificationToken, setVerificationToken] = useState('')
  const [error, setError] = useState(() => new URLSearchParams(window.location.search).has('expired') ? '登录已过期，请重新登录。' : '')
  const [cooldown, setCooldown] = useState(0)
  useEffect(() => {
    if (!cooldown) return
    const timer = window.setTimeout(() => setCooldown(cooldown - 1), 1000)
    return () => clearTimeout(timer)
  }, [cooldown])
  const [success, setSuccess] = useState('')
  const [loading, setLoading] = useState(false)
  const [sendingSms, setSendingSms] = useState(false)

  function resetForgotForm() {
    setResetStep('phone')
    setPhone('')
    setSmsCode('')
    setNewPassword('')
    setConfirmPassword('')
    setVerificationToken('')
    setError('')
    setSuccess('')
  }

  async function handleSubmit(e: FormEvent) {
    e.preventDefault()
    logout()
    setError('')
    setLoading(true)
    try {
      const { data } = await apiFetch<LoginResponse>('/auth/login', {
        method: 'POST',
        auth: false,
        body: JSON.stringify({ employeeNo, password, clientType: 'adminWeb' }),
      })
      if (!data.session.isAdmin) {
        await apiFetch('/auth/logout', {
          method: 'POST', auth: false, headers: { Authorization: `Bearer ${data.token}` },
        })
        setError('当前账号无管理权限，请前往员工端登录')
        return
      }
      setAuth(data.token, data.session)
      if (data.session.mustChangePassword) {
        navigate('/change-password', { replace: true })
      } else {
        navigate(adminHome(), { replace: true })
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : '登录失败')
    } finally {
      setLoading(false)
    }
  }

  async function handleSendSms() {
    if (sendingSms || cooldown) return
    if (!/^[0-9]{11}$/.test(phone.trim())) {
      setError('请填写 11 位档案手机号')
      return
    }
    setError('')
    setSendingSms(true)
    try {
      await apiFetch('/auth/sms/send', {
        method: 'POST',
        auth: false,
        body: JSON.stringify({ phone: phone.trim(), purpose: 'resetPassword' }),
      })
      setSmsCode('')
      setCooldown(60)
      setSuccess('若号码已登记，请留意查收短信。')
      setResetStep('verify')
    } catch (err) {
      setError(err instanceof Error ? err.message : '发送失败')
    } finally {
      setSendingSms(false)
    }
  }

  async function handleVerifySms(e: FormEvent) {
    e.preventDefault()
    if (!smsCode.trim()) {
      setError('请输入验证码')
      return
    }
    setError('')
    setLoading(true)
    try {
      const { data } = await apiFetch<SmsVerifyResponse>('/auth/sms/verify', {
        method: 'POST',
        auth: false,
        body: JSON.stringify({
          phone: phone.trim(),
          code: smsCode.trim(),
          purpose: 'resetPassword',
        }),
      })
      setVerificationToken(data.verificationToken)
      setSuccess('')
      setResetStep('password')
    } catch (err) {
      setError(err instanceof Error ? err.message : '验证失败')
    } finally {
      setLoading(false)
    }
  }

  async function handlePasswordReset(e: FormEvent) {
    e.preventDefault()
    setError('')
    if (!employeeNo.trim()) {
      setError('请输入员工号')
      return
    }
    if (newPassword !== confirmPassword) {
      setError('两次输入的新密码不一致')
      return
    }
    const policyError = validatePasswordPolicy(newPassword, employeeNo.trim(), phone.trim())
    if (policyError) {
      setError(policyError)
      return
    }
    setLoading(true)
    try {
      await apiFetch('/auth/password-reset', {
        method: 'POST',
        auth: false,
        body: JSON.stringify({
          employeeNo: employeeNo.trim(),
          verificationToken,
          newPassword,
        }),
      })
      resetForgotForm()
      setMode('login')
      setPassword('')
      setSuccess('密码已重置，请使用新密码登录')
    } catch (err) {
      resetForgotForm()
      setError((err instanceof Error ? err.message : '重置失败') + '，请重新验证短信')
    } finally {
      setLoading(false)
    }
  }

  if (mode === 'reset') {
    return (
      <LoginFrame>
          <h1>重置密码</h1>
          <p className="login-subtitle">通过档案手机号短信验证后重置</p>
          <ol className="login-progress">
            <li aria-current={resetStep === 'phone' ? 'step' : undefined}>1　手机号</li>
            <li aria-current={resetStep === 'verify' ? 'step' : undefined}>2　验证码</li>
            <li aria-current={resetStep === 'password' ? 'step' : undefined}>3　新密码</li>
          </ol>
          <p className="login-hint">验证码 5 分钟内有效，每分钟限发 1 次，每日最多 5 次。</p>
          {resetStep === 'phone' && (
            <form onSubmit={(e) => { e.preventDefault(); void handleSendSms() }}>
              <label>
                手机号
                <input type="tel" value={phone} onChange={(e) => setPhone(e.target.value)} required autoComplete="tel" />
              </label>
              {error && <p className="form-error" role="alert">{error}</p>}
              {success && <p className="form-success" role="status">{success}</p>}
              <button type="submit" className="btn-primary" disabled={sendingSms || cooldown > 0}>
                {sendingSms ? '发送中…' : cooldown ? cooldown + ' 秒后可重发' : '发送验证码'}
              </button>
            </form>
          )}
          {resetStep === 'verify' && (
            <form onSubmit={(e) => void handleVerifySms(e)}>
              <p className="login-hint" role="status">{success}请核对手机号 {phone.slice(0, 3)}****{phone.slice(-4)}</p>
              <label>
                验证码
                <input value={smsCode} onChange={(e) => setSmsCode(e.target.value)} required inputMode="numeric" autoComplete="one-time-code" maxLength={6} />
              </label>
              {error && <p className="form-error" role="alert">{error}</p>}
              <button type="submit" className="btn-primary" disabled={loading || sendingSms}>
                {loading ? '验证中…' : '验证'}
              </button>
              <button type="button" disabled={loading || sendingSms || cooldown > 0} onClick={handleSendSms}>
                {cooldown ? cooldown + ' 秒后可重发' : sendingSms ? '正在重发…' : '重发验证码'}
              </button>
            </form>
          )}
          {resetStep === 'password' && (
            <form onSubmit={(e) => void handlePasswordReset(e)}>
              <p className="login-hint">{PASSWORD_POLICY_HINT}</p>
              <label>
                员工号
                <input value={employeeNo} onChange={(e) => setEmployeeNo(e.target.value)} required autoComplete="username" />
              </label>
              <label>
                新密码
                <input type="password" value={newPassword} onChange={(e) => setNewPassword(e.target.value)} required minLength={8} maxLength={64} placeholder={PASSWORD_POLICY_HINT} />
              </label>
              <label>
                确认新密码
                <input type="password" value={confirmPassword} onChange={(e) => setConfirmPassword(e.target.value)} required minLength={8} maxLength={64} />
              </label>
              {error && <p className="form-error" role="alert">{error}</p>}
              <button type="submit" className="btn-primary" disabled={loading}>
                {loading ? '提交中…' : '重置密码'}
              </button>
            </form>
          )}
          <button type="button" className="btn-text btn-block" disabled={loading || sendingSms} onClick={() => { resetForgotForm(); setMode('login') }}>
            返回登录
          </button>
        </LoginFrame>
    )
  }

  return (
    <LoginFrame>
        <h1>管理后台</h1>
        <p className="login-subtitle">输入工号和密码，进入管理工作区。</p>
        <form onSubmit={(e) => void handleSubmit(e)}>
          <label>
            员工号
            <input
              type="text"
              value={employeeNo}
              onChange={(e) => setEmployeeNo(e.target.value)}
              placeholder="请输入员工号"
              required
              autoComplete="username"
            />
          </label>
          <label>
            密码
            <input
              type="password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              placeholder="请输入密码"
              required
              autoComplete="current-password"
            />
          </label>
          {error && <p className="form-error" role="alert">{error}</p>}
          {success && <p className="form-success" role="status">{success}</p>}
          <button type="submit" className="btn-primary" disabled={loading}>
            {loading ? '登录中…' : '登录'}
          </button>
        </form>
        <button type="button" className="btn-text btn-block" disabled={loading || sendingSms} onClick={() => { resetForgotForm(); setMode('reset') }}>
          忘记密码？
        </button>
      </LoginFrame>
    )
}
