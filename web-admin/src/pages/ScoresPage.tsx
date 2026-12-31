import { Fragment, useEffect, useState } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { apiDownload, apiFetch } from '../api/client'
import { attemptStatusLabel, publishedExams, type AdminAttempt, type ExamSummary } from '../api/exams'
import ExamStats, { type ExamStatsData } from '../ExamStats'
import { formatEnterpriseTime } from '../formatTime'

interface ScoreRow {
  employeeId: string
  employeeNo: string
  displayName: string
  departmentPath: string
  participationStatus: string
  totalScore: number | null
  maxScore: number | null
  passed: boolean | null
  effectiveSeconds: number | null
  validAttempts: number
  totalAttempts: number
  officialAttemptId: string | null
  officialAttemptNumber: number | null
}

interface PagedRows<T> {
  page: number
  items: T[]
  total: number
}

interface ExportJob {
  jobId: string
  status: string
}

const PAGE_SIZE = 20

function Pagination({ page, total, goTo }: { page: number; total: number; goTo: (page: number) => void }) {
  const pages = Math.max(1, Math.ceil(total / PAGE_SIZE))
  if (pages === 1 && page === 1) return null
  return (
    <div className="inline-form">
      <button type="button" className="btn-secondary" disabled={page <= 1} onClick={() => goTo(Math.min(page - 1, pages))}>上一页</button>
      <span>第 {page} / {pages} 页，共 {total} 条</span>
      <button type="button" className="btn-secondary" disabled={page >= pages} onClick={() => goTo(page + 1)}>下一页</button>
    </div>
  )
}

