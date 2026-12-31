import { useEffect, useState, type FormEvent } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'
import { apiFetch, authRoute, examDestination, setAuth } from '../api/client'
import { useExamCompatibility } from '../browserSupport'
import { PASSWORD_POLICY_HINT, validatePasswordPolicy } from '../passwordPolicy'

interface SessionDto {
  employeeId: string
  employeeNo: string
  displayName: string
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
  const { search } = useLocation()
  const next = examDestination(search)
  const expired = new URLSearchParams(search).has('expired')
  const [mode, setMode] = useState<Mode>('login')
  const [resetStep, setResetStep] = useState<ResetStep>('phone')
  const [employeeNo, setEmployeeNo] = useState('')
  const [password, setPassword] = useState('')
  const [phone, setPhone] = useState('')
  const [smsCode, setSmsCode] = useState('')
  const [newPassword, setNewPassword] = useState('')
  const [confirmPassword, setConfirmPassword] = useState('')
  const [verificationToken, setVerificationToken] = useState('')
  const [error, setError] = useState('')
  const [success, setSuccess] = useState('')
  const [loading, setLoading] = useState(false)
  const [sendingSms, setSendingSms] = useState(false)
  const [cooldown, setCooldown] = useState(0)
  const compat = useExamCompatibility()
  const busy = loading || sendingSms

  useEffect(() => {
    if (!cooldown) return
    const timeout = window.setTimeout(() => setCooldown(cooldown - 1), 1000)
    return () => window.clearTimeout(timeout)
  }, [cooldown])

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

  function switchToReset() {
    resetForgotForm()
    setPassword('')
    setMode('reset')
  }

  function switchToLogin() {
    resetForgotForm()
    setMode('login')
  }

  async function handleSubmit(e: FormEvent) {
    e.preventDefault()
    setError('')
    setLoading(true)
    try {
      const { data } = await apiFetch<LoginResponse>('/auth/login', {
        method: 'POST',
        auth: false,
        body: JSON.stringify({ employeeNo, password, clientType: 'examWeb' }),
      })
      setAuth(data.token, data.session)
      navigate(data.session.mustChangePassword ? authRoute('/change-password', next) : next, { replace: true })
    } catch (err) {
      setError(err instanceof Error ? err.message : '登录失败')
    } finally {
      setLoading(false)
    }
  }

