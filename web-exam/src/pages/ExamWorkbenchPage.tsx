import { useCallback, useEffect, useEffectEvent, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom'
import { ApiError, apiFetch, getToken, newIdempotencyKey } from '../api/client'
import ConfirmDialog from '../layout/ConfirmDialog'
import '../App.css'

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
  previous?: Promise<void>
  editedAt: number
  sentAt?: number
  receivedAt?: number
  request?: Promise<void>
  timer?: number
  conflict?: boolean
  retryOnRecovery?: boolean
}

// Single selections are final on click. Coalesce bursts of typing and multiple selections.
const SAVE_DEBOUNCE_MS = 180

function hasExpired(deadline: number) {
  return performance.now() >= deadline
}

export default function ExamWorkbenchPage() {
  const { attemptId } = useParams<{ attemptId: string }>()
  const navigate = useNavigate()
  const { state } = useLocation()
  const [loadedTitle, setLoadedTitle] = useState('')
  const body = useRef<HTMLDivElement>(null)
  const activeButton = useRef<HTMLButtonElement>(null)
  const [attempt, setAttempt] = useState<AttemptDetail | null>(null)
  const [paper, setPaper] = useState<Paper | null>(null)
  const [currentIndex, setCurrentIndex] = useState(0)
  const [answers, setAnswers] = useState<AnswerMap>({})
  const [status, setStatus] = useState<Record<string, SaveStatus>>({})
  const [checking, setChecking] = useState(false)
  const [paused, setPaused] = useState(false)
  const [observing, setObserving] = useState(false)
  const [offline, setOffline] = useState(!navigator.onLine)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [submitting, setSubmitting] = useState(false)
  const [confirmSubmit, setConfirmSubmit] = useState(false)
  const [remainingSec, setRemainingSec] = useState<number | null>(null)
  const [observationSec, setObservationSec] = useState(0)
  const pending = useRef<Record<string, PendingAnswer>>({})
  const confirmed = useRef(new Map<string, PendingAnswer>())
  const firstEdit = useRef(true)
  const versions = useRef<Record<string, number>>({})
  const deadline = useRef(0)
  const [submitKey] = useState(newIdempotencyKey)

  const items = paper?.items ?? []
  const currentItem = items[currentIndex] ?? null
  const processing = attempt?.attemptStatus === 'submitting'
  const readOnly = paused || observing || processing || submitting || checking || confirmSubmit
  const currentStatus = currentItem ? status[currentItem.itemId] : undefined
  const failed = items.filter(({ itemId }) => status[itemId] === 'failed' || typeof status[itemId] === 'object')

  // Normal entries carry the title from the brief. A direct link should not delay loading the paper.
  const examId = attempt?.examId
  const examTitle = examId && state?.examId === examId ? state.examTitle : loadedTitle
  useEffect(() => {
    if (!examId || examTitle) return
    const controller = new AbortController()
    apiFetch<{ title: string }>(`/exams/${examId}`, { signal: controller.signal })
      .then(({ data }) => { if (!controller.signal.aborted) setLoadedTitle(data.title) })
      .catch(() => { /* Keep the generic header if the supplemental title is unavailable. */ })
    return () => controller.abort()
  }, [examId, examTitle])

  useLayoutEffect(() => {
    // Time only matching confirmations after React commits their visible status. Never record answers or IDs.
    for (const [id, draft] of confirmed.current) {
      if (status[id] !== 'saved' || draft.sentAt == null || draft.receivedAt == null) continue
      performance.measure('exam.answer.confirmed', {
        start: draft.editedAt,
        detail: {
          first: firstEdit.current,
          waitMs: draft.sentAt - draft.editedAt,
          requestMs: draft.receivedAt - draft.sentAt,
          renderMs: performance.now() - draft.receivedAt,
        },
      })
      firstEdit.current = false
      confirmed.current.delete(id)
    }
  }, [status])

  useLayoutEffect(() => {
    const button = activeButton.current
    const grid = button?.closest('ol')
    if (button && grid && grid.scrollHeight > grid.clientHeight) {
      button.scrollIntoView({ block: 'nearest' })
    }
  }, [currentIndex])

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
    function warnBeforeLeaving(event: BeforeUnloadEvent) {
      if (getToken() && Object.keys(pending.current).length && !hasExpired(deadline.current)) {
        event.preventDefault()
        event.returnValue = true
      }
    }
    const disconnect = () => setOffline(true)
    window.addEventListener('offline', disconnect)
    window.addEventListener('beforeunload', warnBeforeLeaving)
    return () => {
      window.removeEventListener('offline', disconnect)
      window.removeEventListener('beforeunload', warnBeforeLeaving)
    }
  }, [])

  const retryOfflineAnswers = useEffectEvent(() => {
    for (const [id, draft] of Object.entries(pending.current)) {
      if (draft.retryOnRecovery && !draft.conflict && !draft.request) void persistAnswer(id)
    }
  })

  useEffect(() => {
    if (!attemptId || loading || !attempt) return
    const controller = new AbortController()
    let polling = false
    async function poll() {
      if (polling) return
      polling = true
      try {
        const { data } = await apiFetch<AttemptDetail>(`/attempts/${attemptId}`, { signal: controller.signal })
        if (controller.signal.aborted) return
        setOffline(false)
        if (!applyDetail(data) || hasExpired(deadline.current)) return
        // Revalidate the exam before sending offline drafts. A conflict always requires a choice.
        retryOfflineAnswers()
      } catch {
        if (!controller.signal.aborted) setOffline(true)
      } finally {
        polling = false
      }
    }
    const timer = window.setInterval(poll, paused || observing || processing ? 3000 : 10000)
    window.addEventListener('online', poll)
    return () => {
      window.removeEventListener('online', poll)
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
    const { answer } = draft
    const answerVersion = (versions.current[itemId] ?? 0) + 1
    try {
      try {
        draft.sentAt = performance.now()
        const { data } = await apiFetch<Omit<ConfirmedAnswer, 'answer'>>(`/attempts/${attemptId}/answers/${itemId}`, {
          method: 'PUT',
          signal: AbortSignal.timeout(10000),
          body: JSON.stringify({ answer, answerVersion }),
        })
        if (data.itemId !== itemId || data.saveStatus !== 'saved' || data.confirmedVersion !== answerVersion) throw new Error()
        versions.current[itemId] = data.confirmedVersion
        draft.receivedAt = performance.now()
      } catch (err) {
        if (!(err instanceof ApiError) || err.code !== 'ANS_VERSION_CONFLICT') throw err
        if (pending.current[itemId] !== draft) return
        const { data } = await apiFetch<AttemptDetail>(`/attempts/${attemptId}`)
        if (pending.current[itemId] !== draft || !applyDetail(data)) return
        const latest = data.confirmedAnswers?.find((a) => a.itemId === itemId)
        if (!latest || latest.saveStatus !== 'saved' || latest.confirmedVersion < answerVersion) throw err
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
      if (draft.receivedAt != null) confirmed.current.set(itemId, draft)
      mark(itemId, 'saved')
    } catch (err) {
      if (pending.current[itemId] !== draft) return
      const disconnected = !navigator.onLine || err instanceof TypeError || (err instanceof DOMException && err.name === 'TimeoutError')
      draft.retryOnRecovery = disconnected || (err instanceof ApiError && err.code === 'ATT_EXAM_PAUSED')
      if (disconnected) setOffline(true)
      handleWriteError(err)
      mark(itemId, 'failed')
    } finally {
      draft.request = undefined
    }
  }

  function persistAnswer(itemId: string): Promise<void> | undefined {
    const draft = pending.current[itemId]
    if (!draft || draft.conflict) return
    window.clearTimeout(draft.timer)
    if (draft.request) return draft.request
    // Advance from the last acknowledged write, never from the number of keystrokes.
    if (draft.previous) {
      draft.request = draft.previous.then(() => {
        draft.request = undefined
        if (pending.current[itemId] === draft) return persistAnswer(itemId)
      })
      draft.previous = undefined
      return draft.request
    }
    if (hasExpired(deadline.current)) {
      draft.retryOnRecovery = true
      mark(itemId, 'failed')
      return
    }
    mark(itemId, 'saving')
    draft.request = writeAnswer(itemId, draft)
    return draft.request
  }

  function scheduleSave(itemId: string, answer: string[]) {
    if (readOnly || hasExpired(deadline.current)) return
    const previous = pending.current[itemId]
    window.clearTimeout(previous?.timer)
    confirmed.current.delete(itemId)
    pending.current[itemId] = {
      answer,
      previous: previous?.request ?? previous?.previous,
      editedAt: performance.now(),
      timer: window.setTimeout(() => void persistAnswer(itemId),
        currentItem?.type === 'multipleChoice' || currentItem?.type === 'essay' ? SAVE_DEBOUNCE_MS : 0),
    }
    setAnswers((prev) => ({ ...prev, [itemId]: answer }))
    mark(itemId, 'saving')
    setError('')
  }

  function handleMultipleToggle(itemId: string, key: string) {
    const current = answers[itemId] ?? []
    scheduleSave(itemId, current.includes(key) ? current.filter((k) => k !== key) : [...current, key].sort())
  }

  function goTo(index: number) {
    setCurrentIndex(index)
    if (body.current) {
      body.current.scrollTop = 0
      body.current.focus({ preventScroll: true })
    }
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
      goTo(index)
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

    const multiple = item.type === 'multipleChoice'
    return (
      <ul className="option-list">
        {item.options.map((opt) => (
          <li key={opt.key}>
            <label className="option-label">
              <input type={multiple ? 'checkbox' : 'radio'} name={`q-${item.itemId}`}
                checked={selected.includes(opt.key)} disabled={readOnly}
                onChange={() => multiple ? handleMultipleToggle(item.itemId, opt.key) : scheduleSave(item.itemId, [opt.key])} />
              <span className="option-key">{opt.key}</span>
              <span className="option-text">{opt.text}</span>
              {selected.includes(opt.key) && <span className="option-flag">已选</span>}
            </label>
          </li>
        ))}
      </ul>
    )
  }

  const saving = items.filter(({ itemId }) => status[itemId] === 'saving')
  const unconfirmed = failed.length + saving.length
  const saved = items.filter(({ itemId }) => answeredSet.has(itemId) && status[itemId] === 'saved').length
  const unanswered = items.length - answeredSet.size
  const itemTypes = { singleChoice: '单选题', multipleChoice: '多选题', trueFalse: '判断题', essay: '解答题' }
  const blocked = submitting || processing || paused || observing

  return (
    <main className="workbench">
      {blocked && (
        <div className="workbench-overlay">
          <section className="overlay-card" role="status">
            {paused ? (
              <>
                <h2>考试已暂停</h2>
                <p>现在不能保存答案或交卷。请保留本页，等待管理员确认补时。</p>
              </>
            ) : observing && !submitting && !processing ? (
              <>
                <h2>答题时间已到</h2>
                <p>当前为只读观察，尚未交卷。系统正在确认平台运行状态，请不要关闭页面。</p>
                {observationSec > 0 && <p className="timer" aria-live="off">观察剩余 {observationSec} 秒</p>}
              </>
            ) : (
              <>
                <h2>交卷处理中</h2>
                <p>正在确认本次提交，请不要关闭页面。</p>
              </>
            )}
            {offline && <p className="form-error">连接中断，正在等待网络恢复。</p>}
          </section>
        </div>
      )}
      {confirmSubmit && !blocked && (
        <ConfirmDialog title="确认交卷" onCancel={() => setConfirmSubmit(false)}>
          <p>已答 {answeredSet.size} 题，未答 {unanswered} 题，未确认 {unconfirmed} 题。</p>
          <p>这是第 {attempt?.attemptNumber ?? '—'} 次作答。提交后无法修改答案。</p>
          <div className="overlay-actions">
            <button className="btn-secondary" onClick={() => setConfirmSubmit(false)}>返回检查</button>
            <button className="btn-primary" onClick={submit} disabled={unconfirmed > 0}>确认交卷</button>
          </div>
        </ConfirmDialog>
      )}
      <header className="paper-header" inert={blocked}>
        <a href="/tasks" aria-label="返回任务列表" title="返回任务列表，考试计时继续">
          <img src="/favicon.svg" alt="" width="28" height="28" />
        </a>
        <div className="paper-title">
          <h1 title={examTitle}>{examTitle || '正式考试'}</h1>
          {attempt && <span>第 {attempt.attemptNumber ?? '—'} 次作答　·　第 {currentItem?.order ?? '—'} / {items.length} 题</span>}
        </div>
        <div className="save-summary" role="status">
          {failed.length ? (
            <button className="save-warning" onClick={() => goTo(items.indexOf(failed[0]))}>
              第 {failed[0].order} 题{typeof status[failed[0].itemId] === 'object' ? '答案冲突' : '保存失败'}
              {failed.length > 1 && `（共 ${failed.length} 题）`} · 返回处理
            </button>
          ) : saving.length ? (
            <button className="btn-text" onClick={() => goTo(items.indexOf(saving[0]))}>{saving.length} 题保存中…</button>
          ) : paper && (Object.keys(status).length ? <span className="saved">✓ 所有修改已保存</span> : '尚未作答')}
        </div>
        <div className={timerUrgent ? 'timer urgent' : 'timer'} role="timer">
          <span>{paused ? '计时已暂停' : '剩余时间'}</span>
          <strong>{remainingSec !== null ? formatTime(remainingSec) : '--:--'}</strong>
        </div>
        <button className="btn-primary" onClick={handleSubmit}
          disabled={blocked || checking || !items.length}>{checking ? '确认保存中…' : '交卷'}</button>
      </header>
      {error && <p className="form-error" role="alert">{error}</p>}
      {offline && !blocked && (
        <p className="form-error" role="alert">网络或考试服务暂时不可用，计时继续。请保留本页，重连后将核对待保存答案。</p>
      )}
      {loading && <p className="empty" role="status">正在加载试卷…</p>}
      {!loading && !paper && !blocked && (
        <div className="empty">
          <button className="btn-secondary" onClick={() => window.location.reload()}>重新加载</button>
          <Link to="/tasks">返回任务列表</Link>
        </div>
      )}
      {attempt && paper && (
        <div className="workbench-layout" inert={blocked}>
          {currentItem ? (
            <section className="card question-card" aria-label="当前试题">
              <div className="question-body" tabIndex={-1} ref={body}>
                <div className="question-meta">
                  <strong>{itemTypes[currentItem.type]}</strong>
                  <span>{currentItem.score} 分</span>
                  <div role="status">
                    {currentStatus === 'saving' && '本题保存中…'}
                    {currentStatus === 'saved' && <span className="saved">✓ 本题已保存</span>}
                    {currentStatus === 'failed' && (
                      <button className="save-warning" disabled={readOnly} onClick={() => void persistAnswer(currentItem.itemId)}>
                        保存失败，重试保存
                      </button>
                    )}
                  </div>
                </div>
                {typeof currentStatus === 'object' && (
                  <div className="conflict" role="alert">
                    <strong>其他页面已修改本题，请选择要保留的答案。</strong>
                    <p>服务器已保存　{currentStatus.conflict.join('、') || '未作答'}</p>
                    <p>本页答案　{answers[currentItem.itemId]?.join('、') || '未作答'}</p>
                    <div className="button-row">
                      <button className="btn-secondary" disabled={readOnly} onClick={() => {
                        const id = currentItem.itemId
                        setAnswers((prev) => ({ ...prev, [id]: currentStatus.conflict }))
                        delete pending.current[id]
                        mark(id, 'saved')
                      }}>使用已保存答案</button>
                      <button className="btn-secondary" disabled={readOnly} onClick={() => scheduleSave(currentItem.itemId, answers[currentItem.itemId])}>
                        保存本页答案
                      </button>
                    </div>
                  </div>
                )}
                <h2 className="question-stem">{currentItem.stem}</h2>
                <fieldset disabled={typeof currentStatus === 'object'} key={currentItem.itemId}>
                  {renderOptions(currentItem)}
                </fieldset>
              </div>
              <div className="question-nav">
                <button className="btn-secondary" disabled={!currentIndex || readOnly}
                  onClick={() => goTo(currentIndex - 1)}>←　上一题</button>
                <button className="btn-primary" disabled={currentIndex >= items.length - 1 || readOnly}
                  onClick={() => goTo(currentIndex + 1)}>下一题　→</button>
              </div>
            </section>
          ) : <p className="card">试卷无题目</p>}
          <aside className="card answer-card" aria-label="答题卡">
            <header><h2>答题卡</h2><span>已答 {answeredSet.size} / {items.length}</span></header>
            <progress max={items.length || 1} value={answeredSet.size} aria-label="作答进度" />
            <ol className="answer-card-grid">
              {items.map((item, idx) => {
                const answered = answeredSet.has(item.itemId)
                const isCurrent = idx === currentIndex
                const state = status[item.itemId]
                const needsRetry = state === 'failed' || typeof state === 'object'
                const label = typeof state === 'object' ? '答案冲突' : needsRetry ? '保存失败' : state === 'saving' ? '保存中' : answered ? '已答' : '未答'
                return (
                  <li key={item.itemId}>
                    <button ref={isCurrent ? activeButton : null} className={'answer-card-btn' + (answered ? ' answered' : '') + (needsRetry ? ' failed' : '')}
                      aria-current={isCurrent ? 'step' : undefined} aria-label={`第 ${item.order} 题，${label}`}
                      title={label} onClick={() => goTo(idx)}>
                      {item.order}<span aria-hidden="true">{needsRetry ? '!' : state === 'saving' ? '…' : answered ? '✓' : ''}</span>
                    </button>
                  </li>
                )
              })}
            </ol>
            <div className="legend">
              <span>✓ 已确认 {saved}</span>
              <span className={unconfirmed ? 'warning' : ''}>! 待确认 {unconfirmed}</span>
              <span>□ 未答 {unanswered}</span>
            </div>
          </aside>
        </div>
      )}
    </main>
  )
}
