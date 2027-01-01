import { useEffect, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { apiFetch } from '../api/client'
import { formatEnterpriseTime } from '../formatTime'

interface ResultVisibility {
  summaryVisible: boolean
  passingScoreVisible: boolean
  passConclusionVisible: boolean
  perItemReviewAllowed: boolean
  showScore?: boolean
  showCorrectCount?: boolean
  showWrongCount?: boolean
  showAnswers?: boolean
  showExplanation?: boolean
  revealTiming?: string
}

interface ResultItem {
  type?: string
  itemId: string
  stem?: string
  options?: { key: string; text: string }[]
  score?: number
  earnedScore?: number
  isCorrect?: boolean
  userAnswer?: string[]
  standardAnswer?: string[]
  explanation?: string
}

interface AttemptSummary {
  attemptId: string
  examId?: string
  attemptNumber?: number
  attemptStatus: string
  voided?: boolean
  employeeVisibleReason?: string
  startedAt?: string
  submittedAt?: string | null
  totalScore?: number
  isOfficialAttempt?: boolean
  maxScore?: number
  passed?: boolean
}

interface AttemptResult extends AttemptSummary {
  examTitle?: string
  attempts?: AttemptSummary[]
  remainingAttempts: number
  canStartNewAttempt: boolean
  lifecycle: string
  activeAttemptId?: string
  runStatus?: string
  resultState?: 'available' | 'closing' | 'locked' | 'cancelled'
  resultLocked?: boolean
  submitted?: boolean
  neutralMessage?: string | null
  cancelNotice?: string | null
  visibility: ResultVisibility
  passingScore?: number
  correctCount?: number
  wrongCount?: number
  items?: ResultItem[]
}

const attemptLabels: Record<string, string> = {
  inProgress: '作答中', submitting: '交卷处理中', completed: '已交卷',
  voided: '已作废，不计次数和官方成绩', terminated: '已终止',
}

function AttemptHistory({ result, available }: { result: AttemptResult; available: boolean }) {
  const rows = result.attempts
  if (!rows?.length) return null
  const official = available && rows.find(row => row.isOfficialAttempt && !row.voided && row.totalScore != null)
  return (
    <section className="card attempt-history" aria-label="历次作答">
      <div className="task-heading">
        <h2>历次作答 <small>共 {rows.length} 次</small></h2>
        {official && <span>官方成绩 {official.totalScore} / {official.maxScore} 分 · 第 {official.attemptNumber} 次</span>}
      </div>
      <ol>
        {rows.map(row => {
          const current = row.attemptId === result.attemptId
          const status = row.voided ? 'voided' : row.attemptStatus
          const valid = available && status === 'completed'
          return (
            <li key={row.attemptId} aria-current={current ? 'page' : undefined}>
              <div>
                <strong>第 {row.attemptNumber} 次</strong>　{attemptLabels[status] || '作答记录'}
                {available && row.voided && row.employeeVisibleReason && <p>{row.employeeVisibleReason}</p>}
                <p>开卷　{formatEnterpriseTime(row.startedAt)}</p>
                {row.submittedAt && <p>交卷　{formatEnterpriseTime(row.submittedAt)}</p>}
              </div>
              <div className="button-row">
                {valid && row.totalScore != null && <strong>{row.totalScore} / {row.maxScore} 分</strong>}
                {valid && row.passed != null && <span className={row.passed ? 'result-pass' : 'result-fail'}>
                  {row.passed ? '通过' : '未通过'}
                </span>}
                {current ? <span className="result-score">当前查看</span>
                  : valid && <Link to={`/attempts/${row.attemptId}/result`}>查看第 {row.attemptNumber} 次</Link>}
              </div>
            </li>
          )
        })}
      </ol>
    </section>
  )
}

export default function ResultPage() {
  const { attemptId } = useParams<{ attemptId: string }>()
  const [result, setResult] = useState<AttemptResult | null>(null)
  const [revision, setRevision] = useState(0)
  const [onlyIncorrect, setOnlyIncorrect] = useState(false)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')

  useEffect(() => {
    let controller: AbortController | undefined
    async function load() {
      controller?.abort()
      setResult(null)
      if (document.hidden) return
      controller = new AbortController()
      const { signal } = controller
      setLoading(true)
      setError('')
      try {
        const { data } = await apiFetch<AttemptResult>(`/attempts/${attemptId}/result`, { signal })
        if (!signal.aborted && !document.hidden) setResult(data)
      } catch (err) {
        if (!signal.aborted) {
          setResult(null)
          setError(err instanceof Error ? err.message : '加载失败')
        }
      } finally {
        if (!signal.aborted) setLoading(false)
      }
    }
    void load()
    document.addEventListener('visibilitychange', load)
    return () => {
      controller?.abort()
      document.removeEventListener('visibilitychange', load)
    }
  }, [attemptId, revision])

  const visibility = result?.visibility
  const summaryVisible = result?.attemptStatus === 'completed' && visibility?.summaryVisible
  const resultState = result?.lifecycle === 'cancelled' ? 'cancelled' : result?.resultLocked ? 'locked' : result?.resultState
  const voided = result?.voided || result?.attemptStatus === 'voided'
  const available = resultState === 'available' && result?.runStatus !== 'paused'
  const canReview = available && !voided && summaryVisible && result?.lifecycle === 'ended'
    && result.runStatus === 'normal' && !result.activeAttemptId && result.canStartNewAttempt === false
    && visibility?.perItemReviewAllowed && (visibility.showAnswers || visibility.showExplanation)
  const canRetake = available && !result?.activeAttemptId && result?.canStartNewAttempt && result.remainingAttempts > 0

  const showSummary = available && !voided && summaryVisible
  const items = canReview ? result.items ?? [] : []
  const filterMistakes = visibility?.showAnswers && onlyIncorrect

  return (
    <main className="page result-page">
      <Link className="back-link" to="/tasks">← 返回任务列表</Link>
      <header className="page-header">
        <h1>考试结果</h1>
        {result && <p className="page-desc">{result.examTitle}{result.attemptNumber && `　·　第 ${result.attemptNumber} 次作答`}</p>}
      </header>
      {loading && <p className="empty card" role="status">正在查看结果…</p>}
      {error && <div className="empty card" role="alert">
        <p>{error}</p><button className="btn-secondary" onClick={() => setRevision(revision + 1)}>重新加载</button>
      </div>}
      {result && (
        <section className="card result-card">
          <div role="status" className="result-lead">
            <h2>{resultState === 'cancelled' ? '考试已取消' : resultState === 'locked' ? '结果已锁定'
              : result.runStatus === 'paused' ? '考试暂停中' : voided ? '本次作答已作废'
              : resultState === 'closing' ? '考试正在收尾'
              : result.submitted ? '作答已提交' : attemptLabels[result.attemptStatus] || '作答记录'}</h2>
            {result.submitted && (
              <p>{result.submittedAt ? `提交时间　${formatEnterpriseTime(result.submittedAt)}` : '已收到本次提交。'}</p>
            )}
          </div>
          {resultState === 'cancelled' && <p>{result.employeeVisibleReason || result.cancelNotice || '本场考试已取消。'}</p>}
          {resultState === 'locked' && <p>异常处理中，成绩暂不可见。请等待企业通知。</p>}
          {result.runStatus === 'paused' && resultState === 'available' && <p>请等待考试恢复，暂停期间不展示成绩和逐题内容。</p>}
          {resultState === 'closing' && <p>{result.neutralMessage || '正在确认考试状态，暂不公开成绩与逐题内容。'}</p>}
          {available && voided && result.employeeVisibleReason && <p>{result.employeeVisibleReason}</p>}
          {available && !voided && result.submitted && !summaryVisible && <p>成绩尚未公开，请稍后再查看。</p>}
          {showSummary && (
            <dl className="result-stats">
              {visibility?.showScore && result.totalScore != null && (
                <div className="detail-row">
                  <dt>本次得分{result.isOfficialAttempt && '（计入成绩）'}</dt>
                  <dd className="result-score">{result.maxScore != null ? `${result.totalScore} / ${result.maxScore}` : result.totalScore}</dd>
                </div>
              )}
              {visibility?.passConclusionVisible && visibility.passingScoreVisible && result.passingScore != null && (
                <div className="detail-row">
                  <dt>及格分</dt>
                  <dd>{result.passingScore}</dd>
                </div>
              )}
              {visibility?.passConclusionVisible && result.passed != null && (
                <div className="detail-row">
                  <dt>结论</dt>
                  <dd className={result.passed ? 'result-pass' : 'result-fail'}>
                    {result.passed ? '通过' : '未通过'}
                  </dd>
                </div>
              )}
              {visibility?.showCorrectCount && result.correctCount != null && (
                <div className="detail-row">
                  <dt>正确题数</dt>
                  <dd>{result.correctCount}</dd>
                </div>
              )}
              {visibility?.showWrongCount && result.wrongCount != null && (
                <div className="detail-row">
                  <dt>错误题数</dt>
                  <dd>{result.wrongCount}</dd>
                </div>
              )}
            </dl>
          )}
          {(available || result.activeAttemptId) && (
            <div className="button-row">
              {result.activeAttemptId ? <Link to={`/exams/${result.examId}`}>查看进行中的作答</Link>
                : canRetake && result.examId ? (
                  <>
                    <span>剩余 {result.remainingAttempts} 次考试机会</span>
                    <Link className="btn-primary" to={`/exams/${result.examId}`}>再次考试</Link>
                  </>
                ) : result.runStatus !== 'paused' && <span>本场已无后续参加机会。</span>}
            </div>
          )}
        </section>
      )}
      {result && <AttemptHistory result={result} available={available} />}
      {items.length > 0 && (
        <section className="review-section">
          <div className="task-toolbar">
            <h2>逐题回顾 <small>共 {items.length} 题</small></h2>
            {visibility?.showAnswers && items.some(item => item.isCorrect === false) && (
              <label className="review-filter">
                <input type="checkbox" checked={onlyIncorrect} onChange={(e) => setOnlyIncorrect(e.target.checked)} />
                只看错题
              </label>
            )}
          </div>
          <ol className="review-list">
            {items.map((item, index) => filterMistakes && item.isCorrect !== false ? null : (
              <li key={item.itemId} className="card review-item">
                <div className="review-item-header">
                  <span>第 {index + 1} 题</span>
                  {visibility?.showAnswers && item.score != null && (
                    <span>{visibility.showScore && item.earnedScore != null ? `得分 ${item.earnedScore} / ` : '分值 '}{item.score} 分</span>
                  )}
                  {visibility?.showAnswers && item.isCorrect != null && (
                    <span className={item.isCorrect ? 'result-pass' : 'result-fail'}>
                      {item.isCorrect ? '正确' : item.userAnswer?.length ? '错误' : '未作答'}
                    </span>
                  )}
                </div>
                {item.stem && <h3>{item.stem}</h3>}
                {visibility?.showAnswers && !!item.options?.length && (
                  <ul className="review-options">
                    {item.options.map(option => <li key={option.key}><strong>{option.key}</strong>{option.text}</li>)}
                  </ul>
                )}
                {visibility?.showAnswers && item.userAnswer && (
                  <p className="review-answer">你的答案：{item.userAnswer.join(', ') || '未作答'}</p>
                )}
                {visibility?.showAnswers && item.standardAnswer && (
                  item.type === 'essay' && item.standardAnswer.length > 1 ? (
                    <div className="review-answer">
                      参考答案（任一即可）
                      <ul>{item.standardAnswer.map((answer, i) => <li key={i}>{answer}</li>)}</ul>
                    </div>
                  ) : <p className="review-answer">标准答案：{item.standardAnswer.join(', ')}</p>
                )}
                {visibility?.showExplanation && item.explanation && (
                  <p className="review-explanation">解析：{item.explanation}</p>
                )}
              </li>
            ))}
          </ol>
        </section>
      )}
    </main>
  )
}