function AttemptHistory({ examId, employee, scorePage }: { examId: string; employee: ScoreRow; scorePage: number }) {
  const [page, setPage] = useState(1)
  const [attempts, setAttempts] = useState<PagedRows<AdminAttempt> | null>(null)
  const [timeZone, setTimeZone] = useState<string>()
  const [error, setError] = useState('')
  const { employeeId } = employee
  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    const query = new URLSearchParams({ employeeId, page: String(page), pageSize: String(PAGE_SIZE) })
    apiFetch<PagedRows<AdminAttempt>>(`/admin/exams/${encodeURIComponent(examId)}/attempts?${query}`, { signal })
      .then(({ data, meta }) => {
        if (signal.aborted) return
        setTimeZone(meta.timezone)
        setAttempts(data)
      })
      .catch(err => {
        if (!signal.aborted) setError(err instanceof Error ? err.message : '加载尝试记录失败')
      })
    return () => controller.abort()
  }, [examId, employeeId, page])

  if (error) return <p className="form-error">{error}</p>
  if (!attempts) return <p>加载尝试记录中…</p>
  const back = new URLSearchParams({ employeeId, page: String(scorePage) })
  return (
    <>
      <h3>{employee.displayName} 的全部尝试</h3>
      <table className="data-table">
        <thead>
          <tr><th>序号</th><th>状态</th><th>开始时间</th><th>交卷时间</th><th>当次得分</th><th>操作</th></tr>
        </thead>
        <tbody>
          {attempts.items.map(attempt => (
            <tr key={attempt.attemptId}>
              <td>第 {attempt.attemptNumber} 次{employee.officialAttemptId === attempt.attemptId && '（计入成绩）'}</td>
              <td>{attemptStatusLabel(attempt)}</td>
              <td>{formatEnterpriseTime(attempt.startedAt, timeZone)}</td>
              <td>{formatEnterpriseTime(attempt.submittedAt, timeZone)}</td>
              <td>{attempt.totalScore == null ? '—' : `${attempt.totalScore} / ${attempt.maxScore ?? '—'}`}</td>
              <td>
                <Link to={`/exams/${examId}/attempts/${attempt.attemptId}?${back}`}>查看详情</Link>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      <Pagination page={page} total={attempts.total} goTo={next => { setAttempts(null); setPage(next) }} />
    </>
  )
}

export default function ScoresPage() {
  const [params, setParams] = useSearchParams()
  const [exams, setExams] = useState<ExamSummary[]>([])
  const requestedId = params.get('examId') ?? ''
  const examId = requestedId || exams[0]?.id || ''
  const employeeId = params.get('employeeId')
  const requestedPage = Number(params.get('page'))
  const page = Number.isSafeInteger(requestedPage) && requestedPage > 0 ? requestedPage : 1
  const [summary, setSummary] = useState<ExamStatsData | null>(null)
  const [scores, setScores] = useState<PagedRows<ScoreRow> | null>(null)
  const [refresh, setRefresh] = useState(0)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [success, setSuccess] = useState('')
  const [exportStatus, setExportStatus] = useState('')
  const [exporting, setExporting] = useState(false)

  useEffect(() => {
    let active = true
    publishedExams(requestedId)
      .then(choices => { if (active) setExams(choices) })
      .catch(err => { if (active) setError(err instanceof Error ? err.message : '加载考试列表失败') })
      .finally(() => { if (active) setLoading(false) })
    return () => { active = false }
  }, [requestedId])

  useEffect(() => {
    if (!examId) return
    const controller = new AbortController()
    const { signal } = controller
    const path = `/admin/exams/${encodeURIComponent(examId)}/scores`
    Promise.all([
      apiFetch<ExamStatsData>(`${path}/summary`, { signal }),
      apiFetch<PagedRows<ScoreRow>>(`${path}/employees?page=${page}&pageSize=${PAGE_SIZE}`, { signal }),
    ]).then(([stats, rows]) => {
      if (signal.aborted) return
      setSummary(stats.data)
      setScores(rows.data)
      setError('')
    }).catch(err => {
      if (!signal.aborted) setError(err instanceof Error ? err.message : '加载成绩数据失败')
    })
    return () => controller.abort()
  }, [examId, page, refresh])

  const cancelled = summary?.lifecycle === 'cancelled'
  const ready = summary?.examId === examId && scores?.page === page
  const canExport = ready && (!summary.resultLocked || cancelled)

  async function handleExport() {
    if (!examId || !canExport || exporting) return
    setExporting(true)
    setExportStatus('正在创建导出任务…')
    setError('')
    setSuccess('')
    try {
      const { data } = await apiFetch<ExportJob>(`/admin/exams/${examId}/exports`, {
        method: 'POST',
        body: JSON.stringify({ format: 'xlsx' }),
      })
      setExportStatus(`任务 ${data.jobId} 状态：${data.status}`)
      await pollExportJob(data.jobId)
    } catch (err) {
      setError(err instanceof Error ? err.message : '导出失败')
      setExportStatus('')
    } finally {
      setExporting(false)
    }
  }

  async function pollExportJob(jobId: string) {
    for (let i = 0; i < 20; i++) {
      const { data } = await apiFetch<ExportJob>(`/admin/exports/${jobId}`)
      setExportStatus(`任务 ${data.jobId} 状态：${data.status}`)
      if (data.status === 'completed') {
        await apiDownload(`/admin/exports/${jobId}/download`, `export-${jobId}.xlsx`)
        setSuccess('导出完成，已开始下载（含成绩与作答两个工作表）')
        return
      }
      if (data.status === 'failed') {
        setError('导出任务失败')
        return
      }
      await new Promise((resolve) => setTimeout(resolve, 500))
    }
    setError('导出仍在处理，请稍后重试下载')
  }

  return (
    <div className="page">
      <header className="page-header">
        <h1>成绩与报表</h1>
        <p className="page-desc">按发布时的应考名单汇总。最高有效分计入成绩，同分取最早交卷的一次。</p>
      </header>
      {error && <p className="form-error">{error}</p>}
      {success && <p className="form-success">{success}</p>}

      <section className="card">
        <h2>选择考试</h2>
        <div className="inline-form">
          <label>
            考试
            <select value={examId} onChange={(e) => {
              setParams({ examId: e.target.value })
              setSuccess('')
              setError('')
              setExportStatus('')
            }} disabled={loading || exporting}>
              <option value="" disabled>请选择考试</option>
              {exams.map(exam => <option key={exam.id} value={exam.id}>{exam.title}</option>)}
            </select>
          </label>
          <button type="button" className="btn-secondary" disabled={!examId} onClick={() => {
            setScores(null)
            setRefresh(value => value + 1)
          }}>刷新成绩</button>
          <button type="button" className="btn-primary" onClick={handleExport} disabled={!canExport || exporting}>
            {cancelled ? '导出历史记录' : '导出 Excel'}
          </button>
          {examId && <Link to={`/monitor?examId=${examId}`}>考试监控</Link>}
        </div>
        {exportStatus && <p className="stub-note">{exportStatus}</p>}
        {!loading && !examId && <p className="stub-note">暂无已发布考试，请在考试列表中查看其他场次。</p>}
      </section>

      {ready && (
        <>
          <section className="card monitor-dense">
            <h2>成绩汇总</h2>
            <ExamStats data={summary} />
          </section>
          <section className="card">
            <h2>员工成绩</h2>
            <p className="page-desc">共 {scores.total} 人。展开员工的全部尝试，在详情中查看试卷或作废指定尝试。</p>
            <div style={{ overflowX: 'auto' }}>
              <table className="data-table">
                <thead>
                  <tr>
                    <th>姓名 / 工号</th><th>部门</th><th>参与状态</th><th>得分 / 满分</th>
                    <th>结论</th><th>有效用时</th><th>计入成绩</th><th>有效 / 总次数</th><th>操作</th>
                  </tr>
                </thead>
                <tbody>
                  {scores.items.map(row => {
                    const expanded = row.employeeId === employeeId
                    return (
                      <Fragment key={row.employeeId}>
                        <tr>
                          <td>{row.displayName}<br />{row.employeeNo}</td>
                          <td>{row.departmentPath || '—'}</td>
                          <td>{row.participationStatus}</td>
                          <td>{row.totalScore == null ? '—' : `${row.totalScore} / ${row.maxScore ?? '—'}`}</td>
                          <td>{row.passed == null ? '—' : row.passed ? '通过' : '未通过'}</td>
                          <td>{row.effectiveSeconds == null ? '—' : `${row.effectiveSeconds} 秒`}</td>
                          <td>{row.officialAttemptNumber == null ? '—' : `第 ${row.officialAttemptNumber} 次`}</td>
                          <td>{row.validAttempts} / {row.totalAttempts}</td>
                          <td>{row.totalAttempts > 0 ? (
                            <button type="button" className="btn-text" aria-expanded={expanded}
                              onClick={() => setParams({ examId, page: String(page), ...(!expanded && { employeeId: row.employeeId }) })}>
                              {expanded ? '收起尝试' : '全部尝试'}
                            </button>
                          ) : '—'}</td>
                        </tr>
                        {expanded && row.totalAttempts > 0 && (
                          <tr>
                            <td colSpan={9}>
                              <AttemptHistory examId={examId} employee={row} scorePage={page} />
                            </td>
                          </tr>
                        )}
                      </Fragment>
                    )
                  })}
                </tbody>
              </table>
            </div>
            <Pagination page={page} total={scores.total} goTo={next => {
              setScores(null)
              setParams({ examId, page: String(next) })
            }} />
          </section>
        </>
      )}
    </div>
  )
}
