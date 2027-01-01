import { useEffect, useMemo, useState, type FormEvent } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { ApiError, apiFetch } from '../api/client'
import { FiveDomainStatus } from '../FiveDomainStatus'
import { formatEnterpriseTime } from '../formatTime'
import type { ExamTask } from '../examLabels'

const filters = ['全部', '待开始', '进行中', '可重考', '已完成'] as const

function personalStatus(task: ExamTask) {
  if (task.lifecycle === 'cancelled') return
  if (task.activeAttemptId) return '进行中'
  if (task.canStartNewAttempt && task.latestAttemptId) return '可重考'
  if (task.attemptStatus === 'completed' || task.participationLabel === '已交卷') return '已完成'
  if (task.lifecycle === 'notStarted' || task.canStartNewAttempt) return '待开始'
}

function taskOrder(task: ExamTask) {
  if (task.activeAttemptId) return 0
  if (task.canStartNewAttempt) return 1
  if (task.lifecycle === 'notStarted') return 2
  if (task.lifecycle === 'closing') return 3
  return task.lifecycle === 'cancelled' ? 5 : 4
}

function taskTime(task: ExamTask) {
  const time = task.lifecycle === 'notStarted' ? task.openStartAt : task.stopAttemptAt
  return time ? Date.parse(time) : 0
}

export default function TaskListPage() {
  const navigate = useNavigate()
  const [tasks, setTasks] = useState<ExamTask[]>([])
  const [examCodeFilter, setExamCodeFilter] = useState('')
  const [status, setStatus] = useState<typeof filters[number]>('全部')
  const [locateCode, setLocateCode] = useState('')
  const [locating, setLocating] = useState(false)
  const [loadError, setLoadError] = useState('')
  const [revision, setRevision] = useState(0)
  const [loading, setLoading] = useState(true)
  const { state } = useLocation()
  const [error, setError] = useState(state?.invalidExam ? '未找到可参加的考试，请从任务列表重新选择。' : '')

  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    async function load() {
      try {
        const { data } = await apiFetch<ExamTask[]>('/exams/tasks', { signal })
        if (!signal.aborted) setTasks(data)
      } catch (err) {
        if (!signal.aborted) setLoadError(err instanceof Error ? err.message : '加载失败')
      } finally {
        if (!signal.aborted) setLoading(false)
      }
    }
    void load()
    return () => controller.abort()
  }, [revision])

  const filteredTasks = useMemo(() => {
    const query = examCodeFilter.trim().toLowerCase()
    return tasks.filter((task) => {
      if (status !== '全部' && personalStatus(task) !== status) return false
      const code = String(task.examCode ?? '').toLowerCase()
      const title = String(task.title ?? '').toLowerCase()
      return code.includes(query) || title.includes(query)
    }).sort((a, b) => {
      const priority = taskOrder(a)
      return priority - taskOrder(b) || (priority < 3 ? taskTime(a) - taskTime(b) : taskTime(b) - taskTime(a))
    })
  }, [tasks, examCodeFilter, status])

  async function handleLocate(e: FormEvent) {
    e.preventDefault()
    const code = locateCode.trim()
    if (!code) {
      setError('请输入考试码')
      return
    }
    if (locating) return
    setLocating(true)
    setError('')
    try {
      const { data } = await apiFetch<ExamTask>(`/exams/locate?examCode=${encodeURIComponent(code)}`)
      const id = String(data.id ?? '')
      if (!id) {
        throw new Error('未找到可参加的考试')
      }
      navigate(`/exams/${id}`)
    } catch (err) {
      setError(err instanceof ApiError && err.status < 500
        ? '未找到可参加的考试，请检查考试码或联系管理员。'
        : '暂时无法查找考试，请稍后重试。')
    } finally {
      setLocating(false)
    }
  }

  return (
    <main className="page">
      <header className="page-header">
        <h1>考试任务</h1>
        <p className="page-desc">选择已分配的考试，或使用小程序里的考试码查找。确认开卷后才开始计时。</p>
      </header>
      <section className="card locate-panel">
        <form className="inline-form" onSubmit={handleLocate}>
          <label htmlFor="locator">考试码定位</label>
          <input id="locator" value={locateCode} onChange={(e) => setLocateCode(e.target.value.toUpperCase())}
            placeholder="输入完整考试码" autoComplete="off" required />
          <button className="btn-primary" disabled={locating}>{locating ? '定位中…' : '查找考试'}</button>
        </form>
        {error && <p className="form-error" role="alert">{error}</p>}
      </section>
      <div className="task-toolbar">
        <h2>已分配的考试 {!(loading || loadError) && <small>{filteredTasks.length} 场</small>}</h2>
        <div className="task-filters" role="group" aria-label="任务状态">
          {filters.map(filter => (
            <button key={filter} type="button" aria-pressed={status === filter}
              onClick={() => setStatus(filter)}>{filter}</button>
          ))}
        </div>
        <input type="search" aria-label="筛选已分配任务" value={examCodeFilter}
          onChange={(e) => setExamCodeFilter(e.target.value)} placeholder="按名称或考试码筛选" />
      </div>
      {loading ? (
        <p className="card empty" role="status">正在获取考试任务…</p>
      ) : loadError ? (
        <div className="card empty" role="alert">
          <p>{loadError}</p>
          <button className="btn-secondary" onClick={() => {
            setLoading(true)
            setLoadError('')
            setRevision(revision + 1)
          }}>重新加载</button>
        </div>
      ) : filteredTasks.length === 0 ? (
        <section className="card empty" role="status">
          {tasks.length === 0 ? '暂无考试任务' : (
            <><p>没有匹配的考试任务</p>
              <button className="btn-text" onClick={() => { setExamCodeFilter(''); setStatus('全部') }}>清除筛选</button></>
          )}
        </section>
      ) : (
        <ul className="task-list">
          {filteredTasks.map((task) => {
            const { id, title, examCode, lifecycle, activeAttemptId } = task
            const active = activeAttemptId && !task.resultLocked && lifecycle !== 'cancelled'
            const retake = personalStatus(task) === '可重考'
            return (
              <li key={id} className="card task-card">
                <div className="task-heading">
                  <h3>{task.isMakeup && '补考 · '}{title || '考试任务'}</h3>
                  {lifecycle !== 'cancelled' && examCode && <span>考试码　{examCode}</span>}
                </div>
                <FiveDomainStatus {...task} />
                {task.attemptStatus === 'voided' && lifecycle !== 'cancelled' && (
                  <p className="form-error">上次作答已作废。{task.employeeVisibleReason}</p>
                )}
                <div className="task-actions">
                  <div>
                    {task.openStartAt && <p>开放时间　{formatEnterpriseTime(task.openStartAt)}</p>}
                    {task.stopAttemptAt && <p>停止新开卷　{formatEnterpriseTime(task.stopAttemptAt)}</p>}
                    <p>每次 {task.durationMinutes} 分钟　已用 {task.usedAttempts} / {task.maxAttempts} 次</p>
                  </div>
                  <div className="button-row">
                    {task.latestAttemptId && <Link to={`/attempts/${task.latestAttemptId}/result`}>历次作答与成绩</Link>}
                    <Link className={active || retake ? 'btn-primary' : 'btn-secondary'} to={`/exams/${id}`}>
                      {active ? task.attemptStatus === 'submitting' ? '查看交卷进度' : '继续考试'
                        : retake ? '再次考试' : '查看详情'}
                    </Link>
                  </div>
                </div>
              </li>
            )
          })}
        </ul>
      )}
    </main>
  )
}
