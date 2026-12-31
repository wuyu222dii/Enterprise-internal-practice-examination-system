import { useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { ApiError, apiFetch, newIdempotencyKey } from '../api/client'
import { examCompatibility } from '../browserSupport'
import { startFailureCopy, type ExamTask } from '../examLabels'
import { FiveDomainStatus } from '../FiveDomainStatus'
import { formatEnterpriseTime } from '../formatTime'

export default function ExamBriefPage() {
  const { examId } = useParams<{ examId: string }>()
  const navigate = useNavigate()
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
        const compat = examCompatibility()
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
        } else if (!compat.ok) {
          setGate({ title: '当前环境不支持新开卷', body: compat.message })
        }
      } catch (err) {
        if (!signal.aborted) setError(err instanceof Error ? err.message : '加载失败')
      } finally {
        if (!signal.aborted) setLoading(false)
      }
    }
    void load()
    return () => controller.abort()
  }, [examId])

  async function handleStart() {
    if (!examId || !canStart || starting) return
    const compat = examCompatibility()
    if (!compat.ok) {
      setGate({ title: '当前环境不支持新开卷', body: compat.message })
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
      navigate(`/attempts/${attemptId}`, { replace: true })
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
  const canStart = !gate && !resumable && exam?.canStartNewAttempt && exam.remainingAttempts > 0

  return (
    <div className="page">
      <header className="page-header">
        <p><Link to="/tasks">← 返回任务列表</Link></p>
        <h1>{title}</h1>
        <p className="page-desc">EX-03 考试说明与开卷</p>
      </header>

      {loading && <p>加载中…</p>}

      {gate && (
        <section className="card gate-card" role="status">
          <h2>{gate.title}</h2>
          <p>{gate.body}</p>
        </section>
      )}

      {error && !gate && <p className="form-error">{error}</p>}

      {resumable && (
        <section className="card resume-prompt">
          <h2>{processing ? '交卷处理中' : '继续考试'}</h2>
          <p className="resume-text">
            {processing ? '正在处理本次交卷，请稍候。' : exam?.runStatus === 'paused'
              ? '考试暂停中，恢复前只能查看原卷。' : '继续本次作答不会再次扣除考试次数。'}
          </p>
          <button type="button" className="btn-primary" onClick={() => navigate(`/attempts/${resumable}`, { replace: true })}>
            {processing ? '查看处理进度' : '继续考试'}
          </button>
        </section>
      )}

      {exam && (
        <section className="card">
          <FiveDomainStatus {...exam} />
          <dl className="detail-list">
            {lifecycle !== 'cancelled' && exam.examCode != null && (
              <div className="detail-row">
                <dt>考试码</dt>
                <dd>{String(exam.examCode)}</dd>
              </div>
            )}
            {durationMinutes != null && (
              <div className="detail-row">
                <dt>考试时长</dt>
                <dd>{durationMinutes} 分钟</dd>
              </div>
            )}
            {maxAttempts != null && (
              <div className="detail-row">
                <dt>可开卷次数</dt>
                <dd>
                  {maxAttempts} 次
                  {remainingAttempts != null ? `（剩余 ${remainingAttempts} 次）` : ''}
                </dd>
              </div>
            )}
            {exam.openStartAt != null && (
              <div className="detail-row">
                <dt>开放时间</dt>
                <dd>{formatEnterpriseTime(String(exam.openStartAt))}</dd>
              </div>
            )}
            {exam.stopAttemptAt != null && (
              <div className="detail-row">
                <dt>停止开卷</dt>
                <dd>{formatEnterpriseTime(String(exam.stopAttemptAt))}</dd>
              </div>
            )}
            {exam.description != null && String(exam.description) !== '' && (
              <div className="detail-row">
                <dt>说明</dt>
                <dd>{String(exam.description)}</dd>
              </div>
            )}
          </dl>
          {exam.attemptStatus === 'voided' && lifecycle !== 'cancelled' && (
            <p>上次作答已作废。{exam.employeeVisibleReason}</p>
          )}
          {exam.latestAttemptId && !exam.activeAttemptId && (
            <p><Link to={`/attempts/${exam.latestAttemptId}/result`}>查看最近一次作答结果</Link></p>
          )}
          {canStart && (
            <button
              type="button"
              className="btn-primary"
              onClick={() => setConfirmStart(true)}
              disabled={starting || confirmStart}
            >
              开始考试
            </button>
          )}
        </section>
      )}

      {confirmStart && (
        <div className="workbench-overlay" role="dialog" aria-modal="true">
          <div className="overlay-card">
            <h2>确认开卷</h2>
            <p>开卷将消耗 1 次作答机会，并立即开始计时。提交前不可退出本次计时。</p>
            {remainingAttempts != null && (
              <p>剩余次数（含本次）：{remainingAttempts}</p>
            )}
            {durationMinutes != null && <p>本场时长 {durationMinutes} 分钟。</p>}
            <div className="overlay-actions">
              <button
                type="button"
                className="btn-secondary"
                onClick={() => setConfirmStart(false)}
                disabled={starting}
              >
                返回
              </button>
              <button
                type="button"
                className="btn-primary"
                onClick={() => void handleStart()}
                disabled={starting}
              >
                {starting ? '开卷中…' : '确认开卷'}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  )
}
