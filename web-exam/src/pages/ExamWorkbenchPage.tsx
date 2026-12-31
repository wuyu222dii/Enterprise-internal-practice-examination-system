import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { ApiError, apiFetch, newIdempotencyKey } from '../api/client'
import { examCompatibility } from '../browserSupport'

interface QuestionOption {
  key: string
  text: string
}

interface PaperItem {
  itemId: string
  order: number
  type: 'singleChoice' | 'multipleChoice' | 'trueFalse' | 'essay'
  stem: string
  options: QuestionOption[]
  score: number
}

interface Paper {
  attemptId: string
  items: PaperItem[]
}

interface ConfirmedAnswer {
  itemId: string
  answer: string[]
  confirmedVersion: number
  saveStatus: string
}

interface AttemptTiming {
  startedAt: string
  expiresAt: string
  remainingSeconds: number
  observationRemainingSeconds?: number
  serverNow: string
}

interface AttemptDetail {
  attemptId: string
  examId: string
  attemptStatus: string
  lifecycle?: string
  attemptNumber?: number
  runStatus?: string
  inObservation?: boolean
  resultLocked?: boolean
  timing: AttemptTiming
  confirmedAnswers: ConfirmedAnswer[]
}

type AnswerMap = Record<string, string[]>
type SaveStatus = 'saving' | 'saved' | 'failed' | { conflict: string[] }

interface PendingAnswer {
  answer: string[]
  answerVersion: number
  request?: Promise<void>
  timer?: number
  conflict?: boolean
}

const SAVE_DEBOUNCE_MS = 600

function hasExpired(deadline: number) {
  return performance.now() >= deadline
}

