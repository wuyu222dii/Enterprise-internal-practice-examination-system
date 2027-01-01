import { usePageLoad } from '../usePageLoad'
import { confirmAction } from '../confirmAction'
import { useCallback, useState, type FormEvent } from 'react'
import { Link, useLocation, useParams } from 'react-router-dom'
import { ApiError, apiFetch } from '../api/client'

interface EmployeeSummary {
  id: string
  employeeNo: string
  displayName: string
  departmentPath: string
  phoneMasked: string
  status: string
  isAdmin: boolean
  hasOutageDisposition: boolean
  miniProgramBound: boolean
  wechatRevision: number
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
  const [ownAccount, setOwnAccount] = useState(false)
  const [employee, setEmployee] = useState<EmployeeSummary | null>(null)
  const [error, setError] = useState('')
  const [success, setSuccess] = useState('')
  const [isAdmin, setIsAdmin] = useState(false)
  const [hasOutageDisposition, setHasOutageDisposition] = useState(false)
  const [reason, setReason] = useState('')
  const [unbindReason, setUnbindReason] = useState('')
  const [phone, setPhone] = useState('')
  const [action, setAction] = useState<'grants' | 'phone' | 'reset' | 'unbind' | null>(null)
  const [tempPassword, setTempPassword] = useState('')

  const read = useCallback(async (signal: AbortSignal) => {
    try {
      const [{ data }, actor] = await Promise.all([
        apiFetch<EmployeeSummary>(`/employees/${id}`, { signal }),
        apiFetch<{ session: { employeeId: string, hasOutageDisposition: boolean } }>('/auth/session', { signal }),
      ])
      if (signal.aborted) return
      setMayGrant(actor.data.session.hasOutageDisposition)
      setOwnAccount(actor.data.session.employeeId === id)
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
  const submitting = loading || action !== null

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
    setAction('grants')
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
      setAction(null)
    }
  }

  async function handleSavePhone(e: FormEvent) {
    e.preventDefault()
    if (!phone.trim()) {
      setError('请填写手机号')
      return
    }
    if (!await confirmAction('将 ' + employee?.displayName + ' 的手机号改为尾号 ' + phone.trim().slice(-4) + ' 的号码，后续绑定和找回密码都将使用新号码。', '确认更换手机号')) return
    setAction('phone')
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
      setAction(null)
    }
  }

  async function handleResetPassword() {
    if (!await confirmAction(employee?.displayName + ' 的原密码将失效，新的临时密码只显示一次。', '重置密码')) return
    setAction('reset')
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
      setAction(null)
    }
  }

  async function handleUnbind(event: FormEvent) {
    event.preventDefault()
    if (submitting || !employee?.miniProgramBound || !unbindReason.trim()) return
    if (!await confirmAction(
      `确认解除 ${employee.displayName}（${employee.employeeNo}）的微信绑定？所有设备将退出，原微信的待发提醒将失效。员工需使用档案手机号重新绑定，历史成绩保留。`,
      '确认解绑')) return
    setAction('unbind')
    setError('')
    setSuccess('')
    try {
      await apiFetch(`/employees/${id}/mini-program/unbind`, {
        method: 'POST',
        body: JSON.stringify({ wechatRevision: employee.wechatRevision, reason: unbindReason.trim() }),
      })
      setUnbindReason('')
      setSuccess('微信绑定已解除，员工原有会话已失效。')
      await reload()
    } catch (err) {
      setError(err instanceof Error ? err.message : '解绑失败')
      if (err instanceof ApiError && err.status === 409) {
        setUnbindReason('')
        await reload()
      }
    } finally {
      setAction(null)
    }
  }

  return (
    <div className="page">
      <header className="page-header">
        <h1>账号与权限</h1>
        <p className="page-desc">管理账号恢复方式、微信绑定和管理员权限。</p>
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
              <dt>小程序微信</dt>
              <dd>{employee.miniProgramBound ? '已绑定' : '未绑定'}</dd>
            </dl>
            {employee.hasOutageDisposition && !mayGrant ? (
              <p className="page-desc">需具备异常处置权限，才能修改该管理员的手机号、重置密码或协助解绑微信。</p>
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
                  {action === 'phone' ? '保存中…' : '保存手机号'}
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
                {action === 'reset' ? '重置中…' : '重置密码'}
              </button>
              {employee.miniProgramBound && (ownAccount ? (
                <p className="page-desc">请在小程序中通过短信验证解绑本人微信。</p>
              ) : (
                <form onSubmit={handleUnbind}>
                  <fieldset className="access-fields" disabled={submitting}>
                    <legend>协助解绑微信</legend>
                    <p className="page-desc">请先核实员工身份。原因将记入审计，请勿填写密码、验证码或手机号。</p>
                    <label>
                      解绑原因
                      <input value={unbindReason} onChange={event => setUnbindReason(event.target.value)}
                        placeholder="例如，员工更换微信并已核实身份" required maxLength={200} />
                    </label>
                    <button className="btn-danger" type="submit" disabled={!unbindReason.trim()}>
                      {action === 'unbind' ? '解绑中…' : '解除微信绑定'}
                    </button>
                  </fieldset>
                </form>
              ))}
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
                  {action === 'grants' ? '保存中…' : '保存授权'}
                </button>
              </fieldset>
            </form>
          </section>
        </div>
      )}
    </div>
  )
}
