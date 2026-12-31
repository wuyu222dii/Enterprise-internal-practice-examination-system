import { confirmAction } from '../confirmAction'
import { useEffect, useState, type FormEvent } from 'react'
import { Link, useParams, useSearchParams } from 'react-router-dom'
import { apiFetch } from '../api/client'
import { attemptStatusLabel, type AdminAttempt } from '../api/exams'
import { formatEnterpriseTime } from '../formatTime'

interface PaperOption {
  key: string
  text: string
}

interface PaperItem {
  itemId: string
  order?: number
  type?: string
  stem?: string
  options?: PaperOption[]
  employeeAnswer?: string[]
  standardAnswer?: string[]
}

interface AttemptDetail extends AdminAttempt {
  resultLocked: boolean
  lifecycle: string
  paper?: {
    items: PaperItem[]
  }
}

const TYPE_LABELS: Record<string, string> = {
  singleChoice: '单选',
  multipleChoice: '多选',
  trueFalse: '判断',
  essay: '解答题',
}

export default function AttemptDetailPage() {
  const { examId, attemptId } = useParams<{ examId: string; attemptId: string }>()
  const [params] = useSearchParams()
  const [timeZone, setTimeZone] = useState<string>()
  const [detail, setDetail] = useState<AttemptDetail | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [success, setSuccess] = useState('')
  const [employeeReason, setEmployeeReason] = useState('')
  const [internalReason, setInternalReason] = useState('')
  const [voiding, setVoiding] = useState(false)

  const [refresh, setRefresh] = useState(0)

  useEffect(() => {
    if (!examId || !attemptId) return
    const controller = new AbortController()
    const { signal } = controller
    apiFetch<AttemptDetail>(`/admin/exams/${examId}/attempts/${attemptId}`, { signal })
      .then(({ data, meta }) => {
        if (signal.aborted) return
        setTimeZone(meta.timezone)
        setDetail(data)
      })
      .catch(err => {
        if (signal.aborted) return
        setDetail(null)
        setError(err instanceof Error ? err.message : '加载尝试详情失败')
      })
      .finally(() => { if (!signal.aborted) setLoading(false) })
    return () => controller.abort()
  }, [examId, attemptId, refresh])

  const canVoid = detail && detail.attemptId === attemptId && !detail.voided && !detail.resultLocked && detail.lifecycle !== 'cancelled'
    && ['inProgress', 'completed'].includes(detail.attemptStatus)
  const back = new URLSearchParams({ examId: examId ?? '', page: params.get('page') ?? '1' })
  if (detail && params.get('employeeId') === detail.employeeId) back.set('employeeId', detail.employeeId)

  async function handleVoid(e: FormEvent) {
    e.preventDefault()
    if (!examId || !attemptId || !canVoid || voiding) return
    if (!employeeReason.trim() || !internalReason.trim()) {
      setError('请分别填写员工可见原因和内部原因')
      return
    }
    if (!await confirmAction(`确认作废员工 ${detail.employeeId} 的第 ${detail.attemptNumber} 次尝试？作废后保留原试卷、答案和得分，立即重算成绩并返还一次机会。返还不会延长开放时间，也不会覆盖其他通过记录。`, '作废本次作答')) return
    setVoiding(true)
    setError('')
    setSuccess('')
    try {
      await apiFetch(`/admin/exams/${examId}/attempts/${attemptId}/void`, {
        method: 'POST',
        body: JSON.stringify({
          employeeVisibleReason: employeeReason.trim(),
          internalReason: internalReason.trim(),
        }),
      })
      setSuccess('尝试已作废，已返还一次机会并重新计算成绩。')
      setEmployeeReason('')
      setInternalReason('')
      setLoading(true)
      setDetail(null)
      setRefresh(value => value + 1)
    } catch (err) {
      setError(err instanceof Error ? err.message : '作废失败')
    } finally {
      setVoiding(false)
    }
  }

  const items = detail?.paper?.items ?? []

  return (
    <div className="page">
      <header className="page-header">
        <h1>作答详情{detail && ' · 第 ' + detail.attemptNumber + ' 次'}</h1>
        <p className="page-desc">考试 {examId} · 尝试 {attemptId}</p>
        <div className="page-actions">
          {params.get('from') === 'monitor'
            ? <Link to={`/monitor?examId=${encodeURIComponent(examId ?? '')}`}>← 返回考试监控</Link>
            : <Link to={`/scores?${back}`}>← 返回成绩报表</Link>}
          {canVoid && <a className="danger" href="#void-attempt">作废此尝试</a>}
        </div>
      </header>

      {error && <p className="form-error" role="alert">{error}</p>}
      {success && <p className="form-success" role="status">{success}</p>}
      {loading && <p>加载中…</p>}

      {detail && detail.attemptId === attemptId && (
        <>
          <section className="card">
            {(detail.lifecycle === 'cancelled' || detail.voided || detail.resultLocked) &&
              <p className="locked-banner">本次成绩仅供追溯，不计入官方统计。</p>}
            <dl className="detail-list">
              <dt>尝试 ID</dt>
              <dd>{detail.attemptId}</dd>
              <dt>员工 ID</dt>
              <dd>{detail.employeeId}</dd>
              <dt>第几次尝试</dt>
              <dd>{detail.attemptNumber}</dd>
              <dt>状态</dt>
              <dd>{attemptStatusLabel(detail)}</dd>
              {detail.voided && (
                <>
                  <dt>员工可见原因</dt>
                  <dd>{detail.employeeVisibleReason || '—'}</dd>
                  <dt>内部原因</dt>
                  <dd>{detail.internalReason || '—'}</dd>
                </>
              )}
              <dt>开始时间</dt>
              <dd>{formatEnterpriseTime(detail.startedAt, timeZone)}</dd>
              <dt>交卷时间</dt>
              <dd>{formatEnterpriseTime(detail.submittedAt, timeZone)}</dd>
              <dt>当次得分</dt>
              <dd>
                {detail.totalScore != null ? `${detail.totalScore} / ${detail.maxScore ?? '—'}` : '—'}
              </dd>
            </dl>
          </section>

          <section className="card">
            <h2>只读试卷 <small>共 {items.length} 题</small></h2>
            {items.length === 0 ? (
              <p className="stub-note">暂无试卷内容</p>
            ) : (
              items.map((item, index) => (
                <article className="paper-item" key={item.itemId}>
                  <strong>
                    {index + 1}. {TYPE_LABELS[item.type ?? ''] ?? item.type ?? '题目'}
                  </strong>
                  <pre>{item.stem}</pre>
                  {item.options && item.options.length > 0 && (
                    <ul>
                      {item.options.map((option) => (
                        <li key={option.key}>
                          {option.key}. {option.text}
                        </li>
                      ))}
                    </ul>
                  )}
                  <p>员工作答：{item.employeeAnswer?.join('、') || '未作答'}</p>
                  {item.type === 'essay' && item.standardAnswer?.length ? (
                    <>
                      <p>参考答案（符合任意一条即可）</p>
                      <ol className="answer-list">{item.standardAnswer.map((answer, i) => <li key={i}>{answer}</li>)}</ol>
                    </>
                  ) : <p>标准答案：{item.standardAnswer?.join('、') || '—'}</p>}
                </article>
              ))
            )}
          </section>

          {detail.attemptStatus === 'submitting' && (
            <p className="stub-note">正在交卷，请等待评分完成后刷新页面再作废。</p>
          )}
          {canVoid && (
            <section className="card danger-zone" id="void-attempt">
              <h2>作废此尝试</h2>
              <p className="page-desc">作废后立即重算成绩，并返还一次机会，不延长考试时间。员工只能看到第一项说明。</p>
              <form className="stack-form" onSubmit={handleVoid}>
                <label>
                  员工可见原因
                  <input
                    value={employeeReason}
                    onChange={(e) => setEmployeeReason(e.target.value)}
                    required
                  />
                </label>
                <label>
                  内部原因
                  <input
                    value={internalReason}
                    onChange={(e) => setInternalReason(e.target.value)}
                    required
                  />
                </label>
                <button type="submit" className="btn-danger" disabled={voiding || loading}>
                  {voiding ? '提交中…' : '作废'}
                </button>
              </form>
            </section>
          )}
        </>
      )}
    </div>
  )
}