  async function handleSendSms() {
    if (busy || cooldown) return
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
    const form = e.currentTarget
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
      form.querySelector<HTMLInputElement>('[autocomplete=one-time-code]')?.focus()
      setError(err instanceof Error ? err.message : '验证失败')
    } finally {
      setLoading(false)
    }
  }

  async function handlePasswordReset(e: FormEvent) {
    e.preventDefault()
    setError('')
    if (!employeeNo.trim()) {
      e.currentTarget.querySelector<HTMLInputElement>('[autocomplete=username]')?.focus()
      setError('请输入员工号')
      return
    }
    if (newPassword !== confirmPassword) {
      e.currentTarget.querySelector<HTMLInputElement>('[name=confirmation]')?.focus()
      setError('两次输入的新密码不一致')
      return
    }
    const policyError = validatePasswordPolicy(newPassword, employeeNo.trim(), phone.trim())
    if (policyError) {
      e.currentTarget.querySelector<HTMLInputElement>('[name=newPassword]')?.focus()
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
      switchToLogin()
      setPassword('')
      setSuccess('密码已重置，请使用新密码登录')
    } catch (err) {
      resetForgotForm()
      setError((err instanceof Error ? err.message : '重置失败') + '，请重新验证短信')
    } finally {
      setLoading(false)
    }
  }

  const resetStages = { phone: '验证手机号', verify: '输入验证码', password: '设置新密码' }
  return (
    <main className="login-page">
      <div className="entry-panel">
        <section className="entry-aside">
          <div className="exam-brand">
            <img src="/favicon.svg" alt="" width="30" height="30" />企业内部练习与考试系统
          </div>
          <div className="entry-art" aria-hidden="true">
            <svg width="352" height="242" viewBox="0 0 352 242" fill="none">
              <path d="M12 66l122-34 199 60-130 75z" fill="#d2e2ff"/>
              <path d="M16 93v58l153 69 165-75V87L173 24z" fill="#123789"/>
              <path d="M23 92v55l146 65 158-72V85L173 24z" fill="#b0cbff"/>
              <path d="M26 112l144 58 153-70m-297 28 144 61 153-71" stroke="#eef5ff" strokeWidth="3"/>
              <path d="M16 91l148-65q15-6 29 0l141 61-165 76z" fill="#1852cb"/>
              <path d="M80 67l117 51v52l-14-2-12 12v-52L53 78z" fill="#79baff"/>
              <path d="M125 65l71 31 46-20-71-30z" fill="#fff"/>
              <path d="M154 65l34 15m-17-22 34 15" stroke="#1852cb" strokeWidth="4" strokeLinecap="round"/>
              <circle cx="270" cy="158" r="39" fill="#fff" stroke="#e1ecff" strokeWidth="6"/>
              <path d="M253 159l11 11 22-24" stroke="#1852cb" strokeWidth="7" strokeLinecap="round" strokeLinejoin="round"/>
            </svg>
          </div>
          <div className="entry-guidance">
            <strong>考前准备</strong>
            <p>请连接企业内网，用电脑打开 Chrome 或 Edge。登录后可从任务列表选择考试，或使用小程序里的考试码。</p>
            <span className={compat.ok ? 'form-success' : 'form-error'} role="status">
              {compat.ok ? '✓ 浏览器和窗口尺寸符合开卷要求' : compat.message}
            </span>
          </div>
        </section>
        <section className="login-card">
          <h1>{mode === 'login' ? '正式考试端' : '重置密码'}</h1>
          {mode === 'login' ? (
            <>
              <p className="login-hint">请使用企业工号登录，首次登录需修改临时密码。</p>
              {expired && !success && <p className="form-error" role="alert">登录已失效，请重新登录后继续。</p>}
              <form onSubmit={handleSubmit}>
                <label>员工号
                  <input value={employeeNo} onChange={(e) => setEmployeeNo(e.target.value)}
                    placeholder="请输入员工号" required autoComplete="username" />
                </label>
                <label>密码
                  <input type="password" value={password} onChange={(e) => setPassword(e.target.value)}
                    placeholder="请输入密码" required autoComplete="current-password" />
                </label>
                {error && <p className="form-error" role="alert">{error}</p>}
                {success && <p className="form-success" role="status">{success}</p>}
                <button className="btn-primary" disabled={busy}>{loading ? '登录中…' : '登录'}</button>
              </form>
              <button className="btn-text" disabled={busy} onClick={switchToReset}>忘记密码？</button>
            </>
          ) : (
            <>
              <ol className="reset-steps">
                {Object.entries(resetStages).map(([step, label], index) => (
                  <li key={step} aria-current={resetStep === step ? 'step' : undefined}>{index + 1}. {label}</li>
                ))}
              </ol>
              <form key={resetStep} onSubmit={resetStep === 'phone'
                ? (e) => { e.preventDefault(); void handleSendSms() }
                : resetStep === 'verify' ? handleVerifySms : handlePasswordReset}>
                {resetStep === 'phone' && (
                  <>
                    <label>预留手机号
                      <input type="tel" value={phone} onChange={(e) => setPhone(e.target.value)}
                        placeholder="请输入绑定手机号" required autoComplete="tel" pattern="[0-9]{11}" />
                    </label>
                    <p className="login-hint">验证码 5 分钟内有效，每分钟限发 1 次，每日最多 5 次。</p>
                  </>
                )}
                {resetStep === 'verify' && (
                  <>
                    <p className="login-hint">{phone.slice(0, 3)}****{phone.slice(-4)}　{success}</p>
                    <label>验证码
                      <input value={smsCode} onChange={(e) => setSmsCode(e.target.value)}
                        placeholder="请输入验证码" required inputMode="numeric" autoComplete="one-time-code" />
                    </label>
                  </>
                )}
                {resetStep === 'password' && (
                  <>
                    <label>员工号
                      <input value={employeeNo} onChange={(e) => setEmployeeNo(e.target.value)}
                        placeholder="请输入员工号" required autoComplete="username" />
                    </label>
                    <label>新密码
                      <input type="password" name="newPassword" value={newPassword} onChange={(e) => setNewPassword(e.target.value)}
                        placeholder="请输入新密码" required minLength={8} maxLength={64} autoComplete="new-password" aria-describedby="policy" />
                    </label>
                    <p id="policy" className="login-hint">{PASSWORD_POLICY_HINT}</p>
                    <label>确认新密码
                      <input type="password" name="confirmation" value={confirmPassword} onChange={(e) => setConfirmPassword(e.target.value)}
                        placeholder="再次输入新密码" required minLength={8} maxLength={64} autoComplete="new-password" />
                    </label>
                  </>
                )}
                {error && <p className="form-error" role="alert">{error}</p>}
                <button type="submit" className="btn-primary" disabled={busy || (resetStep === 'phone' && cooldown > 0)}>
                  {busy ? '处理中…' : resetStep === 'phone' ? (cooldown ? cooldown + ' 秒后可重发' : '发送验证码')
                    : resetStep === 'verify' ? '验证' : '重置密码'}
                </button>
                {resetStep === 'verify' && (
                  <div className="button-row">
                    <button type="button" className="btn-text" disabled={busy} onClick={resetForgotForm}>更换手机号</button>
                    <button type="button" className="btn-text" disabled={busy || cooldown > 0} onClick={handleSendSms}>
                      {cooldown ? cooldown + ' 秒后可重发' : '重新发送'}
                    </button>
                  </div>
                )}
              </form>
              <button type="button" className="btn-text" disabled={busy} onClick={switchToLogin}>返回登录</button>
            </>
          )}
        </section>
      </div>
    </main>
  )
}
