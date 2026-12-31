import { useCallback, useState } from 'react'
import { apiFetch } from '../api/client'
import { usePageLoad } from '../usePageLoad'
import './LearningPage.css'

interface Row {
  label: string
  suppressed: boolean
  participation?: number
  accuracy?: number
  weakTopics?: { bankName: string; name: string; accuracy: number }[]
}

interface Summary {
  month: string
  currentMonth: string
  hasRoster: boolean
  minPeople: number
  practice: Row[]
  mock: Row[]
}

function Rate({ value }: { value?: number }) {
  if (value == null) return <span className="page-desc">样本不足</span>
  return <span className="learning-rate">
    <span>{value}%</span><span className="learning-track" aria-hidden="true"><span style={{ width: value + '%' }} /></span>
  </span>
}

export default function LearningPage() {
  const [month, setMonth] = useState('')
  const [view, setView] = useState<'practice' | 'mock'>('practice')
  const [report, setReport] = useState<Summary>()
  const [error, setError] = useState('')

  const read = useCallback(async (signal: AbortSignal) => {
    setError('')
    try {
      const filter = month ? '?month=' + encodeURIComponent(month) : ''
      const { data } = await apiFetch<Summary>('/admin/learning/summary' + filter, { signal })
      if (!signal.aborted) setReport(data)
    } catch (err) {
      if (!signal.aborted) setError(err instanceof Error ? err.message : '学习汇总读取失败')
    }
  }, [month])

  const { loading, reload } = usePageLoad(read)
  const rows = report?.[view] ?? []

  return (
    <div className="page">
      <header className="page-header">
        <h1>学习汇总</h1>
        <p className="page-desc">按月查看企业与各部门的学习情况。员工个人学习记录仅本人可见。</p>
        <div className="page-actions">
          <label>统计月份 <input type="month" value={month || report?.month || ''} max={report?.currentMonth}
            onChange={e => setMonth(e.target.value)} /></label>
          <button onClick={reload} disabled={loading}>刷新</button>
        </div>
      </header>
      <section className="card" aria-busy={loading}>
        <div className="learning-tabs" role="group" aria-label="学习类型">
          <button aria-pressed={view === 'practice'} onClick={() => setView('practice')}>日常练习</button>
          <button aria-pressed={view === 'mock'} onClick={() => setView('mock')}>模拟考试</button>
        </div>
        {loading ? <p role="status">正在计算学习汇总…</p> : error ? <p className="form-error" role="alert">{error}</p>
          : !report?.hasRoster ? <p className="page-desc">本月没有留存的在职名单，无法计算部门数据。</p>
          : <>
            <p className="page-desc">
              {view === 'practice' ? '至少提交一道练习题计为参与。' : '完成评分的模拟考试计为参与，放弃的记录不计入。'}
              参与率按当月留存的在职名单计算，正确率按已答题次计算。
            </p>
            <table className="data-table learning-table">
              <thead><tr><th>企业 / 直属部门</th><th>参与率</th><th>正确率</th><th>薄弱知识点及正确率</th></tr></thead>
              <tbody>
                {rows.map(row => (
                  <tr key={row.label}>
                    <td>{row.label}</td>
                    {row.suppressed ? <td colSpan={3} className="page-desc">样本不足，已隐藏统计</td> : <>
                      <td><Rate value={row.participation} /></td>
                      <td><Rate value={row.accuracy} /></td>
                      <td>{row.weakTopics?.length ? (
                        <ul className="learning-topics">
                          {row.weakTopics.map((topic, index) =>
                            <li key={index}><span>{topic.bankName} · {topic.name}</span><strong>{topic.accuracy}%</strong></li>)}
                        </ul>
                      ) : <span className="page-desc">暂无可展示的薄弱项</span>}</td>
                    </>}
                  </tr>
                ))}
              </tbody>
            </table>
            <p className="page-desc">部门按员工的主部门统计。每项至少需要 {report.minPeople} 人参与，可能推算出个人表现的关联数据也会隐藏。薄弱项按正确率由低到高最多展示 5 项。</p>
          </>}
      </section>
    </div>
  )
}
