import { useCallback, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { apiFetch } from './api/client'
import { copyExam, lifecycleLabel, type Assignee, type Coverage, type MakeupCandidate } from './api/exams'
import { Stats } from './ExamStats'
import { usePageLoad } from './usePageLoad'

interface Breakdown {
  knowledgePoint: string
  drawn: number
  correct: number
  wrong: number
  unanswered: number
  accuracy: number | null
}

interface Analysis {
  departments: { departmentPath: string; assignedCount: number; passedCount: number; passRate: number | null }[]
  knowledgePoints: Breakdown[]
  questions: (Breakdown & {
    versionId: string
    versionNo: number
    stem: string
    options: { key: string; text: string; correct: boolean; count: number; rate: number | null }[]
  })[]
  incomplete: boolean
}

function percent(value: number | null) {
  return value == null ? '—' : Number(value.toFixed(2)) + '%'
}

function useReport<T>(examId: string, report: 'analysis' | 'coverage') {
  const [data, setData] = useState<T>()
  const [error, setError] = useState('')
  const read = useCallback(async (signal: AbortSignal) => {
    try {
      const result = await apiFetch<T>(`/admin/exams/${encodeURIComponent(examId)}/${report}`, { signal })
      if (!signal.aborted) {
        setData(result.data)
        setError('')
      }
    } catch (err) {
      if (signal.aborted) return
      setData(undefined)
      setError(err instanceof Error ? err.message : '读取报表失败')
    }
  }, [examId, report])
  const { loading, reload } = usePageLoad(read)
  return {
    data: loading ? undefined : data,
    fallback: loading ? <p role="status">正在读取报表…</p> :
      <div className="form-error" role="alert">{error} <button type="button" onClick={reload}>重试</button></div>,
  }
}

function useRows<T>(rows: T[], limit = 25) {
  const [page, setPage] = useState(1)
  const pages = Math.ceil(rows.length / limit)
  const current = Math.max(1, Math.min(page, pages))
  const offset = (current - 1) * limit
  return {
    items: rows.slice(offset, offset + limit),
    rewind: () => setPage(1),
    pager: pages > 1 && <div className="inline-form">
      <button type="button" disabled={current === 1} onClick={() => setPage(current - 1)}>上一页</button>
      <span>第 {current} / {pages} 页，共 {rows.length} 条</span>
      <button type="button" disabled={current === pages} onClick={() => setPage(current + 1)}>下一页</button>
    </div>,
  }
}

interface Picker {
  selected: string[]
  change: (next: string[]) => void
}

type RosterEntry = Assignee & Partial<MakeupCandidate>

function suggested(rows: RosterEntry[]) {
  return rows.filter(row => row.active && !row.passed && (row.status === '缺考' || row.status === '未通过')).map(row => row.employeeId)
}

export function Roster({ people, picker, coverage = false }: {
  people: RosterEntry[]
  picker?: Picker
  coverage?: boolean
}) {
  const [keyword, setKeyword] = useState('')
  const [status, setStatus] = useState('')
  const chosen = new Set(picker?.selected)
  const needle = keyword.trim().toLowerCase()
  const matches = people.filter(row => (status === '' || (status === 'selected' ? chosen.has(row.employeeId) : status === row.status))
    && [row.employeeNo, row.displayName, row.departmentPath].some(value => value?.toLowerCase().includes(needle)))
  const { items, pager, rewind } = useRows(matches)
  const eligible = new Set(people.filter(person => person.active && !person.passed).map(person => person.employeeId))
  const stale = picker?.selected.filter(id => !eligible.has(id)) ?? []
  return (
    <div>
      {picker && <>
        <p className="field-hint">默认选择在职的缺考及未通过员工。请单独复核无有效成绩人员，已达标或停用员工不能参加补考。</p>
        <div className="row-actions">
          <strong>已选 {chosen.size} 人</strong>
          <button type="button" className="btn-text" onClick={() => picker.change(suggested(people))}>重选缺考和未通过人员</button>
          <button type="button" className="btn-text" disabled={!chosen.size} onClick={() => picker.change([])}>清空已选</button>
        </div>
        {!!stale.length && <div role="alert" className="locked-banner">已有 {stale.length} 人不再符合补考条件。
          <button type="button" className="btn-text" onClick={() => picker.change(picker.selected.filter(id => !stale.includes(id)))}>移除失效人员</button>
        </div>}
      </>}
      <div className="filter-box report-filter">
        <input aria-label="搜索名单" type="search" value={keyword} placeholder="姓名、工号或部门" onChange={e => { setKeyword(e.target.value); rewind() }}
          onKeyDown={e => { if (e.key === 'Enter') e.preventDefault() }} />
        {coverage && <select value={status} aria-label="按达标状态筛选" onChange={e => {setStatus(e.target.value); rewind()}}>
          <option value="">全部状态</option>
          {picker && <option value="selected">仅看已选</option>}
          {['缺考', '未通过', '无有效成绩', '已通过'].map(label => <option key={label}>{label}</option>)}
        </select>}
        <span className="field-hint">共 {matches.length} 人</span>
      </div>
      <div className="roster-scroll">
        <table className="data-table">
          <thead><tr>{picker && <th>补考</th>}<th>工号</th><th>姓名</th><th>部门</th>{coverage && <th>达标情况</th>}</tr></thead>
          <tbody>
            {items.map(row => (
              <tr key={row.employeeId}>
                {picker && <td><input type="checkbox" aria-label={`安排 ${row.displayName}（${row.employeeNo}）补考`}
                  disabled={!row.active || row.passed}
                  checked={chosen.has(row.employeeId)}
                  onChange={e => picker.change(e.target.checked ? [...picker.selected, row.employeeId] : picker.selected.filter(id => id !== row.employeeId))}/></td>}
                <td>{row.employeeNo}</td><td>{row.displayName}{row.active === false && <span className="sub-line danger">已停用</span>}</td>
                <td>{row.departmentPath || '—'}</td>
                {coverage && <td><span className={row.passed ? 'badge ok' : 'badge warn'}>{row.status}</span></td>}
              </tr>
            ))}
            {!items.length && <tr><td colSpan={3 + Number(coverage) + Number(!!picker)}>没有匹配人员</td></tr>}
          </tbody>
        </table>
      </div>
      {pager}
    </div>
  )
}

export function MakeupRoster({ rootId, picker }: { rootId: string; picker: Picker }) {
  const { data, fallback } = useReport<Coverage>(rootId, 'coverage')
  if (!data) return fallback
  if (!data.canMakeup) return <p className="locked-banner">上一轮考试尚未结束，暂时无法安排补考。</p>
  return <Roster people={data.employees} picker={picker} coverage />
}

function CoverageTable({ data }: { data: Coverage }) {
  const navigate = useNavigate()
  const [selected, setSelected] = useState(() => suggested(data.employees))
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  async function create() {
    if (busy || !selected.length || !data.canMakeup) return
    setBusy(true)
    setError('')
    try {
      const id = await copyExam(data.rootExamId, selected)
      navigate(`/exams/${id}/wizard`)
    } catch (err) {
      setError(err instanceof Error ? err.message : '创建补考失败')
    } finally {
      setBusy(false)
    }
  }
  return (
    <>
      <h2>达标情况与补考</h2>
      <p className="page-desc">按原考试应考名单统计。任一已结束的有效场次通过即达标，每人只计一次。</p>
      <Stats values={{原场应考: data.assignedCount, 已达标: data.passedCount, 未达标: data.pendingCount,
        达标率: data.assignedCount ? percent(100 * data.passedCount / data.assignedCount) : null}} />
      <div className="row-actions round-list">
        {data.rounds.map(round => (
          <Link key={round.id} to={`/scores?examId=${round.id}`}>
            {round.id === data.rootExamId ? '原考' : '补考'} · {round.title}（{lifecycleLabel(round.lifecycle)}）
          </Link>
        ))}
      </div>
      {!data.canMakeup && <p className="locked-banner">仍有未结束的场次。待上轮补考结算后再安排下一轮。</p>}
      <fieldset className="roster-field" disabled={busy}>
        <Roster people={data.employees} coverage picker={data.canMakeup ? {selected, change: setSelected} : undefined} />
      </fieldset>
      {error && <p className="form-error" role="alert">{error}</p>}
      {data.canMakeup && <div className="form-actions">
        <button className="btn-primary" type="button" onClick={create} disabled={!selected.length || busy}>
          {busy ? '创建中…' : `创建补考草稿（${selected.length} 人）`}
        </button>
        <span className="field-hint">下一步可重新核对时间、人员、试题及公开设置。</span>
      </div>}
    </>
  )
}

export function CoverageReport({ examId }: { examId: string }) {
  const { data, fallback } = useReport<Coverage>(examId, 'coverage')
  return data ? <CoverageTable data={data} /> : fallback
}

function counts(row: Breakdown) {
  return <><td>{row.drawn}</td><td>{row.correct}</td><td>{row.wrong}</td><td>{row.unanswered}</td>
    <td><strong>{percent(row.accuracy)}</strong></td></>
}

function AnalysisTables({ data }: { data: Analysis }) {
  const [filter, setFilter] = useState('')
  const needle = filter.trim().toLowerCase()
  const questions = useRows(data.questions.filter(q => !needle || [q.stem, q.knowledgePoint, q.versionId]
    .some(value => value?.toLowerCase().includes(needle))))
  const points = useRows(data.knowledgePoints)
  const departments = useRows(data.departments)
  const columns = <><th>抽到</th><th>答对</th><th>答错</th><th>未答</th><th>已答正确率</th></>
  return (
    <>
      <h2>本场考试分析</h2>
      <p className="page-desc">每人仅统计计入成绩的试卷。未抽到的题不计入，正确率按已答题次计算。没有有效样本时显示“—”。</p>
      {data.incomplete && <p className="locked-banner">部分历史题目或答卷资料缺失，以下分析仅包含可核实的记录。</p>}
      <h3>部门通过率</h3>
      <p className="stub-note">按发布时的部门归属，以该部门应考人数为分母。</p>
      <table className="data-table">
        <thead><tr><th>部门</th><th>应考</th><th>已通过</th><th>通过率</th></tr></thead>
        <tbody>{departments.items.map(row => (
          <tr key={row.departmentPath}><td>{row.departmentPath || '未归档'}</td><td>{row.assignedCount}</td>
            <td>{row.passedCount}</td><td>{percent(row.passRate)}</td></tr>
        ))}
        {!departments.items.length && <tr><td colSpan={4}>暂无部门数据</td></tr>}</tbody>
      </table>
      {departments.pager}
      <h3>知识点表现</h3>
      <table className="data-table">
        <thead><tr><th>知识点</th>{columns}</tr></thead>
        <tbody>{points.items.map((row, i) => (
          <tr key={i}><td>{row.knowledgePoint || '未归类'}</td>{counts(row)}</tr>
        ))}
        {!points.items.length && <tr><td colSpan={6}>暂无知识点数据</td></tr>}</tbody>
      </table>
      {points.pager}
      <div className="filter-box report-filter">
        <h3>逐题分析与易错选项</h3>
        <input aria-label="检索考试题目" type="search" value={filter} placeholder="题干、知识点或版本编号"
          onChange={e => {setFilter(e.target.value); questions.rewind()}}/>
      </div>
      <p className="stub-note">选项占比按该题已答人数计算，多选题合计可超过 100%。展开题目查看各选项分布，橙色标记被误选的选项。</p>
      <table className="data-table">
        <thead><tr><th>试题 / 版本</th>{columns}</tr></thead>
        <tbody>{questions.items.map(row => (
          <tr key={row.versionId}>
            <td className="stem-cell">{row.stem || '未保留题干'}
              <small className="sub-line">{row.knowledgePoint || '未归类'} · v{row.versionNo} · {row.versionId}</small>
              {!!row.options?.length && <details className="option-stats">
                <summary>选项分布
                  {row.options.some(choice => !choice.correct && choice.count > 0) &&
                    <span className="badge warn">有误选</span>}
                </summary>
                {row.options.map(choice => <div key={choice.key}>
                  <span>{choice.key}. {choice.text}
                    {choice.correct ? <span className="badge ok">正确</span> :
                      choice.count > 0 && <span className="badge warn">误选</span>}
                  </span>
                  <strong>{choice.count} 人 · {percent(choice.rate)}</strong>
                </div>)}
              </details>}
            </td>
            {counts(row)}
          </tr>
        ))}
        {!questions.items.length && <tr><td colSpan={6}>暂无匹配题目</td></tr>}</tbody>
      </table>
      {questions.pager}
    </>
  )
}

export function AnalysisReport({ examId }: { examId: string }) {
  const { data, fallback } = useReport<Analysis>(examId, 'analysis')
  return data ? <AnalysisTables data={data} /> : fallback
}