export default function ExamWorkbenchPage() {
  const { attemptId } = useParams<{ attemptId: string }>()
  const navigate = useNavigate()
  const [attempt, setAttempt] = useState<AttemptDetail | null>(null)
  const [paper, setPaper] = useState<Paper | null>(null)
  const [currentIndex, setCurrentIndex] = useState(0)
  const [answers, setAnswers] = useState<AnswerMap>({})
  const [status, setStatus] = useState<Record<string, SaveStatus>>({})
  const [checking, setChecking] = useState(false)
  const [paused, setPaused] = useState(false)
  const [observing, setObserving] = useState(false)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [confirmSubmit, setConfirmSubmit] = useState(false)
  const [remainingSec, setRemainingSec] = useState<number | null>(null)
  const [observationSec, setObservationSec] = useState(0)
  const pending = useRef<Record<string, PendingAnswer>>({})
  const versions = useRef<Record<string, number>>({})
  const deadline = useRef(0)
  const [submitKey] = useState(newIdempotencyKey)

  const items = paper?.items ?? []
  const currentItem = items[currentIndex] ?? null
  const processing = attempt?.attemptStatus === 'submitting'
  const readOnly = paused || observing || processing || submitting || checking || confirmSubmit
  const currentStatus = currentItem ? status[currentItem.itemId] : undefined
  const failed = items.filter(({ itemId }) => status[itemId] === 'failed' || typeof status[itemId] === 'object')

  const answeredSet = useMemo(() => {
    const set = new Set<string>()
    for (const [itemId, value] of Object.entries(answers)) {
      if (value.length > 0) set.add(itemId)
    }
    return set
  }, [answers])

  const applyDetail = useCallback((detail: AttemptDetail) => {
    setAttempt(detail)
    const active = detail.attemptStatus === 'inProgress'
    const isPaused = detail.runStatus === 'paused'
    const { expiresAt, serverNow, remainingSeconds } = detail.timing
    const delta = Date.parse(expiresAt) - Date.parse(serverNow)
    const ms = Number.isFinite(delta) ? delta : remainingSeconds * 1000
    const remaining = Math.max(0, Math.ceil(ms / 1000))
    deadline.current = active && !isPaused && !detail.inObservation ? performance.now() + ms : 0
    setPaused(active && isPaused)
    setObserving(active && !isPaused && (Boolean(detail.inObservation) || remaining <= 0))
    setRemainingSec(remaining)
    setObservationSec(Math.max(0, (detail.timing.observationRemainingSeconds ?? 0) - remaining))
    if (!active || isPaused || detail.inObservation || remaining <= 0) setConfirmSubmit(false)
    if ((!active && detail.attemptStatus !== 'submitting') || detail.lifecycle === 'cancelled' || detail.resultLocked) {
      deadline.current = 0
      setPaper(null)
      navigate(`/attempts/${detail.attemptId}/result`, { replace: true })
      return false
    }
    return active
  }, [navigate])

  useEffect(() => {
    if (!attemptId) return
    const controller = new AbortController()
    const { signal } = controller
    async function load() {
      try {
        const { data } = await apiFetch<AttemptDetail>(`/attempts/${attemptId}`, { signal })
        if (signal.aborted || !applyDetail(data)) return
        const { data: initialPaper } = await apiFetch<Paper>(`/attempts/${attemptId}/paper`, { signal })
        if (signal.aborted) return
        const initialAnswers: AnswerMap = {}
        const initialStatus: Record<string, SaveStatus> = {}
        for (const confirmed of data.confirmedAnswers ?? []) {
          initialAnswers[confirmed.itemId] = confirmed.answer
          versions.current[confirmed.itemId] = confirmed.confirmedVersion
          initialStatus[confirmed.itemId] = 'saved'
        }
        setAnswers(initialAnswers)
        setStatus(initialStatus)
        setPaper(initialPaper)
      } catch (err) {
        if (signal.aborted) return
        if (err instanceof ApiError && err.code === 'ANS_ATTEMPT_TERMINATED') {
          navigate(`/attempts/${attemptId}/result`, { replace: true })
          return
        }
        setError(err instanceof Error ? err.message : '加载失败')
      } finally {
        if (!signal.aborted) setLoading(false)
      }
    }
    void load()
    return () => {
      controller.abort()
      deadline.current = 0
      for (const draft of Object.values(pending.current)) window.clearTimeout(draft.timer)
      pending.current = {}
    }
  }, [attemptId, applyDetail, navigate])

  useEffect(() => {
    if (!attempt || paused || processing) return
    const timer = window.setInterval(() => {
      if (observing) {
        setObservationSec((sec) => Math.max(0, sec - 1))
        return
      }
      const remaining = Math.max(0, Math.ceil((deadline.current - performance.now()) / 1000))
      setRemainingSec(remaining)
      if (remaining === 0) {
        setConfirmSubmit(false)
        setObserving(true)
      }
    }, 1000)
    return () => window.clearInterval(timer)
  }, [attempt, paused, observing, processing])

  useEffect(() => {
    if (!attemptId || loading || !attempt) return
    const controller = new AbortController()
    let polling = false
    const timer = window.setInterval(async () => {
      if (polling) return
      polling = true
      try {
        const { data } = await apiFetch<AttemptDetail>(`/attempts/${attemptId}`, { signal: controller.signal })
        if (!controller.signal.aborted) applyDetail(data)
      } catch {
        // Keep the current state until the next successful poll.
      } finally {
        polling = false
      }
    }, paused || observing || processing ? 3000 : 10000)
    return () => {
      window.clearInterval(timer)
      controller.abort()
    }
  }, [attemptId, loading, attempt, paused, observing, processing, applyDetail])

  function handleWriteError(err: unknown) {
    if (!(err instanceof ApiError)) return
    if (err.code === 'ATT_EXAM_PAUSED') {
      deadline.current = 0
      setPaused(true)
      setObserving(false)
    } else if (err.code === 'ANS_IN_OBSERVATION' || err.code === 'ANS_ATTEMPT_TERMINATED') {
      deadline.current = 0
      setObserving(true)
      setRemainingSec(0)
    }
  }

  function mark(itemId: string, value: SaveStatus) {
    setStatus((prev) => ({ ...prev, [itemId]: value }))
  }

  async function writeAnswer(itemId: string, draft: PendingAnswer) {
    const { answer, answerVersion } = draft
    try {
      try {
        const { data } = await apiFetch<Omit<ConfirmedAnswer, 'answer'>>(`/attempts/${attemptId}/answers/${itemId}`, {
          method: 'PUT',
          body: JSON.stringify({ answer, answerVersion }),
        })
        if (data.saveStatus !== 'saved' || data.confirmedVersion !== answerVersion) throw new Error()
      } catch (err) {
        if (!(err instanceof ApiError) || err.code !== 'ANS_VERSION_CONFLICT') throw err
        if (pending.current[itemId] !== draft) return
        const { data } = await apiFetch<AttemptDetail>(`/attempts/${attemptId}`)
        if (pending.current[itemId] !== draft || !applyDetail(data)) return
        const latest = data.confirmedAnswers?.find((a) => a.itemId === itemId)
        if (!latest || latest.confirmedVersion < answerVersion) throw err
        versions.current[itemId] = latest.confirmedVersion
        if (JSON.stringify(latest.answer) !== JSON.stringify(answer)) {
          draft.conflict = true
          mark(itemId, { conflict: latest.answer })
          return
        }
      }
      // A response for an earlier edit must never confirm the newer draft.
      if (pending.current[itemId] !== draft) return
      delete pending.current[itemId]
      mark(itemId, 'saved')
    } catch (err) {
      if (pending.current[itemId] !== draft) return
      handleWriteError(err)
      mark(itemId, 'failed')
    } finally {
      draft.request = undefined
    }
  }

  function persistAnswer(itemId: string) {
    const draft = pending.current[itemId]
    if (!draft || draft.conflict) return
    window.clearTimeout(draft.timer)
    if (draft.request) return draft.request
    if (hasExpired(deadline.current)) {
      mark(itemId, 'failed')
      return
    }
    mark(itemId, 'saving')
    draft.request = writeAnswer(itemId, draft)
    return draft.request
  }

  function scheduleSave(itemId: string, answer: string[]) {
    if (readOnly || hasExpired(deadline.current)) return
    window.clearTimeout(pending.current[itemId]?.timer)
    const answerVersion = (versions.current[itemId] ?? 0) + 1
    versions.current[itemId] = answerVersion
    pending.current[itemId] = {
      answer,
      answerVersion,
      timer: window.setTimeout(() => void persistAnswer(itemId), SAVE_DEBOUNCE_MS),
    }
    setAnswers((prev) => ({ ...prev, [itemId]: answer }))
    mark(itemId, 'saving')
    setError('')
  }

  function handleMultipleToggle(itemId: string, key: string) {
    const current = answers[itemId] ?? []
    scheduleSave(itemId, current.includes(key) ? current.filter((k) => k !== key) : [...current, key].sort())
  }

  async function handleSubmit() {
    if (!attemptId || readOnly || hasExpired(deadline.current)) return
    setChecking(true)
    setError('')
    await Promise.all(Object.keys(pending.current).map(async (id) => {
      await persistAnswer(id)
      if (pending.current[id]) await persistAnswer(id)
    }))
    setChecking(false)
    const index = items.findIndex((item) => pending.current[item.itemId])
    if (index >= 0) {
      setCurrentIndex(index)
      return
    }
    if (!hasExpired(deadline.current)) setConfirmSubmit(true)
  }

  async function submit() {
    if (!confirmSubmit || submitting || hasExpired(deadline.current)) return
    setSubmitting(true)
    setConfirmSubmit(false)
    try {
      await apiFetch(`/attempts/${attemptId}/submit`, {
        method: 'POST',
        headers: { 'Idempotency-Key': submitKey },
        body: JSON.stringify({ reason: 'manual' }),
      })
      navigate(`/attempts/${attemptId}/result`, { replace: true })
    } catch (err) {
      handleWriteError(err)
      setError(err instanceof Error ? err.message : '交卷失败')
    } finally {
      setSubmitting(false)
    }
  }

  function formatTime(sec: number) {
    const m = Math.floor(sec / 60)
    const s = sec % 60
    return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
  }

  const timerUrgent = remainingSec !== null && remainingSec > 0 && remainingSec <= 60

  function renderOptions(item: PaperItem) {
    const selected = answers[item.itemId] ?? []

    if (item.type === 'essay') {
      return (
        <label className="essay-field">
          作答
          <textarea
            rows={8}
            value={selected[0] ?? ''}
            disabled={readOnly}
            placeholder="请输入解答内容"
            onChange={(e) => scheduleSave(item.itemId, e.target.value.trim() ? [e.target.value] : [])}
          />
        </label>
      )
    }

    if (item.type === 'multipleChoice') {
      return (
        <ul className="option-list">
          {item.options.map((opt) => (
            <li key={opt.key}>
              <label className="option-label">
                <input
                  type="checkbox"
                  checked={selected.includes(opt.key)}
                  disabled={readOnly}
                  onChange={() => handleMultipleToggle(item.itemId, opt.key)}
                />
                <span className="option-key">{opt.key}</span>
                <span className="option-text">{opt.text}</span>
              </label>
            </li>
          ))}
        </ul>
      )
    }

    return (
      <ul className="option-list">
        {item.options.map((opt) => (
          <li key={opt.key}>
            <label className="option-label">
              <input
                type="radio"
                name={`q-${item.itemId}`}
                checked={selected[0] === opt.key}
                disabled={readOnly}
                onChange={() => scheduleSave(item.itemId, [opt.key])}
              />
              <span className="option-key">{opt.key}</span>
              <span className="option-text">{opt.text}</span>
            </label>
          </li>
        ))}
      </ul>
    )
  }

  return (
    <div className="page workbench">
      {paused && (
        <div className="workbench-overlay" role="alertdialog" aria-modal="true">
          <div className="overlay-card">
            <h2>考试已暂停</h2>
            <p>当前无法保存答案或交卷。请等待管理员确认补时后继续。</p>
          </div>
        </div>
      )}
      {observing && !paused && (
        <div className="workbench-overlay" role="status">
          <div className="overlay-card">
            <h2>答题时间已到，正在确认平台运行状态</h2>
            <p>当前为只读观察，尚未交卷。请不要关闭页面。</p>
            {observationSec > 0 && (
              <p className="overlay-timer">观察剩余 {observationSec} 秒</p>
            )}
          </div>
        </div>
      )}
      {confirmSubmit && !submitting && (
        <div className="workbench-overlay" role="dialog" aria-modal="true">
          <div className="overlay-card">
            <h2>确认交卷</h2>
            <p>
              已答 {answeredSet.size} 题，未答 {Math.max(0, items.length - answeredSet.size)} 题。
            </p>
            <p>提交后不可再改答案。本次为第 {attempt?.attemptNumber ?? '—'} 次尝试。</p>
            <div className="overlay-actions">
              <button
                type="button"
                className="btn-secondary"
                onClick={() => setConfirmSubmit(false)}
              >
                返回检查
              </button>
              <button type="button" className="btn-primary" onClick={() => void submit()}>
                确认交卷
              </button>
            </div>
          </div>
        </div>
      )}
      {(submitting || processing) && (
        <div className="workbench-overlay overlay-busy" role="status" aria-live="polite">
          <div className="overlay-card">
            <h2>交卷处理中</h2>
            <p>正在提交本次作答，请不要关闭页面。</p>
          </div>
        </div>
      )}

      <header className="page-header with-actions">
        <div>
          <h1>考试作答</h1>
          <p className="page-desc">EX-04 答题工作台</p>
        </div>
        <div
          className={['timer', timerUrgent ? 'timer-urgent' : ''].filter(Boolean).join(' ')}
          aria-label="剩余时间"
        >
          {remainingSec !== null ? formatTime(remainingSec) : '--:--'}
        </div>
      </header>

      {error && <p className="form-error">{error}</p>}
      {failed.length > 0 && (
        <p className="form-error" role="alert">
          以下题目尚未确认，请点击题号处理后再交卷。
          {failed.map((item) => (
            <button key={item.itemId} type="button" className="btn-text" onClick={() => setCurrentIndex(items.indexOf(item))}>
              第 {item.order} 题
            </button>
          ))}
        </p>
      )}
      {!examCompatibility().ok && (
        <p className="compat-banner risk">当前浏览器或视口不符合开卷要求。在途考试可继续作答，但不保证版面完整。</p>
      )}
      {loading && <p>加载中…</p>}

      {attempt && paper && (
        <div className={readOnly ? 'workbench-layout is-disabled' : 'workbench-layout'}>
          <main className="workbench-main">
            {currentItem ? (
              <section className="card question-card">
                <div className="question-meta">
                  <span>第 {currentItem.order} 题</span>
                  <span className="question-type">
                    {currentItem.type === 'singleChoice' && '单选题'}
                    {currentItem.type === 'multipleChoice' && '多选题'}
                    {currentItem.type === 'trueFalse' && '判断题'}
                    {currentItem.type === 'essay' && '解答题'}
                  </span>
                  <span>{currentItem.score} 分</span>
                  {currentStatus === 'saving' && <span className="save-indicator">保存中…</span>}
                  {currentStatus === 'saved' && <span className="save-indicator">已保存</span>}
                  {currentStatus === 'failed' && (
                    <button type="button" className="btn-text" disabled={readOnly} onClick={() => void persistAnswer(currentItem.itemId)}>
                      保存失败，重试保存
                    </button>
                  )}
                </div>
                {typeof currentStatus === 'object' && (
                  <div className="form-error">
                    <p>其他页面已更新本题答案。服务器已保存 {currentStatus.conflict.join(', ') || '未作答'}。下方保留了本页答案。</p>
                    <button type="button" className="btn-text" disabled={readOnly} onClick={() => {
                      const id = currentItem.itemId
                      const latest = currentStatus.conflict
                      setAnswers((prev) => ({ ...prev, [id]: latest }))
                      delete pending.current[id]
                      mark(id, 'saved')
                    }}>使用已保存答案</button>
                    <button type="button" className="btn-text" disabled={readOnly} onClick={() => scheduleSave(currentItem.itemId, answers[currentItem.itemId])}>
                      保存本页答案
                    </button>
                  </div>
                )}
                <h2 className="question-stem">{currentItem.stem}</h2>
                {renderOptions(currentItem)}
                <div className="question-nav">
                  <button
                    type="button"
                    className="btn-secondary"
                    disabled={currentIndex === 0}
                    onClick={() => setCurrentIndex((i) => i - 1)}
                  >
                    上一题
                  </button>
                  <button
                    type="button"
                    className="btn-secondary"
                    disabled={currentIndex >= items.length - 1}
                    onClick={() => setCurrentIndex((i) => i + 1)}
                  >
                    下一题
                  </button>
                </div>
              </section>
            ) : (
              <section className="card">
                <p>试卷无题目</p>
              </section>
            )}

            <div className="workbench-actions">
              <button
                type="button"
                className="btn-primary"
                onClick={handleSubmit}
                disabled={readOnly || !items.length}
              >
                {checking ? '正在确认保存…' : '交卷'}
              </button>
            </div>
            <p>
              <Link to="/tasks">返回任务列表</Link>
            </p>
          </main>

          <aside className="answer-card" aria-label="答题卡">
            <h2>答题卡</h2>
            <p className="answer-card-summary">
              已答 {answeredSet.size} / {items.length}
            </p>
            <ol className="answer-card-grid">
              {items.map((item, idx) => {
                const answered = answeredSet.has(item.itemId)
                const isCurrent = idx === currentIndex
                const state = status[item.itemId]
                const needsRetry = state === 'failed' || typeof state === 'object'
                const label = needsRetry ? '保存失败' : state === 'saving' ? '保存中' : answered ? '已答' : '未答'
                return (
                  <li key={item.itemId}>
                    <button
                      type="button"
                      className={[
                        'answer-card-btn',
                        answered ? 'answered' : '',
                        isCurrent ? 'current' : '',
                      ]
                        .filter(Boolean)
                        .join(' ')}
                      aria-current={isCurrent ? 'step' : undefined}
                      aria-label={`第 ${item.order} 题，${label}`}
                      onClick={() => setCurrentIndex(idx)}
                    >
                      {item.order}{needsRetry ? ' !' : state === 'saving' ? ' …' : answered ? ' ✓' : ''}
                    </button>
                  </li>
                )
              })}
            </ol>
          </aside>
        </div>
      )}
    </div>
  )
}
