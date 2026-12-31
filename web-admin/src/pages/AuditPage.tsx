import Dialog from '../Dialog'
import { useCallback, useState, type FormEvent } from 'react'
import { usePageLoad } from '../usePageLoad'
import { apiDownload, apiFetch } from '../api/client'
import { formatEnterpriseTime, enterpriseDateTime, ENTERPRISE_TIMEZONE } from '../formatTime'

interface AuditLog {
  id: string
  occurredAt: string
  actorEmployeeId: string | null
  actorRole?: string
  outcome?: string
  clientIp?: string
  actionType: string
  targetType: string
  targetId: string
  reason: string | null
  requestId?: string
  before?: unknown
  after?: unknown
}

interface PagedAuditLogs {
  items: AuditLog[]
  total: number
  page: number
  pageSize: number
}

interface IntegrityReport {
  valid: boolean
  checkedCount: number
  unlinkedCount?: number
  firstBrokenId: string | null
  message: string
  repairAllowed: boolean
}

export default function AuditPage() {
  const [zone, setZone] = useState(ENTERPRISE_TIMEZONE)
  const [query, setQuery] = useState(() => new URLSearchParams({ page: '1', pageSize: '50' }))
  const [logs, setLogs] = useState<AuditLog[]>([])
  const [total, setTotal] = useState(0)
  const [error, setError] = useState('')
  const [actionType, setActionType] = useState('')
  const [targetType, setTargetType] = useState('')
  const [targetId, setTargetId] = useState('')
  const [detailId, setDetailId] = useState('')
  const [exporting, setExporting] = useState(false)
  const [integrity, setIntegrity] = useState<IntegrityReport | null>(null)

  const read = useCallback(async (signal: AbortSignal) => {
    try {
      const { data, meta } = await apiFetch<PagedAuditLogs>(`/admin/audit-logs?${query}`, { signal })
      if (signal.aborted) return
      setZone(meta.timezone ?? ENTERPRISE_TIMEZONE)
      setLogs(data.items)
      setTotal(data.total)
      try {
        const integrityRes = await apiFetch<IntegrityReport>('/admin/audit-logs/integrity', { signal })
        if (!signal.aborted) setIntegrity(integrityRes.data)
      } catch {
        if (!signal.aborted) setIntegrity(null)
      }
    } catch (err) {
      if (signal.aborted) return
      setLogs([])
      setTotal(0)
      setError(err instanceof Error ? err.message : '加载审计日志失败')
    }
  }, [query])

  const { loading } = usePageLoad(read)
  const detail = logs.find(row => row.id === detailId)

  function applyFilters(action: string, type: string, id: string) {
    const params = new URLSearchParams({ page: '1', pageSize: '50' })
    if (action.trim()) params.set('actionType', action.trim())
    if (type.trim()) params.set('targetType', type.trim())
    if (id.trim()) params.set('targetId', id.trim())
    setError('')
    setDetailId('')
    setIntegrity(null)
    setQuery(params)
  }

  function handleFilter(e: FormEvent) {
    e.preventDefault()
    applyFilters(actionType, targetType, targetId)
  }

  return (
    <div className="page">
      <header className="page-header">
        <h1>审计日志</h1>
        <p className="page-desc">管理操作审计记录（共 {total} 条）</p>
      </header>

      {error && <p className="form-error" role="alert">{error}</p>}
      {!loading && !error && !integrity && <p role="alert" className="locked-banner">完整性校验暂不可用，请重新查询。</p>}
      {integrity && integrity.valid && (
        <p className="integrity-ok">哈希链完整（已校验 {integrity.checkedCount} 条）。审计日志只追加、不可改删。</p>
      )}
      {!!integrity?.unlinkedCount && <p className="integrity-banner">
        另有 {integrity.unlinkedCount} 条历史日志未入链，无法校验。
      </p>}
      {integrity && !integrity.valid && (
        <p className="integrity-banner">
          {integrity.message}
          {integrity.firstBrokenId ? `（中断记录 ${integrity.firstBrokenId}）` : ''}
          后台不能修好原日志。
        </p>
      )}

      <section className="card">
        <form className="inline-form" onSubmit={handleFilter}>
          <label>
            动作
            <input
              value={actionType}
              onChange={(e) => setActionType(e.target.value)}
              placeholder="exam.publish"
            />
          </label>
          <label>
            目标类型
            <input
              value={targetType}
              onChange={(e) => setTargetType(e.target.value)}
              placeholder="Exam"
            />
          </label>
          <label>
            目标 ID
            <input
              value={targetId}
              onChange={(e) => setTargetId(e.target.value)}
              placeholder="exam_xxx"
            />
          </label>
          <button type="submit" disabled={loading || exporting} className="btn-primary">
            筛选
          </button>
          <button type="button" disabled={loading || exporting} onClick={() => {
            setActionType(''); setTargetType(''); setTargetId('')
            applyFilters('', '', '')
          }}>清除筛选</button>
          <button type="button" disabled={exporting || loading || !logs.length}
            onClick={() => {
              setExporting(true)
              void apiDownload('/admin/audit-logs/export?' + query, 'audit.json')
                .catch(() => setError('导出审计日志失败')).finally(() => setExporting(false))
            }}>
            {exporting ? '导出中…' : '导出筛选结果（最新 50 条）'}
          </button>
        </form>
      </section>

      <section className="card">
        <h2>操作记录 <small>显示最新 {logs.length} 条 · 企业时区 {zone}</small></h2>
        {loading ? (
          <p className="stub-note">加载中…</p>
        ) : logs.length === 0 ? (
          <p className="stub-note">{error ? '加载失败，点击筛选重新查询' : actionType || targetType || targetId ? '没有匹配的记录' : '暂无审计记录'}</p>
        ) : (
          <table className="data-table">
            <thead>
              <tr>
                <th>时间</th>
                <th>操作者</th>
                <th>身份 / 来源</th>
                <th>动作</th>
                <th>执行结果</th>
                <th>目标类型</th>
                <th>目标 ID</th>
                <th>原因</th>
                <th>详情</th>
              </tr>
            </thead>
            <tbody>
              {logs.map((log) => (
                <tr key={log.id}>
                  <td className="audit-time">{enterpriseDateTime(log.occurredAt, zone).replace('T','\n')}</td>
                  <td>{log.actorEmployeeId ?? '—'}</td>
                  <td>{log.actorRole ?? '—'} · {log.clientIp ?? '—'}</td>
                  <td>{log.actionType}</td>
                  <td>{log.outcome === 'success' ? '成功' : log.outcome === 'failure' ? '失败' : log.outcome ?? '—'}</td>
                  <td>{log.targetType}</td>
                  <td>{log.targetId}</td>
                  <td>{log.reason ?? '—'}</td>
                  <td>
                    <button type="button" className="btn-text" onClick={() => setDetailId(log.id)}>
                      查看
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
        {detail && (
          <Dialog label="审计详情" onDismiss={() => setDetailId('')} busy={false}>
            <h2>审计详情</h2>
            <dl className="detail-list">
              <dt>操作</dt><dd>{detail.actionType}</dd>
              <dt>目标</dt><dd>{detail.targetType} · {detail.targetId}</dd>
              <dt>时间</dt><dd>{formatEnterpriseTime(detail.occurredAt, zone)}</dd>
              <dt>操作原因</dt><dd>{detail.reason || '未填写'}</dd>
            </dl>
            <details><summary>完整审计记录</summary><pre>{JSON.stringify(detail, null, 2)}</pre></details>
            <div className="modal-actions"><button onClick={() => setDetailId('')}>关闭</button></div>
          </Dialog>
        )}
      </section>
    </div>
  )
}
