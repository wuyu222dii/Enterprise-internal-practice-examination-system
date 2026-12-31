import { confirmAction } from '../confirmAction'
import { useEffect, useMemo, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { ApiError, apiFetch } from '../api/client'
import { MakeupRoster, Roster } from '../ExamReports'
import type { Assignee } from '../api/exams'
import { enterpriseDateTime, enterpriseInstant, ENTERPRISE_TIMEZONE } from '../formatTime'

interface QuestionBankSummary {
  id: string
  name: string
  status: string
  activeQuestionCount?: number
}

interface DepartmentDto {
  id: string
  name: string
  path: string
  status: string
  children?: DepartmentDto[]
}

interface EmployeeSummary {
  id: string
  employeeNo: string
  displayName: string
  status: string
}

interface PagedEmployees {
  items: EmployeeSummary[]
  total: number
  page: number
  pageSize: number
}

interface RuleLine {
  bankId: string
  type: string
  categoryId?: string
  knowledgePointId?: string
  difficulty?: string
  drawCount: number
  scorePerQuestion: number
}

interface FilterOption {
  id: string
  name: string
}

interface BasicSettings {
  title?: string
  description?: string | null
  openStartAt?: string | null
  stopAttemptAt?: string | null
}

interface ExamDraft extends BasicSettings {
  makeupOf?: string
  lifecycle: string
  wizardConfig: {
    basic?: BasicSettings
    rules?: {
      paperMode?: 'rules' | 'fixedBank'
      fixedBankId?: string
      scorePerQuestion?: number
      ruleLines?: RuleLine[]
      durationMinutes?: number
      maxAttempts?: number
      passingScore?: number
    }
    assignments?: { mode: string; employeeIds?: string[]; departmentIds?: string[]; employeeNos?: string[] }
    resultPolicy?: {
      revealTiming?: 'afterSubmit' | 'afterExamEnd'
      showScore?: boolean
      showPassConclusion?: boolean
      passConclusionVisible?: boolean
      passingScoreVisible?: boolean
      showCorrectCount?: boolean
      showWrongCount?: boolean
      showAnswers?: boolean
      perItemReviewAllowed?: boolean
      showExplanation?: boolean
    }
  }
}

interface PreflightIssue {
  code: string
  message: string
  ruleLineIndex?: number
  required?: number
  available?: number
}

interface PreflightResult {
  examId: string
  ready: boolean
  passed: boolean
  issues: PreflightIssue[]
  previewToken: string
  assignees: Assignee[]
  invalidAssignees: string[]
  duplicateAssignees: string[]
  reusedQuestions: { versionId: string; stem: string }[]
}

function ReusedQuestions({ questions }: { questions: PreflightResult['reusedQuestions'] }) {
  const [filter, setFilter] = useState('')
  const [limit, setLimit] = useState(20)
  const needle = filter.trim().toLowerCase()
  const matches = questions.filter(row => !needle || row.stem.toLowerCase().includes(needle) || row.versionId.toLowerCase().includes(needle))
  return (
    <details>
      <summary>核对已公开题目（{questions.length} 道）</summary>
      <input type="search" placeholder="题干或版本编号" aria-label="查找已公开题目" value={filter}
        onKeyDown={e => { if (e.key === 'Enter') e.preventDefault() }}
        onChange={e => { setFilter(e.target.value); setLimit(20) }}/>
      {!matches.length && <p className="stub-note">没有匹配题目。</p>}
      <ol className="answer-list roster-scroll">
        {matches.slice(0, limit).map(row => <li key={row.versionId}>{row.stem} <small className="sub-line">{row.versionId}</small></li>)}
      </ol>
      {limit < matches.length && <button type="button" onClick={() => setLimit(limit + 20)}>查看更多（{limit}/{matches.length}）</button>}
    </details>
  )
}

function rosterChanges(before: Assignee[], after: Assignee[]) {
  const earlier = new Map(before.map(row => [row.employeeId, row]))
  const added: string[] = []
  const updated: string[] = []
  for (const person of after) {
    const last = earlier.get(person.employeeId)
    if (!last) added.push(person.employeeNo)
    else if (last.departmentPath !== person.departmentPath || last.displayName !== person.displayName || last.employeeNo !== person.employeeNo) updated.push(person.employeeNo)
    earlier.delete(person.employeeId)
  }
  return [
    added.length ? '新增 ' + added.join('、') : '',
    earlier.size ? '移除 ' + [...earlier.values()].map(item => item.employeeNo).join('、') : '',
    updated.length ? '信息变动 ' + updated.join('、') : '',
  ].filter(Boolean).join('。')
}

const STEPS = ['基本信息', '组卷', '应考人员', '可见性', '复核发布'] as const

const DIFFICULTIES: Record<string, string> = { easy: '简单', medium: '中等', hard: '困难' }

const TYPE_OPTIONS = [
  { value: '', label: '全部题型' },
  { value: 'singleChoice', label: '单选' },
  { value: 'multipleChoice', label: '多选' },
  { value: 'trueFalse', label: '判断' },
  { value: 'essay', label: '解答题' },
]

function flattenDepartments(nodes: DepartmentDto[]): DepartmentDto[] {
  const result: DepartmentDto[] = []
  function walk(list: DepartmentDto[]) {
    for (const node of list) {
      result.push(node)
      if (node.children?.length) walk(node.children)
    }
  }
  walk(nodes)
  return result
}

function emptyRule(bankId: string): RuleLine {
  return { bankId, type: 'singleChoice', drawCount: 5, scorePerQuestion: 1 }
}

function FilterOptions({ options, selected }: { options?: FilterOption[]; selected?: string }) {
  return (
    <>
      <option value="">不限</option>
      {selected && !options?.some(option => option.id === selected) && (
        <option value={selected}>{selected}</option>
      )}
      {options?.map(option => <option key={option.id} value={option.id}>{option.name}</option>)}
    </>
  )
}

export default function ExamWizardPage() {
  const { id } = useParams<{ id: string }>()
  const navigate = useNavigate()
  const isNew = !id

  const [step, setStep] = useState(0)
  const [createdId, setCreatedId] = useState('')
  const examId = id || createdId
  const [banks, setBanks] = useState<QuestionBankSummary[]>([])
  const [departments, setDepartments] = useState<DepartmentDto[]>([])
  const [employees, setEmployees] = useState<PagedEmployees>({ items: [], total: 0, page: 1, pageSize: 50 })
  const [loadingEmployees, setLoadingEmployees] = useState(false)
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState('')
  const [success, setSuccess] = useState('')
  const [preview, setPreview] = useState<(PreflightResult & { reason: string }) | null>(null)
  const [changes, setChanges] = useState('')
  const [reuse, setReuse] = useState(false)
  const [reason, setReason] = useState('')
  const [makeupOf, setMakeupOf] = useState('')
  const authorization = reuse ? reason.trim() : ''
  const publishable = preview?.ready && !!preview.previewToken && preview.reason === authorization && (!reuse || !!authorization)
  const preflightIssues = preview?.issues ?? []

  const [initial, setInitial] = useState<BasicSettings | null>(null)
  const [timeZone, setTimeZone] = useState(ENTERPRISE_TIMEZONE)
  const [title, setTitle] = useState('')
  const [description, setDescription] = useState('')
  const [stopAttemptAt, setStopAttemptAt] = useState('')
  const [openStartAt, setOpenStartAt] = useState('')
  const [ruleLines, setRuleLines] = useState<RuleLine[]>([emptyRule('')])
  const [filters, setFilters] = useState<Record<string, FilterOption[]>>({})
  const [paperMode, setPaperMode] = useState<'rules' | 'fixedBank'>('rules')
  const [fixedBankId, setFixedBankId] = useState('')
  const [fixedScorePerQuestion, setFixedScorePerQuestion] = useState(1)
  const [durationMinutes, setDurationMinutes] = useState(60)
  const [maxAttempts, setMaxAttempts] = useState(1)
  const [passingScore, setPassingScore] = useState(3)
  const [assigneeMode, setAssigneeMode] = useState('selected')
  const [departmentIds, setDepartmentIds] = useState<string[]>([])
  const [employeeIds, setEmployeeIds] = useState<string[]>([])
  const [employeeNosText, setEmployeeNosText] = useState('')
  const [showScore, setShowScore] = useState(true)
  const [showAnswers, setShowAnswers] = useState(false)
  const [revealTiming, setRevealTiming] = useState<'afterSubmit' | 'afterExamEnd'>('afterSubmit')
  const [showPassConclusion, setShowPassConclusion] = useState(false)
  const [showCorrectCount, setShowCorrectCount] = useState(false)
  const [showWrongCount, setShowWrongCount] = useState(false)
  const [passingScoreVisible, setPassingScoreVisible] = useState(false)
  const [showExplanation, setShowExplanation] = useState(false)

  const flatDepartments = useMemo(() => flattenDepartments(departments), [departments])
  const selectedFixedBank = banks.find((bank) => bank.id === fixedBankId)
  const fixedQuestionCount = selectedFixedBank?.activeQuestionCount ?? 0
  const fixed = paperMode === 'fixedBank'
  const questionCount = fixed ? fixedQuestionCount : ruleLines.reduce((n, line) => n + line.drawCount, 0)
  const totalMaxScore = (fixed
    ? fixedQuestionCount * Math.round(fixedScorePerQuestion * 100)
    : ruleLines.reduce((n, line) => n + line.drawCount * Math.round(line.scorePerQuestion * 100), 0)) / 100

  useEffect(() => {
    // Switching from the create URL to this saved draft must not overwrite edits on the next step.
    if (createdId && (!id || id === createdId)) return
    const controller = new AbortController()
    const options = { signal: controller.signal }
    async function loadDraft() {
      try {
        const [bankRes, deptRes, empRes, draftRes] = await Promise.all([
          apiFetch<QuestionBankSummary[]>('/question-banks', options),
          apiFetch<DepartmentDto[]>('/departments?format=tree', options),
          apiFetch<PagedEmployees>('/employees?status=active&page=1&pageSize=50', options),
          id ? apiFetch<ExamDraft>(`/admin/exams/${id}`, options) : null,
        ])
        if (controller.signal.aborted) return
        const exam = draftRes?.data
        if (exam && (exam.lifecycle !== 'draft' || !exam.wizardConfig)) {
          throw new Error('此考试无法编辑，请返回考试列表查看状态。')
        }
        const zone = draftRes?.meta.timezone ?? bankRes.meta.timezone ?? ENTERPRISE_TIMEZONE
        const active = bankRes.data.filter(bank => bank.status === 'active')
        setTimeZone(zone)
        setBanks(active)
        setDepartments(deptRes.data)
        setEmployees(empRes.data)
        const { basic, rules, assignments, resultPolicy } = exam?.wizardConfig ?? {}
        const settings = { ...exam, ...basic }
        setTitle(settings.title === '未命名考试' ? '' : settings.title ?? '')
        setDescription(settings.description ?? '')
        setOpenStartAt(enterpriseDateTime(settings.openStartAt, zone))
        setStopAttemptAt(enterpriseDateTime(settings.stopAttemptAt, zone))
        setRuleLines(rules?.ruleLines?.length
          ? rules.ruleLines.map(line => ({ ...line, type: line.type ?? '' }))
          : [emptyRule(active[0]?.id ?? '')])
        setPaperMode(rules?.paperMode ?? 'rules')
        setFixedBankId(rules?.fixedBankId ?? active[0]?.id ?? '')
        setFixedScorePerQuestion(rules?.scorePerQuestion ?? 1)
        setDurationMinutes(rules?.durationMinutes ?? 60)
        setMaxAttempts(rules?.maxAttempts ?? 1)
        setPassingScore(rules?.passingScore ?? 3)
        setMakeupOf(exam?.makeupOf ?? '')
        setAssigneeMode(!exam?.makeupOf && assignments?.mode === 'allActive' ? 'allActive' : 'selected')
        setDepartmentIds(assignments?.departmentIds ?? [])
        setEmployeeIds(assignments?.employeeIds ?? [])
        setEmployeeNosText(assignments?.employeeNos?.join('\n') ?? '')
        setRevealTiming(resultPolicy?.revealTiming ?? 'afterSubmit')
        setShowScore(resultPolicy?.showScore ?? true)
        const showPass = resultPolicy?.showPassConclusion ?? resultPolicy?.passConclusionVisible ?? false
        setShowPassConclusion(showPass)
        setPassingScoreVisible(showPass && Boolean(resultPolicy?.passingScoreVisible))
        setShowCorrectCount(Boolean(resultPolicy?.showCorrectCount))
        setShowWrongCount(Boolean(resultPolicy?.showWrongCount))
        setShowAnswers(resultPolicy?.showAnswers ?? (resultPolicy?.showExplanation == null && Boolean(resultPolicy?.perItemReviewAllowed)))
        setShowExplanation(Boolean(resultPolicy?.showExplanation))
        setInitial(settings)
      } catch (err) {
        if (!controller.signal.aborted) setError(err instanceof Error ? err.message : '加载草稿失败')
      }
    }
    void loadDraft()
    return () => controller.abort()
  }, [id, createdId])

  useEffect(() => {
    if (step !== 1 || fixed) return
    // Multiple rules often refer to the same question bank or category.
    const paths = new Map<string, string>()
    for (const { bankId, categoryId } of ruleLines) {
      if (bankId && !filters[bankId]) paths.set(bankId, `/question-banks/${encodeURIComponent(bankId)}/categories`)
      if (categoryId && !filters[categoryId]) paths.set(categoryId, `/categories/${encodeURIComponent(categoryId)}/knowledge-points`)
    }
    if (!paths.size) return
    const controller = new AbortController()
    const { signal } = controller
    Promise.all([...paths].map(async ([key, path]) => {
      const { data } = await apiFetch<FilterOption[]>(path, { signal })
      return [key, data] as const
    })).then(entries => {
      if (!signal.aborted) setFilters(prev => ({ ...prev, ...Object.fromEntries(entries) }))
    }).catch(err => {
      if (!signal.aborted) setError(err instanceof Error ? err.message : '加载分类与知识点失败')
    })
    return () => controller.abort()
  }, [step, fixed, ruleLines, filters])

  async function loadMoreEmployees() {
    setLoadingEmployees(true)
    setError('')
    try {
      const { data } = await apiFetch<PagedEmployees>(`/employees?status=active&page=${employees.page + 1}&pageSize=50`)
      setEmployees({ ...data, items: [...employees.items, ...data.items] })
    } catch (err) {
      setError(err instanceof Error ? err.message : '加载更多员工失败')
    } finally {
      setLoadingEmployees(false)
    }
  }

  async function ensureExam(): Promise<string> {
    if (examId) return examId
    const { data } = await apiFetch<{ id: string }>('/admin/exams', {
      method: 'POST',
      body: JSON.stringify({ title: title || '未命名考试' }),
    })
    setCreatedId(data.id)
    return data.id
  }

  function updateRule(index: number, patch: Partial<RuleLine>) {
    setRuleLines((prev) => prev.map((line, i) => (i === index ? { ...line, ...patch } : line)))
  }

  function assigneePayload() {
    if (makeupOf) return { mode: 'selected', employeeIds }
    if (assigneeMode === 'selected') {
      const employeeNos = employeeNosText
        .split(/[\s,;]+/)
        .map((item) => item.trim())
        .filter(Boolean)
      return { mode: 'selected', employeeIds, employeeNos, departmentIds }
    }
    return { mode: 'allActive' }
  }

  function assigneeLabel() {
    if (makeupOf) return `关联补考 · 已选 ${employeeIds.length} 人`
    if (assigneeMode === 'selected') {
      return `${departmentIds.length} 个部门及其下级 · 手选 ${employeeIds.length} 人 · 另填 ${assigneePayload().employeeNos?.length ?? 0} 个工号`
    }
    return '全部在职员工'
  }

  function moveTo(next: number) {
    setPreview(null)
    setChanges('')
    setReuse(false)
    setReason('')
    setSuccess('')
    setError('')
    setStep(next)
    document.getElementById('exam-steps')?.focus()
  }

  async function reviewAndPublish(path: string, checkOnly: boolean) {
    const approval = { reuseConfirmed: reuse, reuseReason: authorization }
    if (!checkOnly && publishable && preview) {
      const message = `确认发布「${title}」？共 ${preview.assignees.length} 人。发布后试题、人员及考试规则将固定。`
        + (reuse ? `允许复用 ${preview.reusedQuestions.length} 道已公开题，理由与操作人将写入审计。` : '')
      if (!await confirmAction(message, '确认发布')) return
      await apiFetch(`${path}/publish`, {
        method: 'POST',
        body: JSON.stringify({ ...approval, previewToken: preview.previewToken }),
      })
      navigate('/exams', { replace: true })
      return
    }
    await apiFetch(`${path}/wizard/review`, { method: 'PUT', body: JSON.stringify({ acknowledged: true }) })
    const { data } = await apiFetch<PreflightResult>(`${path}/preflight`, { method: 'POST', body: JSON.stringify(approval) })
    const changed = reuse && preview && (data.reusedQuestions.length !== preview.reusedQuestions.length
      || data.reusedQuestions.some((q, i) => q.versionId !== preview.reusedQuestions[i].versionId))
    if (changed) {
      setReuse(false)
      setReason('')
      setError('已公开题目清单发生变化，请重新核对后再预检。')
    }
    setChanges(preview ? rosterChanges(preview.assignees, data.assignees) : '')
    setPreview({ ...data, ready: !changed && data.ready, reason: authorization })
    requestAnimationFrame(() => document.getElementById('preflight')?.focus())
  }

  async function saveStep(draftOnly: boolean, checkOnly = false) {
    if (!initial || loading) return
    setLoading(true)
    setError('')
    setSuccess('')
    try {
      if (step === 4) {
        await reviewAndPublish(`/admin/exams/${examId}`, checkOnly)
        return
      }
      let payload
      if (step === 0) {
        const start = enterpriseInstant(openStartAt, timeZone, initial.openStartAt)
        const stop = enterpriseInstant(stopAttemptAt, timeZone, initial.stopAttemptAt)
        if (!draftOnly && (!title.trim() || title.trim() === '未命名考试' || !start || !stop || Date.parse(stop) <= Date.parse(start))) {
          throw new Error('请填写考试标题，并确保停止新开卷时间晚于开放开始时间。')
        }
        if (!draftOnly && stop && Date.parse(stop) <= Date.now()) {
          throw new Error('停止新开卷时间必须晚于当前时间。')
        }
        payload = { title: title.trim() || '未命名考试', description, openStartAt: start, stopAttemptAt: stop }
      } else if (step === 1) {
        if (!draftOnly) {
          if (fixed ? !selectedFixedBank : ruleLines.some(line => !banks.some(bank => bank.id === line.bankId))) {
            throw new Error('请选择可用题库。')
          }
          if (questionCount < 1 || questionCount > 100 || (!fixed && ruleLines.length > 50)) {
            throw new Error('试卷应有 1 至 100 题，抽题规则最多 50 行。')
          }
          if (passingScore > totalMaxScore) throw new Error('及格分不能超过卷面满分。')
        }
        payload = {
          paperMode, durationMinutes, maxAttempts, passingScore,
          ...(fixed
            ? { fixedBankId, scorePerQuestion: fixedScorePerQuestion }
            : { ruleLines: ruleLines.map((line, index) => ({ ...line, lineOrder: index + 1 })) }),
        }
      } else if (step === 2) {
        payload = assigneePayload()
        if (!draftOnly && assigneeMode === 'selected' && !employeeIds.length && !payload.employeeNos?.length && !payload.departmentIds?.length) {
          throw new Error('请选择应考人员或部门。')
        }
      } else if (step === 3) {
        payload = {
          revealTiming, showScore, showPassConclusion, showCorrectCount, showWrongCount,
          passingScoreVisible, showAnswers, showExplanation,
          perItemReviewAllowed: showAnswers || showExplanation,
          passConclusionVisible: showPassConclusion,
        }
      }

      const currentExamId = await ensureExam()
      const path = `/admin/exams/${currentExamId}`
      const section = ['basic', 'rules', 'assignees', 'visibility'][step]
      await apiFetch(`${path}/wizard/${section}`, {
        method: 'PUT',
        body: JSON.stringify(payload),
      })
      if (draftOnly) {
        setSuccess('本步草稿已保存')
      } else {
        moveTo(step + 1)
      }
      if (isNew) navigate(`/exams/${currentExamId}/wizard`, { replace: true })
    } catch (err) {
      if (step === 4) {
        setPreview(old => old && { ...old, ready: false })
        if (err instanceof ApiError && err.status === 409) {
          setReuse(false)
          setReason('')
        }
      }
      setError(err instanceof Error ? err.message : '保存失败')
      requestAnimationFrame(() => document.getElementById('wizard-error')?.focus())
    } finally {
      setLoading(false)
    }
  }

  return (
    <div className="page">
      <header className="page-header">
        <h1>{isNew ? '创建考试' : '编辑考试向导'}</h1>
        <p className="page-desc">
          步骤 {step + 1}/{STEPS.length}：{STEPS[step]}
          {examId && ` · 考试 ID ${examId}`}
        </p>
        <div className="page-actions"><Link to="/exams">← 返回考试列表</Link></div>
      </header>



      {error && <p className="form-error" role="alert" id="wizard-error" tabIndex={-1}>{error}</p>}
      {success && <p className="form-success" role="status">{success}</p>}
      {makeupOf && <p className="locked-banner">关联补考 · 满分和及格分须与原考试一致。可更换题库，系统默认排除已开放答案或解析的试题。
        <Link to={`/scores?examId=${makeupOf}&view=coverage`}> 查看原场达标情况</Link>
      </p>}

      {!initial && !error && <p>加载考试配置…</p>}
      {initial && <section className="card">
        <ol className="step-track" aria-label="配置步骤" tabIndex={-1} id="exam-steps">
          {STEPS.map((label, index) => (
            <li key={label} aria-current={index === step ? 'step' : undefined}
              className={step === index ? 'current' : step > index ? 'done' : undefined}>
              <b>{step > index ? '✓' : index + 1}</b>{label}
            </li>
          ))}
        </ol>

        <form className="stack-form" onSubmit={(e) => { e.preventDefault(); void saveStep(false) }}
          onChange={() => { setSuccess(''); setError('') }}>
          {step === 0 && (
            <>
              <label>
                考试标题
                <input
                  type="text"
                  value={title}
                  onChange={(e) => setTitle(e.target.value)}
                  required
                  placeholder="例如：2026 年第一季度考核"
                />
              </label>
              <label>
                考试说明
                <textarea value={description} onChange={(e) => setDescription(e.target.value)} rows={3} />
              </label>
              <div className="form-row">
              <label>
                开放开始时间（企业时区 {timeZone}）
                <input type="datetime-local" step={1} value={openStartAt}
                  onChange={(e) => setOpenStartAt(e.target.value)} required />
              </label>
              <label>
                停止新开卷时间（企业时区 {timeZone}）
                <input type="datetime-local" step={1} value={stopAttemptAt}
                  onChange={(e) => setStopAttemptAt(e.target.value)} required />
              </label>
              </div>
              <p className="field-hint">停止新开卷后，已开始的考试仍按个人剩余时长继续。</p>
            </>
          )}

          {step === 1 && (
            <>
              <fieldset className="paper-mode">
                <legend>组卷方式</legend>
                <label className="checkbox-label">
                  <input
                    type="radio"
                    name="paperMode"
                    checked={paperMode === 'rules'}
                    onChange={() => setPaperMode('rules')}
                  />
                  按规则抽题
                </label>
                <label className="checkbox-label">
                  <input
                    type="radio"
                    name="paperMode"
                    checked={paperMode === 'fixedBank'}
                    onChange={() => setPaperMode('fixedBank')}
                  />
                  选用已组卷题库
                </label>
                <p className="field-hint">
                  已组卷题库指在题库管理中复制、整理后的固定题目集合。选择后整库入卷，不再随机抽取。
                </p>
              </fieldset>

              {paperMode === 'fixedBank' ? (
                <>
                  <label>
                    已组卷题库
                    <select
                      value={fixedBankId}
                      onChange={(e) => setFixedBankId(e.target.value)}
                      required
                    >
                      {!selectedFixedBank && banks.length > 0 && <option value={fixedBankId} disabled>原题库不可用，请重新选择</option>}
                      {banks.length === 0 ? (
                        <option value="">暂无可用题库</option>
                      ) : (
                        banks.map((bank) => (
                          <option key={bank.id} value={bank.id}>
                            {bank.name}（{bank.activeQuestionCount ?? 0} 题）
                          </option>
                        ))
                      )}
                    </select>
                  </label>
                  <label>
                    每题分值
                    <input
                      type="number"
                      min={0.01}
                      step={0.01}
                      value={fixedScorePerQuestion}
                      onChange={(e) => setFixedScorePerQuestion(Number(e.target.value))}
                      required
                    />
                  </label>
                  <p className="field-hint">
                    将纳入 {fixedQuestionCount} 题，卷面满分 {totalMaxScore} 分。请先在题库中完成组卷后再选择。
                  </p>
                </>
              ) : (
                <>
                  {ruleLines.map((line, index) => (
                    <div className="rule-line" key={`rule-${index}`}>
                      <div className="form-row">
                        <label>
                          题库
                          <select
                            value={line.bankId}
                            onChange={(e) => updateRule(index, {
                              bankId: e.target.value, categoryId: '', knowledgePointId: '',
                            })}
                            required
                          >
                            {banks.length > 0 && !banks.some(bank => bank.id === line.bankId) && (
                              <option value={line.bankId} disabled>原题库不可用，请重新选择</option>
                            )}
                            {banks.length === 0 ? (
                              <option value="">暂无可用题库</option>
                            ) : (
                              banks.map((bank) => (
                                <option key={bank.id} value={bank.id}>
                                  {bank.name}
                                </option>
                              ))
                            )}
                          </select>
                        </label>
                        <label>
                          分类
                          <select value={line.categoryId ?? ''} disabled={!line.bankId}
                            onChange={(e) => updateRule(index, { categoryId: e.target.value, knowledgePointId: '' })}>
                            <FilterOptions options={filters[line.bankId]} selected={line.categoryId} />
                          </select>
                        </label>
                        <label>
                          知识点
                          <select value={line.knowledgePointId ?? ''} disabled={!line.categoryId && !line.knowledgePointId}
                            onChange={(e) => updateRule(index, { knowledgePointId: e.target.value })}>
                            <FilterOptions options={filters[line.categoryId ?? '']} selected={line.knowledgePointId} />
                          </select>
                        </label>
                        <label>
                          题型
                          <select
                            value={line.type}
                            onChange={(e) => updateRule(index, { type: e.target.value })}
                          >
                            {TYPE_OPTIONS.map((option) => (
                              <option key={option.value} value={option.value}>
                                {option.label}
                              </option>
                            ))}
                          </select>
                        </label>
                        <label>
                          难度
                          <select value={line.difficulty ?? ''} onChange={(e) => updateRule(index, { difficulty: e.target.value })}>
                            <option value="">不限</option>
                            {Object.entries(DIFFICULTIES).map(([id, label]) => <option key={id} value={id}>{label}</option>)}
                          </select>
                        </label>
                        <label>
                          抽题数
                          <input
                            type="number"
                            min={1}
                            max={100}
                            value={line.drawCount}
                            onChange={(e) => updateRule(index, { drawCount: Number(e.target.value) })}
                            required
                          />
                        </label>
                        <label>
                          每题分值
                          <input
                            type="number"
                            min={0.01}
                            step={0.01}
                            value={line.scorePerQuestion}
                            onChange={(e) =>
                              updateRule(index, { scorePerQuestion: Number(e.target.value) })
                            }
                            required
                          />
                        </label>
                      </div>
                      {ruleLines.length > 1 && (
                        <button
                          type="button"
                          className="btn-text"
                          onClick={() => setRuleLines((prev) => prev.filter((_, i) => i !== index))}
                        >
                          删除此规则
                        </button>
                      )}
                    </div>
                  ))}
                  <button
                    type="button"
                    className="btn-secondary"
                    disabled={ruleLines.length >= 50}
                    onClick={() =>
                      setRuleLines((prev) => [...prev, emptyRule(banks[0]?.id || '')])
                    }
                  >
                    添加规则行
                  </button>
                  <p className="field-hint">共 {questionCount} 题，卷面满分 {totalMaxScore} 分</p>
                </>
              )}
              <div className="form-row">
                <label>
                  考试时长（分钟）
                  <input
                    type="number"
                    min={1}
                    max={480}
                    value={durationMinutes}
                    onChange={(e) => setDurationMinutes(Number(e.target.value))}
                    required
                  />
                </label>
                <label>
                  最多尝试次数
                  <input
                    type="number"
                    min={1}
                    max={10}
                    value={maxAttempts}
                    onChange={(e) => setMaxAttempts(Number(e.target.value))}
                    required
                  />
                </label>
                <label>
                  及格分
                  <input
                    type="number"
                    min={0}
                    step={0.01}
                    value={passingScore}
                    readOnly={!!makeupOf}
                    onChange={(e) => setPassingScore(Number(e.target.value))}
                    required
                  />
                </label>
              </div>
            </>
          )}

          {step === 2 && makeupOf && (
            <MakeupRoster rootId={makeupOf} picker={{ selected: employeeIds, change: setEmployeeIds }} />
          )}
          {step === 2 && !makeupOf && (
            <>
              <label>
                应考人员范围
                <select value={assigneeMode} onChange={(e) => setAssigneeMode(e.target.value)}>
                  <option value="allActive">全部在职员工</option>
                  <option value="selected">指定部门、人员或工号</option>
                </select>
              </label>
              {assigneeMode === 'selected' && (
                <div>
                <h3>选择部门</h3>
                <p className="field-hint">所选部门包含全部下级部门。部门、手选人员和工号合并去重后，可在发布前核对实际名单。</p>
                <div className="checkbox-list">
                  {flatDepartments.map((dept) => (
                    <label key={dept.id} className="checkbox-label">
                      <input
                        type="checkbox"
                        checked={departmentIds.includes(dept.id)}
                        disabled={dept.status !== 'active' && !departmentIds.includes(dept.id)}
                        onChange={(e) =>
                          setDepartmentIds((prev) =>
                            e.target.checked
                              ? [...prev, dept.id]
                              : prev.filter((id) => id !== dept.id),
                          )
                        }
                      />
                      {dept.path}{dept.status !== 'active' ? '（已停用）' : ''}
                    </label>
                  ))}
                  {departmentIds.filter(id => !flatDepartments.some(dept => dept.id === id)).map(id => (
                    <label key={id} className="checkbox-label">
                      <input type="checkbox" checked onChange={() => setDepartmentIds(prev => prev.filter(value => value !== id))} />
                      不可用部门 {id}（请取消勾选）
                    </label>
                  ))}
                </div>
                </div>
              )}
              {assigneeMode === 'selected' && (
                <>
                  <h3>选择员工（已选 {employeeIds.length} 人）</h3>
                  <div className="checkbox-list">
                    {employees.items.map((employee) => (
                      <label key={employee.id} className="checkbox-label">
                        <input
                          type="checkbox"
                          checked={employeeIds.includes(employee.id)}
                          onChange={(e) =>
                            setEmployeeIds((prev) =>
                              e.target.checked
                                ? [...prev, employee.id]
                                : prev.filter((id) => id !== employee.id),
                            )
                          }
                        />
                        {employee.displayName}（{employee.employeeNo}）
                      </label>
                    ))}
                    {employeeIds.filter(id => !employees.items.some(employee => employee.id === id)).map(id => (
                      <label key={id} className="checkbox-label">
                        <input type="checkbox" checked
                          onChange={() => setEmployeeIds(prev => prev.filter(value => value !== id))} />
                        已选员工 {id}（尚未加载或已停用）
                      </label>
                    ))}
                  </div>
                  {employees.page * employees.pageSize < employees.total && (
                    <button type="button" className="btn-secondary" disabled={loadingEmployees}
                      onClick={() => void loadMoreEmployees()}>
                      {loadingEmployees ? '加载中…' : `加载更多员工（${employees.items.length} / ${employees.total}）`}
                    </button>
                  )}
                  <label>
                    额外工号（每行一个，可与上方勾选合并）
                    <textarea
                      rows={4}
                      value={employeeNosText}
                      onChange={(e) => setEmployeeNosText(e.target.value)}
                      placeholder="EMP001&#10;EMP002"
                    />
                  </label>
                </>
              )}
            </>
          )}

          {step === 3 && (
            <>
              <fieldset className="field-block">
                <legend>公开时机</legend>
                <label className="checkbox-label">
                  <input
                    type="radio"
                    name="revealTiming"
                    checked={revealTiming === 'afterSubmit'}
                    onChange={() => setRevealTiming('afterSubmit')}
                  />
                  交卷后公开
                </label>
                <label className="checkbox-label">
                  <input
                    type="radio"
                    name="revealTiming"
                    checked={revealTiming === 'afterExamEnd'}
                    onChange={() => setRevealTiming('afterExamEnd')}
                  />
                  整场结束后公开
                </label>
              </fieldset>
              <label className="checkbox-label">
                <input
                  type="checkbox"
                  checked={showScore}
                  onChange={(e) => setShowScore(e.target.checked)}
                />
                显示总分
              </label>
              <label className="checkbox-label">
                <input
                  type="checkbox"
                  checked={showPassConclusion}
                  onChange={(e) => {
                    setShowPassConclusion(e.target.checked)
                    if (!e.target.checked) setPassingScoreVisible(false)
                  }}
                />
                显示是否通过
              </label>
              <label className="checkbox-label">
                <input
                  type="checkbox"
                  disabled={!showPassConclusion}
                  checked={passingScoreVisible}
                  onChange={(e) => setPassingScoreVisible(e.target.checked)}
                />
                显示及格分
              </label>
              <label className="checkbox-label">
                <input
                  type="checkbox"
                  checked={showCorrectCount}
                  onChange={(e) => setShowCorrectCount(e.target.checked)}
                />
                显示正确题数
              </label>
              <label className="checkbox-label">
                <input
                  type="checkbox"
                  checked={showWrongCount}
                  onChange={(e) => setShowWrongCount(e.target.checked)}
                />
                显示错误题数
              </label>
              <label className="checkbox-label">
                <input
                  type="checkbox"
                  checked={showAnswers}
                  onChange={(e) => setShowAnswers(e.target.checked)}
                />
                显示答案
              </label>
              <label className="checkbox-label">
                <input
                  type="checkbox"
                  checked={showExplanation}
                  onChange={(e) => setShowExplanation(e.target.checked)}
                />
                显示解析
              </label>
              <p className="field-hint">公开设置同样适用于外网小程序。整场结束且员工无剩余合法机会后才可复盘。未公开通过结论时将同时隐藏及格分，请勿在考试说明中写入及格线。</p>
            </>
          )}

          {step === 4 && (
            <>
              <dl className="detail-list">
                <dt>标题</dt>
                <dd>{title || '—'}</dd>
                <dt>考试说明</dt>
                <dd>{description || '—'}</dd>
                <dt>开放开始时间</dt>
                <dd>{openStartAt.replace('T', ' ')}（{timeZone}）</dd>
                <dt>停止新开卷时间</dt>
                <dd>{stopAttemptAt.replace('T', ' ')}（{timeZone}）</dd>
                <dt>组卷</dt>
                <dd>
                  {paperMode === 'fixedBank'
                    ? `已组卷题库「${selectedFixedBank?.name ?? fixedBankId}」整库 ${fixedQuestionCount} 题 · 每题 ${fixedScorePerQuestion} 分 · 满分 ${totalMaxScore}`
                    : `按规则抽题 ${ruleLines.length} 行 · ${questionCount} 题 · 满分 ${totalMaxScore}`}
                </dd>
                <dt>时长 / 次数 / 及格分</dt>
                <dd>
                  {durationMinutes} 分钟 · {maxAttempts} 次 · {passingScore} 分
                </dd>
                <dt>应考人员</dt>
                <dd>{assigneeLabel()}</dd>
                <dt>结果公开（含外网小程序）</dt>
                <dd>
                  {showScore || showPassConclusion || showCorrectCount || showWrongCount
                    ? revealTiming === 'afterExamEnd' ? '整场结束后' : '交卷后'
                    : '不公开汇总项'}
                  {showScore ? ' · 总分' : ''}
                  {showPassConclusion ? ' · 是否通过' : ''}
                  {passingScoreVisible ? ' · 及格分' : ''}
                  {showCorrectCount ? ' · 正确数' : ''}
                  {showWrongCount ? ' · 错误数' : ''}
                </dd>
                {!showPassConclusion && <><dt>通过结论已隐藏</dt><dd>请确认考试说明中没有写入及格线。</dd></>}
                <dt>整场结束后复盘</dt>
                <dd>
                  {[showAnswers && '答案', showExplanation && '解析'].filter(Boolean).join(' · ') || '不开放'}
                </dd>
              </dl>
              {paperMode === 'rules' && (
              <table className="data-table">
                <thead>
                  <tr>
                    <th>行</th>
                    <th>题库</th>
                    <th>分类</th>
                    <th>知识点</th>
                    <th>题型</th>
                    <th>难度</th>
                    <th>抽题</th>
                    <th>分值</th>
                  </tr>
                </thead>
                <tbody>
                  {ruleLines.map((line, index) => (
                    <tr key={`review-${index}`}>
                      <td>{index + 1}</td>
                      <td>{banks.find((b) => b.id === line.bankId)?.name ?? line.bankId}</td>
                      <td>{filters[line.bankId]?.find(item => item.id === line.categoryId)?.name || line.categoryId || '不限'}</td>
                      <td>{filters[line.categoryId ?? '']?.find(item => item.id === line.knowledgePointId)?.name || line.knowledgePointId || '不限'}</td>
                      <td>{TYPE_OPTIONS.find((item) => item.value === line.type)?.label ?? line.type}</td>
                      <td>{line.difficulty ? DIFFICULTIES[line.difficulty] ?? line.difficulty : '不限'}</td>
                      <td>{line.drawCount}</td>
                      <td>{line.scorePerQuestion}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
              )}
              {!preview && <p className="field-hint">先预检人员与题池，再核对名单并确认发布。预检不会发布考试。</p>}
              {preview && (
                <section className="stack-form publication-preview" id="preflight" tabIndex={-1} aria-label="预检结果">
                  <div className="row-actions">
                    <h2>应考名单 · {preview.assignees.length} 人</h2>
                    <span className={publishable ? 'badge ok' : 'badge warn'} role="status">
                      {publishable ? '预检通过，待确认发布' : preflightIssues.length ? '请处理预检提示' : '请重新预检'}
                    </span>
                    <button type="button" className="btn-text" disabled={loading} onClick={() => moveTo(2)}>调整名单</button>
                  </div>
                  {changes && <p className="locked-banner" role="status">与上次预检相比，{changes}。请重新核对。</p>}
                  {!!preview.invalidAssignees.length && <p className="form-error">无效或已停用　{preview.invalidAssignees.join('、')}</p>}
                  {!!preview.duplicateAssignees.length && <details>
                    <summary>已合并 {preview.duplicateAssignees.length} 名重复人员，查看工号</summary>
                    <p>{preview.duplicateAssignees.join('、')}</p>
                  </details>}
                  {!!preflightIssues.length && (
                    <ul className="form-error" role="alert">
                      {preflightIssues.map((issue, index) => (
                        <li key={`${issue.code}-${index}`}>
                          {issue.message}
                          {issue.required != null && issue.available != null &&
                            `（需要 ${issue.required} 题，可用 ${issue.available} 题，缺口 ${Math.max(0, issue.required - issue.available)} 题）`}
                          {issue.ruleLineIndex != null && !issue.message.includes('规则行') && ` · 规则行 ${issue.ruleLineIndex + 1}`}
                          {!['ATT_EXAM_PAUSED', 'EXM_REUSE_REASON'].includes(issue.code) &&
                            <button type="button" className="btn-text" disabled={loading} onClick={() =>
                              moveTo(['EXM_MISSING_TITLE', 'EXM_MISSING_OPEN_WINDOW'].includes(issue.code) ? 0
                                : issue.code === 'EXM_INVALID_ASSIGNMENTS' ? 2 : issue.code === 'EXM_INVALID_VISIBILITY' ? 3 : 1)
                            }>前往修正</button>}
                        </li>
                      ))}
                    </ul>
                  )}
                  {!!preview.reusedQuestions.length && <fieldset className="paper-mode stack-form" disabled={loading}>
                    <legend>已公开题目 · {preview.reusedQuestions.length} 道</legend>
                    <p className="field-hint">默认排除已公开答案或解析的试题。需要保留这些题时，请核对清单、确认复用并填写理由，再重新预检。</p>
                    <ReusedQuestions questions={preview.reusedQuestions} />
                    <label className="checkbox-label">
                      <input type="checkbox" checked={reuse} onChange={e => {setReuse(e.target.checked); setReason('')}} />
                      已核对清单，确认本次补考可复用以上所有已公开题目
                    </label>
                    {reuse && <label>复用理由（必填，记入审计）
                      <textarea required maxLength={500} rows={2} value={reason} onChange={e => setReason(e.target.value)} />
                    </label>}
                  </fieldset>}
                  <Roster people={preview.assignees} />
                </section>
              )}
            </>
          )}

          <div className="form-actions" style={{ gap: 12 }}>
            {step > 0 && (
              <button
                type="button"
                className="btn-text"
                onClick={() => moveTo(step - 1)}
                disabled={loading}
              >
                上一步
              </button>
            )}
            <button
              type="submit"
              className="btn-primary"
              disabled={loading || (step === 1 && banks.length === 0) || (reuse && !authorization)}
            >
              {loading
                ? '处理中…'
                : step === STEPS.length - 1
                  ? publishable ? '发布考试' : preview ? '重新预检' : '预检并查看名单'
                  : '下一步'}
            </button>
            {step === 4 && publishable && (
              <button type="button" disabled={loading} onClick={() => void saveStep(false, true)}>重新预检</button>
            )}
            {step < STEPS.length - 1 && (
              <button type="button" className="btn-secondary" disabled={loading} onClick={() => void saveStep(true)}>
                保存草稿
              </button>
            )}
          </div>
        </form>
      </section>}
    </div>
  )
}
