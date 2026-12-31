import { usePageLoad } from '../usePageLoad'
import { confirmAction } from '../confirmAction'
import { useCallback, useState, type FormEvent } from 'react'
import { Link, useLocation, useParams } from 'react-router-dom'
import { apiFetch } from '../api/client'

interface EmployeeSummary {
  id: string
  employeeNo: string
  displayName: string
  departmentPath: string
  phoneMasked: string
  status: string
  isAdmin: boolean
  hasOutageDisposition: boolean
}

interface ResetPasswordResponse {
  temporaryPassword: string
}

export default function AccountPage() {
  const { id } = useParams<{ id: string }>()
  return id ? <AccountDetails key={id} id={id} /> : null
}

function AccountDetails({ id }: { id: string }) {
  const { state } = useLocation()
  const [mayGrant, setMayGrant] = useState(false)
  const [employee, setEmployee] = useState<EmployeeSummary | null>(null)
  const [error, setError] = useState('')
  const [success, setSuccess] = useState('')
  const [isAdmin, setIsAdmin] = useState(false)
  const [hasOutageDisposition, setHasOutageDisposition] = useState(false)
  const [reason, setReason] = useState('')
  const [phone, setPhone] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [tempPassword, setTempPassword] = useState('')

  const read = useCallback(async (signal: AbortSignal) => {
    try {
      const [{ data }, actor] = await Promise.all([
        apiFetch<EmployeeSummary>(`/employees/${id}`, { signal }),
        apiFetch<{ session: { hasOutageDisposition: boolean } }>('/auth/session', { signal }),
      ])
      if (signal.aborted) return
      setMayGrant(actor.data.session.hasOutageDisposition)
      setEmployee(data)
      setIsAdmin(data.isAdmin)
      setHasOutageDisposition(data.hasOutageDisposition)
    } catch (err) {
      if (signal.aborted) return
      setEmployee(null)
      setMayGrant(false)
      setError(err instanceof Error ? err.message : '加载失败')
    }
  }, [id])

  const { loading, reload } = usePageLoad(read)

  async function handleGrants(e: FormEvent) {
    e.preventDefault()
    if (!reason.trim()) {
      setError('请填写授权原因')
      return
    }
    if (!employee || submitting) return
    const status = (enabled: boolean) => enabled ? '开启' : '关闭'
    if (!await confirmAction(
      employee.displayName + '（' + employee.employeeNo + '）' +
      '\n管理员权限　' + status(employee.isAdmin) + ' → ' + status(isAdmin) +
      '\n故障处置权限　' + status(employee.hasOutageDisposition) + ' → ' + status(hasOutageDisposition) +
      '\n确认后将变更该账号可用的管理功能并记入审计。', '确认变更权限')) return
    setSubmitting(true)
    setError('')
    setSuccess('')
    try {
      await apiFetch(`/employees/${id}/admin-grants`, {
        method: 'PATCH',
        body: JSON.stringify({ isAdmin, hasOutageDisposition, reason: reason.trim() }),
      })
      setSuccess('权限已更新')
      setReason('')
      await reload()
    } catch (err) {
      setIsAdmin(employee.isAdmin)
      setHasOutageDisposition(employee.hasOutageDisposition)
      setError(err instanceof Error ? err.message : '更新失败')
    } finally {
      setSubmitting(false)
    }
  }

  async function handleSavePhone(e: FormEvent) {
    e.preventDefault()
    if (!phone.trim()) {
      setError('请填写手机号')
      return
    }
    if (!await confirmAction('将 ' + employee?.displayName + ' 的手机号改为尾号 ' + phone.trim().slice(-4) + ' 的号码，后续绑定和找回密码都将使用新号码。', '确认更换手机号')) return
    setSubmitting(true)
    setError('')
    setSuccess('')
    try {
      await apiFetch(`/employees/${id}`, {
        method: 'PATCH',
        body: JSON.stringify({ phone: phone.trim() }),
      })
      setSuccess('档案手机号已更新，可用于短信绑定与找回')
      setPhone('')
      await reload()
    } catch (err) {
      setError(err instanceof Error ? err.message : '保存失败')
    } finally {
      setSubmitting(false)
    }
  }

  async function handleResetPassword() {
    if (!await confirmAction(employee?.displayName + ' 的原密码将失效，新的临时密码只显示一次。', '重置密码')) return
    setSubmitting(true)
    setError('')
    setSuccess('')
    setTempPassword('')
    try {
      const { data } = await apiFetch<ResetPasswordResponse>(`/employees/${id}/reset-password`, {
        method: 'POST',
      })
      setTempPassword(data.temporaryPassword)
      setSuccess('密码已重置')
    } catch (err) {
      setError(err instanceof Error ? err.message : '重置失败')
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <div className="page">
      <header className="page-header">
        <h1>账号与权限</h1>
        <p className="page-desc">管理员授权与密码重置</p>
        <div className="page-actions"><Link to="/employees" state={state}>← 返回员工列表</Link></div>
      </header>

      {error && <p className="form-error" role="alert">{error}</p>}
      {success && <p className="form-success" role="status">{success}</p>}
      {tempPassword && (
        <p className="form-success" role="status">
          临时密码仅显示一次，请通过安全渠道交付员工。<strong>{tempPassword}</strong>
          <button type="button" className="btn-text" onClick={() => setTempPassword('')}>关闭</button>
        </p>
      )}
      {loading && <p>加载中…</p>}

      {employee && (
        <div className="account-sections">
          <section className="card">
            <h2>{employee.displayName}</h2>
            <dl className="detail-list">
              <dt>员工号</dt>
              <dd>{employee.employeeNo}</dd>
              <dt>部门</dt>
              <dd>{employee.departmentPath}</dd>
              <dt>手机</dt>
              <dd>{employee.phoneMasked || '未登记'}</dd>
              <dt>状态</dt>
              <dd>{employee.status === 'active' ? '启用' : '停用'}</dd>
            </dl>
            {employee.hasOutageDisposition && !mayGrant ? (
              <p className="page-desc">需具备异常处置权限，才能修改该管理员的手机号或重置密码。</p>
            ) : <>
              <form className="inline-form" onSubmit={handleSavePhone}>
                <label>
                  档案手机号
                  <input
                    type="tel"
                    pattern="[0-9]{11}"
                    maxLength={11}
                    value={phone}
                    onChange={(e) => setPhone(e.target.value)}
                    placeholder="11 位档案手机号"
                    required
                  />
                </label>
                <button type="submit" className="btn-primary" disabled={submitting || !phone.trim()}>
                  {submitting ? '保存中…' : '保存手机号'}
                </button>
              </form>
              <p className="page-desc">
                请使用本人唯一的档案手机号。更新后须使用新号码验证绑定、解绑和密码找回。
              </p>
              <button
                type="button"
                className="btn-secondary danger"
                onClick={handleResetPassword}
                disabled={submitting}
              >
                重置密码
              </button>
            </>}
          </section>

          <section className="card">
            <h2>管理员授权</h2>
            <p className="page-desc">
              授权变更将记录至
              {' '}
              <Link to="/audit">审计日志</Link>
              ，请填写原因。请勿填写手机号、密码或验证码。
            </p>
            {!mayGrant && <p className="page-desc">仅授权管理员可以变更异常处置权限。</p>}
            {employee.status !== 'active' && <p className="page-desc">请先启用员工账号。</p>}
            <form onSubmit={handleGrants}>
              <fieldset className="access-fields" disabled={submitting || employee.status !== 'active' || (!mayGrant && employee.hasOutageDisposition)}>
                <label className="checkbox-label">
                  <input
                    type="checkbox"
                    checked={isAdmin}
                    onChange={(e) => {
                      setIsAdmin(e.target.checked)
                      if (!e.target.checked) setHasOutageDisposition(false)
                    }}
                  />
                  管理员权限
                </label>
                <label className="checkbox-label">
                  <input
                    type="checkbox"
                    checked={hasOutageDisposition}
                    disabled={!mayGrant || !isAdmin}
                    onChange={(e) => setHasOutageDisposition(e.target.checked)}
                  />
                  异常处置权限
                </label>
                <label>
                  授权原因
                  <input
                    type="text"
                    value={reason}
                    onChange={(e) => setReason(e.target.value)}
                    placeholder="必填，用于审计"
                    required
                  />
                </label>
                <button type="submit" className="btn-primary" disabled={submitting || (isAdmin === employee.isAdmin && hasOutageDisposition === employee.hasOutageDisposition)}>
                  {submitting ? '保存中…' : '保存授权'}
                </button>
              </fieldset>
            </form>
          </section>
        </div>
      )}
    </div>
  )
}
