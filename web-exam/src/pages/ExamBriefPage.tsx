import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { ApiError, apiFetch, newIdempotencyKey } from '../api/client'
import ConfirmDialog from '../layout/ConfirmDialog'
import { examCompatibility, useExamCompatibility } from '../browserSupport'
import { startFailureCopy, type ExamTask } from '../examLabels'
import { FiveDomainStatus } from '../FiveDomainStatus'
import { formatEnterpriseTime } from '../formatTime'

export default function ExamBriefPage() {
  const { examId } = useParams<{ examId: string }>()
  const navigate = useNavigate()
  const compat = useExamCompatibility()
  const [exam, setExam] = useState<ExamTask | null>(null)
  const [startKey] = useState(newIdempotencyKey)
  const [loading, setLoading] = useState(true)
  const [starting, setStarting] = useState(false)
  const [confirmStart, setConfirmStart] = useState(false)
  const [error, setError] = useState('')
  const [gate, setGate] = useState<{ title: string; body: string } | null>(null)

  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    async function load() {
      try {
        const { data } = await apiFetch<ExamTask>(`/exams/${examId}`, { signal })
        if (signal.aborted) return
        setExam(data)
        if (data.activeAttemptId && !data.resultLocked && data.lifecycle !== 'cancelled') return
        if (data.lifecycle === 'cancelled') {
          setGate({ title: '考试已取消', body: data.employeeVisibleReason || '本场无需参加。' })
        } else if (data.resultLocked) {
          setGate({ title: '结果锁定', body: '异常处理中，请等待企业通知。' })
        } else if (data.runStatus === 'paused') {
          setGate(startFailureCopy('ATT_EXAM_PAUSED'))
        } else if (data.lifecycle === 'notStarted') {
          setGate(startFailureCopy('ATT_NOT_STARTED'))
        } else if (data.lifecycle !== 'openForAttempt') {
          setGate(startFailureCopy('ATT_WINDOW_CLOSED'))
        } else if (!data.canStartNewAttempt || data.remainingAttempts <= 0) {
          setGate(startFailureCopy('ATT_NO_REMAINING_OPPORTUNITY'))
        }
      } catch (err) {
        if (signal.aborted) return
        if (err instanceof ApiError && (err.status === 404 || err.code === 'ATT_NOT_ASSIGNED')) {
          navigate('/tasks', { replace: true, state: { invalidExam: true } })
          return
        }
        setError(err instanceof Error ? err.message : '加载失败')
      } finally {
        if (!signal.aborted) setLoading(false)
      }
    }
    void load()
    return () => controller.abort()
  }, [examId, navigate])

  async function handleStart() {
    if (!examId || !canStart || starting) return
    const compat = examCompatibility()
    if (!compat.ok) {
      setConfirmStart(false)
      return
    }
    setStarting(true)
    setError('')
    try {
      const { data } = await apiFetch<Record<string, unknown>>(
        `/exams/${examId}/attempts`,
        {
          method: 'POST',
          headers: { 'Idempotency-Key': startKey },
        },
      )
      const attemptId = String(data.attemptId ?? data.id ?? '')
      if (!attemptId) {
        throw new Error('未返回尝试 ID')
      }
      navigate(`/attempts/${attemptId}`, { replace: true, state: { examId, examTitle: title } })
    } catch (err) {
      setConfirmStart(false)
      if (err instanceof ApiError) {
        const copy = startFailureCopy(err.code)
        if (copy) {
          setGate(copy)
          setError('')
          return
        }
      }
      setError(err instanceof Error ? err.message : '开卷失败')
    } finally {
      setStarting(false)
    }
  }

  const title = exam?.title || exam?.examCode || examId
  const { lifecycle, remainingAttempts, maxAttempts, durationMinutes } = exam ?? {}
  const resumable = !gate && exam?.activeAttemptId
  const processing = exam?.attemptStatus === 'submitting'
  const canStart = !gate && !resumable && !processing && exam?.canStartNewAttempt && exam.remainingAttempts > 0

  return (
    <main className="page">
      <Link className="back-link" to="/tasks">← 返回任务列表</Link>
      {loading && <p className="card empty" role="status">正在获取考试说明…</p>}
      {!exam && error && (
        <div className="card empty" role="alert">
          <p>{error}</p>
          <button className="btn-secondary" onClick={() => window.location.reload()}>重新加载</button>
        </div>
      )}
      {exam && (
        <>
          <header className="page-header">
            <h1>{exam.isMakeup && '补考 · '}{title}</h1>
            {lifecycle !== 'cancelled' && exam.examCode && <p className="page-desc">考试码　{exam.examCode}</p>}
          </header>
          <div className="brief-layout">
            <section className="card brief-info">
              <h2>考试说明</h2>
              <FiveDomainStatus {...exam} />
              <dl className="detail-list">
                <div><dt>开放时间</dt><dd>{formatEnterpriseTime(exam.openStartAt)}</dd></div>
                <div><dt>停止新开卷</dt><dd>{formatEnterpriseTime(exam.stopAttemptAt)}</dd></div>
              </dl>
              {exam.description && <p className="description">{exam.description}</p>}
              {exam.attemptStatus === 'voided' && lifecycle !== 'cancelled' && (
                <p className="form-error">上次作答已作废。{exam.employeeVisibleReason}</p>
              )}
              {exam.latestAttemptId && !exam.activeAttemptId && (
                <Link to={`/attempts/${exam.latestAttemptId}/result`}>查看最近一次作答结果 →</Link>
              )}
            </section>
            <section className="card launch-panel" aria-label="考试操作">
              <dl className="launch-stats">
                <div><dt>考试时长</dt><dd>{durationMinutes ?? '—'} <small>分钟</small></dd></div>
                <div><dt>剩余次数</dt><dd>{remainingAttempts ?? '—'} <small>/ {maxAttempts ?? '—'} 次</small></dd></div>
              </dl>
              {gate && <div role="status"><h2>{gate.title}</h2><p>{gate.body}</p></div>}
              {error && !gate && <p className="form-error" role="alert">{error}</p>}
              {resumable && (
                <>
                  <h2>{processing ? '交卷处理中' : '已有进行中的作答'}</h2>
                  <p>{processing ? '系统正在处理本次交卷。' : exam.runStatus === 'paused'
                    ? '考试已暂停，恢复前无法作答。' : '继续原卷不会再次扣除考试次数。'}</p>
                  <button className="btn-primary" onClick={() => navigate(`/attempts/${resumable}`,
                    { replace: true, state: { examId, examTitle: title } })}>
                    {processing ? '查看处理进度' : '继续考试'}
                  </button>
                </>
              )}
              {canStart && (
                <>
                  <p>{compat.ok ? '开卷后开始计时，离开页面不会暂停。' : '当前环境不支持新开卷，请按上方提示调整。'}</p>
                  <button className="btn-primary" onClick={() => setConfirmStart(true)}
                    disabled={!compat.ok || starting}>开始考试</button>
                </>
              )}
            </section>
          </div>
        </>
      )}
      {confirmStart && (
        <ConfirmDialog title="确认开卷" onCancel={() => !starting && setConfirmStart(false)}>
          <p>《{title}》时长 {durationMinutes} 分钟。开卷会使用 1 次机会，并立即开始计时。</p>
          <p>剩余 {remainingAttempts} 次机会，含本次。离开页面不会暂停计时。</p>
          {!compat.ok && <p className="form-error">{compat.message}</p>}
          <div className="overlay-actions">
            <button className="btn-secondary" onClick={() => setConfirmStart(false)} disabled={starting}>返回</button>
            <button className="btn-primary" onClick={handleStart} disabled={starting || !compat.ok}>
              {starting ? '开卷中…' : '确认开卷'}
            </button>
          </div>
        </ConfirmDialog>
      )}
    </main>
  )
}
