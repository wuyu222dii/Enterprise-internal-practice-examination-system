import { usePageLoad } from '../usePageLoad'
import { confirmAction } from '../confirmAction'
import { useCallback, useState, type FormEvent } from 'react'
import { Link, useLocation } from 'react-router-dom'
import Dialog from '../Dialog'
import { ApiError, apiDownload, apiFetch, getStoredSession } from '../api/client'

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

interface PagedEmployees {
  items: EmployeeSummary[]
  total: number
  page: number
  pageSize: number
}

interface CreateEmployeeResponse {
  employee: EmployeeSummary
  temporaryPassword: string
}

interface ImportErrors {
  skippedCount: number
  skippedRows: { row: number, reason: string }[]
}

interface ImportPreview extends ImportErrors {
  validCount: number
  previewToken: string
}

interface EmployeeImportResponse extends ImportErrors {
  importedCount: number
  credentialBatchId: string | null
}

const skipReasons: Record<string, string> = {
  ORG_DUPLICATE_EMPLOYEE_NO: '工号重复',
  ORG_DUPLICATE_PHONE: '手机号重复',
  ORG_INVALID_DEPARTMENT_PATH: '部门路径不存在或部门已停用',
}

function SkippedRows({ skippedRows }: ImportErrors) {
  if (!skippedRows.length) return null
  return (
    <details open>
      <summary>跳过的行及原因</summary>
      <ul className="revision-list">{skippedRows.map(({ row, reason }) => (
        <li key={row}>第 {row} 行，{skipReasons[reason] ?? reason}</li>
      ))}</ul>
    </details>
  )
}

