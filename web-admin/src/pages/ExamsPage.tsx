import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { apiFetch } from '../api/client'
import { FiveDomainStatus } from '../FiveDomainStatus'
import { formatEnterpriseTime } from '../formatTime'
import type { ExamSummary } from '../api/exams'

interface ExamRow extends ExamSummary {
  description: string | null
  openStartAt: string | null
  stopAttemptAt: string | null
  publishedVersionId: string | null
  examCode?: string | null
}

interface DescriptionRevision {
  id: string
  body: string | null
  actorEmployeeId?: string | null
  createdAt: string
}

interface PagedExams {
  items: ExamRow[]
  total: number
  page: number
  pageSize: number
}

export default function ExamsPage() {
  const [exams, setExams] = useState<ExamRow[]>([])
  const [total, setTotal] = useState(0)
  const [page, setPage] = useState(1)
  const [timeZone, setTimeZone] = useState<string>()
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [success, setSuccess] = useState('')
  const [cancellingId, setCancellingId] = useState('')
  const [cancelTarget, setCancelTarget] = useState<ExamRow | null>(null)
  const [employeeVisibleReason, setEmployeeVisibleReason] = useState('')
  const [internalReason, setInternalReason] = useState('')
  const [reviseTarget, setReviseTarget] = useState<ExamRow | null>(null)
  const [reviseBody, setReviseBody] = useState('')
  const [revisions, setRevisions] = useState<DescriptionRevision[]>([])
  const [revising, setRevising] = useState(false)

  const [refresh, setRefresh] = useState(0)

  function changePage(next: number) {
    setLoading(true)
    setError('')
    setPage(next)
  }

  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    apiFetch<PagedExams>(`/admin/exams?page=${page}&pageSize=50`, { signal })
      .then(({ data, meta }) => {
        if (signal.aborted) return
        setTimeZone(meta.timezone)
        setExams(data.items)
        setTotal(data.total)
      })
      .catch(err => { if (!signal.aborted) setError(err instanceof Error ? err.message : '加载考试列表失败') })
      .finally(() => { if (!signal.aborted) setLoading(false) })
    return () => controller.abort()
  }, [page, refresh])

  function openCancel(exam: ExamRow) {
    setCancelTarget(exam)
    setEmployeeVisibleReason('')
    setInternalReason('')
    setError('')
  }

  async function openRevise(exam: ExamRow) {
    setReviseTarget(exam)
    setReviseBody(exam.description ?? '')
    setError('')
    setSuccess('')
    try {
      const { data } = await apiFetch<DescriptionRevision[]>(
        `/admin/exams/${exam.id}/description-revisions`,
      )
      setRevisions(data)
    } catch {
      setRevisions([])
    }
  }

  async function handleRevise() {
    if (!reviseTarget) return
    setRevising(true)
    setError('')
    setSuccess('')
    try {
      await apiFetch(`/admin/exams/${reviseTarget.id}`, {
        method: 'PATCH',
        body: JSON.stringify({ description: reviseBody }),
      })
      setSuccess('考试说明已修订')
      setReviseTarget(null)
      setLoading(true)
      setRefresh(value => value + 1)
    } catch (err) {
      setError(err instanceof Error ? err.message : '修订失败')
    } finally {
      setRevising(false)
    }
  }

  async function handleCancel() {
    if (!cancelTarget) return
    if (!employeeVisibleReason.trim() || !internalReason.trim()) {
      setError('员工可见原因与内部原因均为必填')
      return
    }
    setCancellingId(cancelTarget.id)
    setError('')
    try {
      await apiFetch(`/admin/exams/${cancelTarget.id}/cancel`, {
        method: 'POST',
        body: JSON.stringify({
          employeeVisibleReason: employeeVisibleReason.trim(),
          internalReason: internalReason.trim(),
        }),
      })
      setCancelTarget(null)
      setLoading(true)
      setRefresh(value => value + 1)
    } catch (err) {
      setError(err instanceof Error ? err.message : '取消失败')
    } finally {
      setCancellingId('')
    }
  }

  function isPublished(exam: ExamRow) {
    return Boolean(exam.publishedVersionId) && exam.lifecycle !== 'draft'
  }

  return (
    <div className="page">
      <header className="page-header">
        <h1>考试管理</h1>
        <p className="page-desc">考试列表、创建向导、发布后说明修订与整场取消</p>
      </header>

      {error && <p className="form-error">{error}</p>}
      {success && <p className="form-success">{success}</p>}

      <section className="card">
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 16 }}>
          <h2 style={{ margin: 0 }}>考试列表</h2>
          <Link to="/exams/wizard" className="btn-primary" style={{ textDecoration: 'none' }}>
            创建考试
          </Link>
        </div>

        {loading ? (
          <p>加载中…</p>
        ) : exams.length === 0 ? (
          <p className="page-desc">暂无考试，点击「创建考试」开始配置。</p>
        ) : (
          <table className="data-table">
            <thead>
              <tr>
                <th>标题</th>
                <th>考试码</th>
                <th>五域状态</th>
                <th>开放时间</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              {exams.map((exam) => (
                <tr key={exam.id}>
                  <td>
                    {exam.title}
                    {exam.reviewRequired && <p className="locked-banner">需核对 · {exam.reviewReason}</p>}
                  </td>
                  <td>{exam.examCode || '—'}</td>
                  <td>
                    <FiveDomainStatus
                      lifecycle={exam.lifecycle}
                      runStatus={exam.runStatus}
                      resultState={exam.resultState}
                      resultLocked={exam.resultLocked}
                    />
                  </td>
                  <td>
                    <div>{formatEnterpriseTime(exam.openStartAt, timeZone)}</div>
                    <div>停止新开卷 {formatEnterpriseTime(exam.stopAttemptAt, timeZone)}</div>
                  </td>
                  <td>
                    {exam.lifecycle === 'draft' && (
                      <Link to={`/exams/${exam.id}/wizard`}>继续配置</Link>
                    )}
                    {isPublished(exam) && exam.lifecycle !== 'cancelled' && (
                      <>
                        <button type="button" className="btn-text" onClick={() => void openRevise(exam)}>
                          修订说明
                        </button>
                        {' · '}
                      </>
                    )}
                    {isPublished(exam) && (
                      <>
                        <Link to={`/monitor?examId=${exam.id}`}>监控</Link>
                        {' · '}
                        <Link to={`/scores?examId=${exam.id}`}>成绩</Link>
                      </>
                    )}
                    {exam.lifecycle !== 'cancelled' && exam.lifecycle !== 'draft' && (
                      <>
                        {' · '}
                        <button
                          type="button"
                          className="btn-text"
                          disabled={cancellingId === exam.id}
                          onClick={() => openCancel(exam)}
                        >
                          {cancellingId === exam.id ? '取消中…' : '取消整场'}
                        </button>
                      </>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
        {!loading && total > 50 && (
          <div className="inline-form">
            <button type="button" className="btn-secondary" onClick={() => changePage(page - 1)} disabled={page === 1}>上一页</button>
            <span>第 {page} / {Math.ceil(total / 50)} 页，共 {total} 条</span>
            <button type="button" className="btn-secondary" onClick={() => changePage(page + 1)} disabled={page * 50 >= total}>下一页</button>
          </div>
        )}
      </section>

      {reviseTarget && (
        <div className="modal-overlay" role="dialog" aria-modal="true">
          <div className="modal-card">
            <h2>修订考试说明</h2>
            <p className="page-desc">
              已发布考试只能改说明，规则、人员与时间窗口不可改。修订写入审计与修订史。
            </p>
            <label className="field">
              考试说明
              <textarea
                rows={5}
                value={reviseBody}
                onChange={(e) => setReviseBody(e.target.value)}
              />
            </label>
            {revisions.length > 0 && (
              <div>
                <h3>修订史</h3>
                <ul className="revision-list">
                  {revisions.map((row) => (
                    <li key={row.id}>
                      <span>{formatEnterpriseTime(row.createdAt, timeZone)}</span>
                      <p>{row.body || '（空）'}</p>
                    </li>
                  ))}
                </ul>
              </div>
            )}
            <div className="modal-actions">
              <button
                type="button"
                className="btn-secondary"
                onClick={() => setReviseTarget(null)}
                disabled={revising}
              >
                返回
              </button>
              <button
                type="button"
                className="btn-primary"
                onClick={() => void handleRevise()}
                disabled={revising}
              >
                {revising ? '保存中…' : '保存说明'}
              </button>
            </div>
          </div>
        </div>
      )}

      {cancelTarget && (
        <div className="modal-overlay" role="dialog" aria-modal="true">
          <div className="modal-card">
            <h2>取消整场考试</h2>
            <p className="page-desc">取消不可逆。请分别填写员工可见说明与内部原因。</p>
            <label className="field">
              员工可见原因（必填）
              <textarea
                rows={3}
                value={employeeVisibleReason}
                onChange={(e) => setEmployeeVisibleReason(e.target.value)}
              />
            </label>
            <label className="field">
              内部原因（必填）
              <textarea
                rows={3}
                value={internalReason}
                onChange={(e) => setInternalReason(e.target.value)}
              />
            </label>
            <div className="modal-actions">
              <button
                type="button"
                className="btn-secondary"
                onClick={() => setCancelTarget(null)}
                disabled={Boolean(cancellingId)}
              >
                返回
              </button>
              <button
                type="button"
                className="btn-primary"
                onClick={() => void handleCancel()}
                disabled={Boolean(cancellingId)}
              >
                {cancellingId ? '取消中…' : '确认取消'}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  )
}
