import Dialog from '../Dialog'
import { useEffect, useRef, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { apiFetch } from '../api/client'
import { FiveDomainStatus } from '../FiveDomainStatus'
import { ENTERPRISE_TIMEZONE, enterpriseDateTime, formatEnterpriseTime } from '../formatTime'
import { copyExam, type ExamSummary } from '../api/exams'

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

  const [filter, setFilter] = useState('')
  const [copying, setCopying] = useState('')
  const navigate = useNavigate()
  const revisionsRequest = useRef(0)
  const [refresh, setRefresh] = useState(0)

  function changePage(next: number) {
    setLoading(true)
    setError('')
    setPage(next)
  }

  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    const query = new URLSearchParams({ page: String(page), pageSize: '50' })
    if (filter.trim()) query.set('keyword', filter.trim())
    apiFetch<PagedExams>(`/admin/exams?${query}`, { signal })
      .then(({ data, meta }) => {
        if (signal.aborted) return
        setTimeZone(meta.timezone)
        setExams(data.items)
        setTotal(data.total)
      })
      .catch(err => {
        if (signal.aborted) return
        setTotal(0)
        setExams([])
        setError(err instanceof Error ? err.message : '加载考试列表失败')
      })
      .finally(() => { if (!signal.aborted) setLoading(false) })
    return () => controller.abort()
  }, [page, refresh, filter])

  function search(value: string) {
    setFilter(value)
    setSuccess('')
    changePage(1)
  }

  async function duplicate(id: string) {
    if (copying) return
    setCopying(id)
    setError('')
    setSuccess('')
    try {
      const next = await copyExam(id)
      navigate(`/exams/${next}/wizard`)
    } catch (err) {
      setError(err instanceof Error ? err.message : '复制失败，请重试。')
    } finally {
      setCopying('')
    }
  }

  function openCancel(exam: ExamRow) {
    setCancelTarget(exam)
    setEmployeeVisibleReason('')
    setInternalReason('')
    setError('')
  }

  async function openRevise(exam: ExamRow) {
    const request = ++revisionsRequest.current
    setRevisions([])
    setReviseTarget(exam)
    setReviseBody(exam.description ?? '')
    setError('')
    setSuccess('')
    try {
      const { data } = await apiFetch<DescriptionRevision[]>(
        `/admin/exams/${exam.id}/description-revisions`,
      )
      if (request === revisionsRequest.current) setRevisions(data)
    } catch {
      if (request === revisionsRequest.current) setError('无法加载修订历史，请重新打开查看。')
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
        <p className="page-desc">复制考试会新建独立草稿。需要关联原考试时，请从成绩报表安排补考。</p>
      </header>

      {error && <p className="form-error" role="alert">{error}</p>}
      {success && <p className="form-success" role="status">{success}</p>}

      <section className="card">
        <div className="filter-box">
          <h2>考试列表 <small>共 {total} 场</small></h2>
          <input type="search" placeholder="搜索考试名或考试码" aria-label="搜索全部考试" value={filter} onChange={e => search(e.target.value)} />
          {filter && <button type="button" className="btn-text" onClick={() => search('')}>清除筛选</button>}
          {error && <button onClick={() => { setError(''); setLoading(true); setRefresh(value => value + 1) }}>刷新</button>}
          <Link to="/exams/wizard" className="btn-primary">创建考试</Link>
        </div>
        {loading ? (
          <p>加载中…</p>
        ) : exams.length === 0 ? (
          <p className="page-desc">{error ? '考试列表未加载' : filter.trim() ? '未找到匹配考试。' : '暂无考试，点击「创建考试」开始配置。'}</p>
        ) : (
          <table className="data-table exams-table">
            <thead>
              <tr>
                <th>标题</th>
                <th>考试码</th>
                <th>考试状态</th>
                <th>开卷窗口 <small>{timeZone || ENTERPRISE_TIMEZONE}</small></th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              {exams.map((exam) => (
                <tr key={exam.id}>
                  <td>
                    <strong>{exam.title}</strong>
                    {exam.makeupOf && <Link className="sub-line" to={`/scores?examId=${exam.makeupOf}&view=coverage`}>补考 · 查看原场达标情况</Link>}
                    {exam.reviewRequired && <p className="sub-line danger">需核对 · {exam.reviewReason}</p>}
                  </td>
                  <td className="exam-code">{exam.examCode || '—'}</td>
                  <td>
                    <FiveDomainStatus
                      lifecycle={exam.lifecycle}
                      runStatus={exam.runStatus}
                      resultState={exam.resultState}
                      resultLocked={exam.resultLocked}
                    />
                  </td>
                  <td>
                    <div className="window">开始　{enterpriseDateTime(exam.openStartAt, timeZone || ENTERPRISE_TIMEZONE).replace('T', ' ') || '未设置'}</div>
                    <div className="window">停止　{enterpriseDateTime(exam.stopAttemptAt, timeZone || ENTERPRISE_TIMEZONE).replace('T', ' ') || '未设置'}</div>
                  </td>
                  <td>
                    <button type="button" className="btn-text" onClick={() => void duplicate(exam.id)} disabled={!!copying}>
                      {copying === exam.id ? '复制中…' : '复制考试'}
                    </button>
                    <br />
                    {exam.lifecycle === 'draft' && (
                      <Link to={`/exams/${exam.id}/wizard`}>继续配置</Link>
                    )}
                    {isPublished(exam) && exam.lifecycle !== 'cancelled' && (
                      <>
                        <button type="button" className="btn-text" onClick={() => void openRevise(exam)}>
                          修订说明
                        </button>
                        <br />
                      </>
                    )}
                    {isPublished(exam) && (
                      <>
                        <Link to={`/monitor?examId=${exam.id}`}>监控</Link>
                        {' · '}
                        <Link to={`/scores?examId=${exam.id}`}>成绩</Link>
                        {exam.lifecycle === 'ended' && !exam.resultLocked && (
                          <><br /><Link to={`/scores?examId=${exam.id}&view=coverage`}>达标与补考</Link></>
                        )}
                      </>
                    )}
                    {exam.lifecycle !== 'cancelled' && exam.lifecycle !== 'draft' && (
                      <>
                        <br />
                        <button
                          type="button"
                          className="btn-text danger"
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
        <Dialog label="修订考试说明" onDismiss={() => setReviseTarget(null)} busy={revising} error={error}>
            <h2>修订考试说明</h2>
            <p><strong>{reviseTarget.title}</strong></p>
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
        </Dialog>
      )}

      {cancelTarget && (
        <Dialog label="取消整场考试" onDismiss={() => setCancelTarget(null)} busy={!!cancellingId} error={error}>
            <h2>取消整场考试</h2>
            <p><strong>{cancelTarget.title}</strong>　{cancelTarget.examCode}</p>
            <p className="page-desc">取消整场考试后不可恢复，现有记录只作历史保留。请分别填写员工可见说明与内部原因。</p>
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
                className="btn-danger"
                onClick={() => void handleCancel()}
                disabled={Boolean(cancellingId)}
              >
                {cancellingId ? '取消中…' : '确认取消'}
              </button>
            </div>
        </Dialog>
      )}
    </div>
  )
}
