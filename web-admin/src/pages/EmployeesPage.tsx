import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { API_BASE, ApiError, apiDownload, apiFetch, getToken } from '../api/client'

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

interface EmployeeImportResponse {
  batchId: string
  importedCount: number
  skippedCount: number
  credentialBatchId: string | null
  skippedRows: { row: number, reason: string }[]
}

const skipReasons: Record<string, string> = {
  ORG_DUPLICATE_EMPLOYEE_NO: '工号重复',
  ORG_DUPLICATE_PHONE: '手机号重复',
  ORG_INVALID_DEPARTMENT_PATH: '部门路径不存在或部门已停用',
}

export default function EmployeesPage() {
  const [employees, setEmployees] = useState<EmployeeSummary[]>([])
  const [total, setTotal] = useState(0)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [employeeNo, setEmployeeNo] = useState('')
  const [displayName, setDisplayName] = useState('')
  const [departmentPath, setDepartmentPath] = useState('/总公司')
  const [phone, setPhone] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [createdPassword, setCreatedPassword] = useState('')
  const [downloadState, setDownloadState] = useState<'ready' | 'busy' | 'expired'>('ready')

  const [importFile, setImportFile] = useState<File | null>(null)
  const [importing, setImporting] = useState(false)
  const [importResult, setImportResult] = useState<EmployeeImportResponse | null>(null)
  const [disablingId, setDisablingId] = useState('')

  const load = useCallback(async () => {
    try {
      const { data } = await apiFetch<PagedEmployees>('/employees?page=1&pageSize=50')
      setEmployees(data.items)
      setTotal(data.total)
    } catch (err) {
      setError(err instanceof Error ? err.message : '加载失败')
    } finally {
      setLoading(false)
    }
  }, [])

  useEffect(() => {
    load()
  }, [load])

  async function handleCreate(e: FormEvent) {
    e.preventDefault()
    setSubmitting(true)
    setError('')
    setCreatedPassword('')
    try {
      const { data } = await apiFetch<CreateEmployeeResponse>('/employees', {
        method: 'POST',
        body: JSON.stringify({
          employeeNo,
          displayName,
          departmentPath,
          phone: phone.trim(),
        }),
      })
      setCreatedPassword(data.temporaryPassword)
      setEmployeeNo('')
      setDisplayName('')
      setPhone('')
      await load()
    } catch (err) {
      setError(err instanceof Error ? err.message : '创建失败')
    } finally {
      setSubmitting(false)
    }
  }

  async function handleImport(e: FormEvent) {
    e.preventDefault()
    if (!importFile) return
    const replacing = importResult?.credentialBatchId && downloadState === 'ready'
    const warning = replacing ? '上次凭据尚未下载，继续会替换本页的下载入口。' : ''
    if (!window.confirm(warning + '确认导入有效员工？重复、缺失信息或部门无效的行将跳过。')) return
    setImporting(true)
    setError('')
    try {
      const formData = new FormData()
      formData.append('file', importFile)
      const token = getToken()
      const response = await fetch(`${API_BASE}/employees/import`, {
        method: 'POST',
        headers: token ? { Authorization: `Bearer ${token}` } : {},
        body: formData,
      })
      if (!response.ok) {
        const body = await response.json().catch(() => ({}))
        throw new Error(body?.error?.message ?? `导入失败 (${response.status})`)
      }
      const json = await response.json()
      setImportResult(json.data as EmployeeImportResponse)
      setDownloadState('ready')
      setImportFile(null)
      await load()
    } catch (err) {
      setError(err instanceof Error ? err.message : '导入失败')
    } finally {
      setImporting(false)
    }
  }

  async function downloadCredentials(batchId: string) {
    setError('')
    setDownloadState('busy')
    try {
      await apiDownload(`/employees/credential-batches/${batchId}/download`, `credentials-${batchId}.xlsx`)
      setDownloadState('expired')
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
    if (!window.confirm(message)) return
    setDisablingId(emp.id)
    setError('')
    try {
      await apiFetch(`/employees/${emp.id}`, {
        method: 'PATCH',
        body: JSON.stringify({ status: disabling ? 'disabled' : 'active' }),
      })
      await load()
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
        <p className="page-desc">员工列表、创建与批量导入</p>
      </header>

      {error && <p className="form-error">{error}</p>}
      {createdPassword && (
        <p className="form-success">
          员工已创建。临时密码仅显示一次，请通过安全渠道交付员工。<strong>{createdPassword}</strong>
          <button className="btn-text" type="button" onClick={() => setCreatedPassword('')}>关闭</button>
        </p>
      )}
      {importResult && (
        <section className="card">
          <h2>已建档 {importResult.importedCount} 人，跳过 {importResult.skippedCount} 人</h2>
          {importResult.skippedRows.length > 0 && (
            <details><summary>查看跳过的行及原因</summary>
              <ul>{importResult.skippedRows.map(({ row, reason }) => (
                <li key={row}>第 {row} 行，{skipReasons[reason] ?? reason}</li>
              ))}</ul>
            </details>
          )}
          {importResult.credentialBatchId && (downloadState === 'expired'
            ? <p>凭据包已失效。遗失或过期后请逐人重置密码。</p>
            : <>
              <p>仅本次导入人可在生成后 24 小时内下载一次。离开本页前请妥善保存。</p>
              <button className="btn-primary" type="button" disabled={importing || downloadState === 'busy'}
                onClick={() => downloadCredentials(importResult.credentialBatchId!)}>
                {downloadState === 'busy' ? '下载中…' : '下载一次性凭据'}
              </button>
            </>
          )}
        </section>
      )}

      <section className="card">
        <h2>批量导入</h2>
        <p className="page-desc">.xlsx 首行依次填写 employeeNo、displayName、departmentPath、phone。四列均必填，部门使用从根节点开始的完整路径。</p>
        <form className="inline-form" onSubmit={handleImport}>
          <label>
            Excel 文件
            <input
              type="file"
              accept=".xlsx"
              onChange={(e) => setImportFile(e.target.files?.[0] ?? null)}
              required
            />
          </label>
          <button type="submit" className="btn-primary" disabled={importing || !importFile || downloadState === 'busy'}>
            {importing ? '导入中…' : '上传导入'}
          </button>
        </form>
      </section>

      <section className="card">
        <h2>新建员工</h2>
        <form className="inline-form" onSubmit={handleCreate}>
          <label>
            员工号
            <input
              type="text"
              value={employeeNo}
              onChange={(e) => setEmployeeNo(e.target.value)}
              required
            />
          </label>
          <label>
            姓名
            <input
              type="text"
              value={displayName}
              onChange={(e) => setDisplayName(e.target.value)}
              required
            />
          </label>
          <label>
            部门路径
            <input
              type="text"
              value={departmentPath}
              onChange={(e) => setDepartmentPath(e.target.value)}
              required
            />
          </label>
          <label>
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
          </label>
          <button type="submit" className="btn-primary" disabled={submitting}>
            {submitting ? '创建中…' : '创建'}
          </button>
        </form>
      </section>

      <section className="card">
        <h2>员工列表（共 {total} 人）</h2>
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
                <th>管理员</th>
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
                  <td>{emp.status === 'active' ? '启用' : '停用'}</td>
                  <td>{emp.isAdmin ? '是' : '否'}</td>
                  <td>
                    <Link to={`/employees/${emp.id}/account`}>账号设置</Link>
                    {' · '}
                    <button type="button" className="btn-text" disabled={disablingId === emp.id}
                      onClick={() => changeStatus(emp)}>
                      {disablingId === emp.id ? '处理中…' : emp.status === 'active' ? '停用' : '启用'}
                    </button>
                  </td>
                </tr>
              ))}
              {employees.length === 0 && (
                <tr>
                  <td colSpan={7}>暂无员工</td>
                </tr>
              )}
            </tbody>
          </table>
        )}
      </section>
    </div>
  )
}