export default function EmployeesPage() {
  const [panel, setPanel] = useState<'editor' | 'import' | null>(null)
  const [editing, setEditing] = useState<EmployeeSummary | null>(null)
  const [paths, setPaths] = useState<string[]>([])
  const { state } = useLocation()
  const owner = getStoredSession<{ employeeId: string }>()?.employeeId
  const restored = owner && state?.owner === owner ? state?.query : null
  const [keyword, setKeyword] = useState<string>(restored?.keyword ?? '')
  const [query, setQuery] = useState<{ keyword: string, page: number }>(restored ?? { keyword: '', page: 1 })
  const [employees, setEmployees] = useState<EmployeeSummary[]>([])
  const [total, setTotal] = useState(0)
  const [error, setError] = useState('')
  const [success, setSuccess] = useState('')
  const [employeeNo, setEmployeeNo] = useState('')
  const [displayName, setDisplayName] = useState('')
  const [departmentPath, setDepartmentPath] = useState('/总公司')
  const [phone, setPhone] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [createdPassword, setCreatedPassword] = useState('')
  const [downloadState, setDownloadState] = useState<'ready' | 'busy' | 'expired' | 'downloaded'>('ready')

  const [importFile, setImportFile] = useState<File | null>(null)
  const [importing, setImporting] = useState<'template' | 'preview' | 'confirm' | null>(null)
  const [preview, setPreview] = useState<ImportPreview | null>(null)
  const [importResult, setImportResult] = useState<EmployeeImportResponse | null>(null)
  const [disablingId, setDisablingId] = useState('')

  const read = useCallback(async (signal: AbortSignal) => {
    try {
      const params = new URLSearchParams({ keyword: query.keyword, page: String(query.page), pageSize: '50' })
      const { data } = await apiFetch<PagedEmployees>(`/employees?${params}`, { signal })
      if (signal.aborted) return
      setEmployees(data.items)
      setTotal(data.total)
    } catch (err) {
      if (signal.aborted) return
      setEmployees([])
      setTotal(0)
      setError(err instanceof Error ? err.message : '加载失败')
    }
  }, [query])

  const { loading, reload } = usePageLoad(read)

  const busy = loading || submitting || !!importing || !!disablingId
  const changedName = displayName.trim() !== editing?.displayName
  const moved = departmentPath !== editing?.departmentPath
  const canSave = (changedName || moved) && !!displayName.trim() && paths.includes(departmentPath)

  function search(page: number, value = query.keyword) {
    setError('')
    setSuccess('')
    setQuery({ page, keyword: value })
  }

  async function openEditor(emp: EmployeeSummary | null) {
    setSubmitting(true)
    setError('')
    setSuccess('')
    try {
      const { data } = await apiFetch<{ path: string, status: string }[]>('/departments?format=flat')
      const active = data.filter(dept => dept.status === 'active').map(dept => dept.path)
      setPaths(active)
      setEditing(emp)
      setEmployeeNo(emp?.employeeNo ?? '')
      setDisplayName(emp?.displayName ?? '')
      setDepartmentPath(emp?.departmentPath ?? active[0] ?? '')
      setPhone('')
      setPanel('editor')
    } catch (err) {
      setError(err instanceof Error ? err.message : '读取部门失败，请重试')
    } finally {
      setSubmitting(false)
    }
  }

  async function handleSave(e: FormEvent) {
    e.preventDefault()
    if (busy || !canSave) return
    if (editing && moved && !await confirmAction(
      `确认将 ${editing.displayName}（${employeeNo}）从 ${editing.departmentPath} 调至 ${departmentPath}？已发布考试的名单和成绩保留原部门。`,
      '确认调整部门')) return
    setSubmitting(true)
    setError('')
    try {
      if (editing) {
        await apiFetch(`/employees/${editing.id}`, {
          method: 'PATCH',
          body: JSON.stringify({
            displayName: changedName ? displayName.trim() : undefined,
            departmentPath: moved ? departmentPath : undefined,
          }),
        })
        setSuccess(`已更新 ${employeeNo} 的员工档案`)
      } else {
        const { data } = await apiFetch<CreateEmployeeResponse>('/employees', {
          method: 'POST',
          body: JSON.stringify({ employeeNo, displayName, departmentPath, phone: phone.trim() }),
        })
        setCreatedPassword(data.temporaryPassword)
      }
      setPanel(null)
      setPhone('')
      await reload()
    } catch (err) {
      setError(err instanceof Error ? err.message : '保存失败')
    } finally {
      setSubmitting(false)
    }
  }

  async function downloadTemplate() {
    setImporting('template')
    setError('')
    try {
      await apiDownload('/employees/import/template', '员工导入模板.xlsx')
    } catch (err) {
      setError(err instanceof Error ? err.message : '模板下载失败')
    } finally {
      setImporting(null)
    }
  }

  function closeImport() {
    setPanel(null)
    setImportFile(null)
    setPreview(null)
    setError('')
  }

  async function handleImport(e: FormEvent) {
    e.preventDefault()
    if (!importFile || importing || preview?.validCount === 0) return
    const replacing = importResult?.credentialBatchId && downloadState === 'ready'
    const warning = replacing ? '上次凭据尚未下载，继续会替换本页的下载入口。' : ''
    if (preview && !await confirmAction(warning + `将创建 ${preview.validCount} 个员工账号，跳过 ${preview.skippedCount} 行。现有员工不会被覆盖。`, '确认导入')) return
    setImporting(preview ? 'confirm' : 'preview')
    setError('')
    try {
      const formData = new FormData()
      formData.append('file', importFile)
      if (!preview) {
        const { data } = await apiFetch<ImportPreview>('/employees/import/preview', { method: 'POST', body: formData })
        setPreview(data)
        return
      }
      formData.append('previewToken', preview.previewToken)
      const { data } = await apiFetch<EmployeeImportResponse>('/employees/import', { method: 'POST', body: formData })
      closeImport()
      setImportResult(data)
      setDownloadState('ready')
      await reload()
    } catch (err) {
      if (err instanceof ApiError && err.status === 409) setPreview(null)
      setError(err instanceof Error ? err.message : '导入失败')
    } finally {
      setImporting(null)
    }
  }

  async function downloadCredentials(batchId: string) {
    setError('')
    setDownloadState('busy')
    try {
      await apiDownload(`/employees/credential-batches/${batchId}/download`, `credentials-${batchId}.xlsx`)
      setDownloadState('downloaded')
    } catch (err) {
      if (err instanceof ApiError && err.status === 410) {
        setDownloadState('expired')
      } else {
        setDownloadState('ready')
        setError(err instanceof Error ? err.message : '凭据下载失败')
      }
    }
  }

  async function changeStatus(emp: EmployeeSummary) {
    const disabling = emp.status === 'active'
    const message = disabling
      ? `确定停用「${emp.displayName}」？所有设备将立即退出。历史记录保留，进行中的考试到期后按已保存答案交卷。`
      : `确定重新启用「${emp.displayName}」？`
    if (!await confirmAction(message, disabling ? '停用账号' : '启用账号')) return
    setDisablingId(emp.id)
    setError('')
    try {
      await apiFetch(`/employees/${emp.id}`, {
        method: 'PATCH',
        body: JSON.stringify({ status: disabling ? 'disabled' : 'active' }),
      })
      await reload()
    } catch (err) {
      setError(err instanceof Error ? err.message : '账号状态更新失败')
    } finally {
      setDisablingId('')
    }
  }

  return (
    <div className="page">
      <header className="page-header">
        <h1>员工管理</h1>
        <p className="page-desc">管理企业成员、账号状态和管理员权限。</p>
        <div className="page-actions">
          <button disabled={busy || downloadState === 'busy'} onClick={() => { setSuccess(''); setError(''); setPanel('import') }}>批量导入</button>
          <button className="btn-primary" disabled={busy} onClick={() => openEditor(null)}>新建员工</button>
        </div>
      </header>

      {error && !panel && <p className="form-error" role="alert">{error}</p>}
      {success && <p className="form-success" role="status">{success}</p>}
      {createdPassword && (
        <p className="form-success" role="status">
          员工已创建。临时密码仅显示一次，请通过安全渠道交付员工。<strong>{createdPassword}</strong>
          <button className="btn-text" type="button" onClick={() => setCreatedPassword('')}>关闭</button>
        </p>
      )}
      {importResult && (
        <section className="card">
          <h2>已建档 {importResult.importedCount} 人，跳过 {importResult.skippedCount} 行</h2>
          <SkippedRows {...importResult} />
          {importResult.credentialBatchId && (downloadState === 'downloaded'
            ? <p role="status">已下载一次性凭据，请妥善保管。无法再次下载。</p>
            : downloadState === 'expired'
            ? <p>凭据包已失效。遗失或过期后请逐人重置密码。</p>
            : <>
              <p>仅本次导入人可在生成后 24 小时内下载一次。离开本页前请妥善保存。</p>
              <button className="btn-primary" type="button" disabled={!!importing || downloadState === 'busy'}
                onClick={() => downloadCredentials(importResult.credentialBatchId!)}>
                {downloadState === 'busy' ? '下载中…' : '下载一次性凭据'}
              </button>
            </>
          )}
        </section>
      )}

      {panel === 'import' && <Dialog label="批量导入" onDismiss={closeImport} busy={busy} error={error}>
        <h2>批量导入</h2>
        <p className="page-desc">按模板填写工号、姓名、完整部门路径和 11 位手机号。保留原表头，上传 .xlsx 文件。</p>
        <form className="stack-form" onSubmit={handleImport}>
          <button type="button" disabled={busy} onClick={downloadTemplate}>
            {importing === 'template' ? '下载中…' : '下载员工导入模板'}
          </button>
          <label>
            Excel 文件
            <input
              type="file"
              accept=".xlsx"
              disabled={busy}
              onChange={(e) => { setImportFile(e.target.files?.[0] ?? null); setPreview(null); setError('') }}
              required
            />
          </label>
          {preview && (
            <div role="status">
              <strong>可建档 {preview.validCount} 人，跳过 {preview.skippedCount} 行</strong>
              <p className="page-desc">{preview.validCount ? '请核对后确认导入，当前尚未创建账号。' : '没有可建档的员工，请检查文件后重新上传。'}</p>
              <SkippedRows {...preview} />
            </div>
          )}
          <div className="modal-actions">
            <button type="button" disabled={busy} onClick={closeImport}>取消</button>
            <button type="submit" className="btn-primary" disabled={busy || !importFile || preview?.validCount === 0 || downloadState === 'busy'}>
              {importing === 'preview' ? '校验中…' : importing === 'confirm' ? '导入中…' : preview ? '确认导入' : '校验并预览'}
            </button>
          </div>
        </form>
      </Dialog>}

      {panel === 'editor' && <Dialog label={editing ? '编辑员工' : '新建员工'} onDismiss={() => { setPanel(null); setError('') }} busy={busy} error={error}>
        <h2>{editing ? '编辑员工' : '新建员工'}</h2>
        <form className="stack-form" onSubmit={handleSave}>
          <label>
            员工号
            <input
              type="text"
              value={employeeNo}
              readOnly={!!editing}
              maxLength={50}
              onChange={(e) => setEmployeeNo(e.target.value)}
              required
            />
          </label>
          <label>
            姓名
            <input
              type="text"
              value={displayName}
              maxLength={100}
              onChange={(e) => setDisplayName(e.target.value)}
              required
            />
          </label>
          <label>
            部门路径
            <select value={departmentPath} onChange={(e) => setDepartmentPath(e.target.value)} required>
              {!paths.includes(departmentPath) && <option value="" disabled>请选择已启用的部门</option>}
              {paths.map(path => <option key={path} value={path}>{path}</option>)}
            </select>
          </label>
          {editing ? <p className="field-hint">员工号不可更改。请在账号设置中修改档案手机号。</p> : <label>
            手机
            <input
              type="tel"
              required
              maxLength={11}
              pattern="[0-9]{11}"
              placeholder="11 位档案手机号"
              value={phone}
              onChange={(e) => setPhone(e.target.value)}
            />
          </label>}
          <div className="modal-actions">
            <button type="button" disabled={busy} onClick={() => { setPanel(null); setError('') }}>取消</button>
            <button type="submit" className="btn-primary" disabled={busy || !canSave}>
              {submitting ? '保存中…' : editing ? '保存修改' : '创建'}
            </button>
          </div>
        </form>
      </Dialog>}

      <section className="card master-list">
        <h2>员工列表 <small>共 {total} 人</small></h2>
        <form className="inline-form" onSubmit={event => { event.preventDefault(); search(1, keyword.trim()) }}>
          <label>工号或姓名<input placeholder="输入工号或姓名" type="search" value={keyword} onChange={event => setKeyword(event.target.value)} /></label>
          <button className="btn-secondary" disabled={busy}>查询</button>
          {(keyword || query.keyword) && <button type="button" className="btn-text" disabled={busy} onClick={() => { setKeyword(''); search(1, '') }}>清除筛选</button>}
          <div className="compact-page">
          <button type="button" className="btn-secondary" disabled={busy || query.page <= 1}
            onClick={() => search(query.page - 1)}>上一页</button>
          <span>第 {query.page} / {Math.max(1, Math.ceil(total / 50))} 页</span>
          <button type="button" className="btn-secondary" disabled={busy || query.page * 50 >= total}
            onClick={() => search(query.page + 1)}>下一页</button>
          </div>
        </form>
        {loading ? (
          <p>加载中…</p>
        ) : (
          <table className="data-table">
            <thead>
              <tr>
                <th>员工号</th>
                <th>姓名</th>
                <th>部门</th>
                <th>手机</th>
                <th>状态</th>
                <th>账号权限</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              {employees.map((emp) => (
                <tr key={emp.id}>
                  <td>{emp.employeeNo}</td>
                  <td>{emp.displayName}</td>
                  <td>{emp.departmentPath}</td>
                  <td>{emp.phoneMasked || '未登记'}</td>
                  <td><span className={emp.status === 'active' ? 'badge ok' : 'badge'}>{emp.status === 'active' ? '启用' : '停用'}</span></td>
                  <td>{emp.isAdmin ? (emp.hasOutageDisposition ? '管理员 · 可处置故障' : '管理员') : '员工'}</td>
                  <td>
                    <button type="button" className="btn-text" disabled={busy} onClick={() => openEditor(emp)}>编辑</button>
                    {' · '}
                    <Link to={`/employees/${emp.id}/account`} state={{ owner, query }}>账号设置</Link>
                    {' · '}
                    <button type="button" className={emp.status === 'active' ? 'btn-text danger' : 'btn-text'} disabled={busy}
                      onClick={() => changeStatus(emp)}>
                      {disablingId === emp.id ? '处理中…' : emp.status === 'active' ? '停用' : '启用'}
                    </button>
                  </td>
                </tr>
              ))}
              {employees.length === 0 && (
                <tr>
                  <td colSpan={7}>{error ? '列表未加载，请重新查询' : query.keyword ? '没有匹配的员工，请清除筛选或更换关键字' : '暂无员工，可新建员工或批量导入'}</td>
                </tr>
              )}
            </tbody>
          </table>
        )}
      </section>
    </div>
  )
}
