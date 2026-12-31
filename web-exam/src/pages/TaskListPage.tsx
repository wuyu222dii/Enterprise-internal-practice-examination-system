import { useEffect, useMemo, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { ApiError, apiFetch } from '../api/client'
import { FiveDomainStatus } from '../FiveDomainStatus'
import { formatEnterpriseTime } from '../formatTime'
import type { ExamTask } from '../examLabels'

export default function TaskListPage() {
  const navigate = useNavigate()
  const [tasks, setTasks] = useState<ExamTask[]>([])
  const [examCodeFilter, setExamCodeFilter] = useState('')
  const [locateCode, setLocateCode] = useState('')
  const [locating, setLocating] = useState(false)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')

  useEffect(() => {
    const controller = new AbortController()
    const { signal } = controller
    async function load() {
      try {
        const { data } = await apiFetch<ExamTask[]>('/exams/tasks', { signal })
        if (!signal.aborted) setTasks(data)
      } catch (err) {
        if (!signal.aborted) setError(err instanceof Error ? err.message : '加载失败')
      } finally {
        if (!signal.aborted) setLoading(false)
      }
    }
    void load()
    return () => controller.abort()
  }, [])

  const filteredTasks = useMemo(() => {
    const query = examCodeFilter.trim().toLowerCase()
    if (!query) return tasks
    return tasks.filter((task) => {
      const code = String(task.examCode ?? '').toLowerCase()
      const title = String(task.title ?? '').toLowerCase()
      return code.includes(query) || title.includes(query)
    })
  }, [tasks, examCodeFilter])

  async function handleLocate(e: FormEvent) {
    e.preventDefault()
    const code = locateCode.trim()
    if (!code) {
      setError('请输入考试码')
      return
    }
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
      if (err instanceof ApiError) {
        setError(err.message || '未找到可参加的考试')
      } else {
        setError(err instanceof Error ? err.message : '未找到可参加的考试')
      }
    } finally {
      setLocating(false)
    }
  }

  return (
    <div className="page">
      <header className="page-header">
        <h1>考试任务</h1>
        <p className="page-desc">EX-02 输入考试码定位进入考试说明页</p>
      </header>

      {error && <p className="form-error">{error}</p>}

      <section className="card filter-bar">
        <form className="inline-form" onSubmit={(e) => void handleLocate(e)}>
          <label className="filter-label">
            考试码定位
            <input
              type="text"
              value={locateCode}
              onChange={(e) => setLocateCode(e.target.value.toUpperCase())}
              placeholder="例如 EX-DEMO1"
              autoComplete="off"
            />
          </label>
          <button type="submit" className="btn-primary" disabled={locating}>
            {locating ? '定位中…' : '进入考试'}
          </button>
        </form>
        <label className="filter-label">
          筛选已分配任务
          <input
            type="search"
            value={examCodeFilter}
            onChange={(e) => setExamCodeFilter(e.target.value)}
            placeholder="考试码或名称"
          />
        </label>
      </section>

      {loading ? (
        <p>加载中…</p>
      ) : filteredTasks.length === 0 ? (
        <section className="card">
          <p>{tasks.length === 0 ? '暂无考试任务' : '没有匹配的考试任务'}</p>
        </section>
      ) : (
        <ul className="task-list">
          {filteredTasks.map((task) => {
            const { id, title, examCode, lifecycle } = task
            return (
              <li key={id} className="card task-card">
                <div className="task-info">
                  <h2>{title || examCode}</h2>
                  {lifecycle !== 'cancelled' && <p className="task-meta">考试码：{examCode || '—'}</p>}
                  <FiveDomainStatus {...task} />
                  {task.canStartNewAttempt && task.remainingAttempts > 0 && <p className="task-meta">可在电脑端开卷</p>}
                  {task.attemptStatus === 'voided' && lifecycle !== 'cancelled' && (
                    <p className="task-meta">上次作答已作废。{task.employeeVisibleReason}</p>
                  )}
                  {task.latestAttemptId && !task.activeAttemptId && (
                    <Link to={`/attempts/${task.latestAttemptId}/result`}>查看最近一次作答结果</Link>
                  )}
                  {task.stopAttemptAt != null && (
                    <p className="task-meta">停止开卷：{formatEnterpriseTime(String(task.stopAttemptAt))}</p>
                  )}
                </div>
                <Link to={`/exams/${id}`} className="btn-primary btn-sm">
                  查看详情
                </Link>
              </li>
            )
          })}
        </ul>
      )}
    </div>
  )
}
