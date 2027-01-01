import { usePageLoad } from '../usePageLoad'
import Dialog from '../Dialog'
import { confirmAction } from '../confirmAction'
import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useParams } from 'react-router-dom'
import { ApiError, apiFetch } from '../api/client'
import { formatEnterpriseTime } from '../formatTime'

interface QuestionDto {
  id: string
  questionBankId: string
  categoryId: string
  knowledgePointId?: string | null
  status: string
  latestVersionId?: string
  currentVersion?: QuestionVersionDto
}

interface QuestionVersionDto {
  id: string
  questionId?: string
  versionNo?: number
  categoryName?: string | null
  knowledgePointName?: string | null
  type: string
  stem: string
  difficulty: string
  options?: OptionRow[]
  standardAnswer?: string[]
  explanation?: string
  defaultScore?: number
  createdAt?: string
}

interface CategoryDto {
  id: string
  name: string
}

interface KnowledgePointDto {
  id: string
  name: string
  categoryId?: string
}

interface PagedQuestions {
  items: QuestionDto[]
  total: number
  page: number
  pageSize: number
}

interface BankDto {
  id: string
  name: string
  status: string
}

interface OptionRow {
  key: string
  text: string
}

const TYPE_LABELS: Record<string, string> = {
  singleChoice: '单选',
  multipleChoice: '多选',
  trueFalse: '判断',
  essay: '解答题',
}

const DIFFICULTY_LABELS: Record<string, string> = {
  easy: '简单',
  medium: '中等',
  hard: '困难',
}

function defaultOptions(type: string): OptionRow[] {
  if (type === 'trueFalse') {
    return [
      { key: 'A', text: '正确' },
      { key: 'B', text: '错误' },
    ]
  }
  if (type === 'essay') {
    return []
  }
  return [
    { key: 'A', text: '选项A' },
    { key: 'B', text: '选项B' },
  ]
}

export default function QuestionsPage() {
  const { bankId } = useParams<{ bankId: string }>()
  const [editorOpen, setEditorOpen] = useState(false)
  const [categoryOpen, setCategoryOpen] = useState(false)
  const [query, setQuery] = useState('')
  const [filterCategory, setFilterCategory] = useState('')
  const [page, setPage] = useState(1)
  const [total, setTotal] = useState(0)
  const [questions, setQuestions] = useState<QuestionDto[]>([])
  const [categories, setCategories] = useState<CategoryDto[]>([])
  const [knowledgePoints, setKnowledgePoints] = useState<KnowledgePointDto[]>([])
  const [error, setError] = useState('')
  const [categoryId, setCategoryId] = useState('')
  const [knowledgePointId, setKnowledgePointId] = useState('')
  const [type, setType] = useState('singleChoice')
  const [stem, setStem] = useState('')
  const [optionRows, setOptionRows] = useState<OptionRow[]>(defaultOptions('singleChoice'))
  const [answerKeys, setAnswerKeys] = useState<string[]>(['A'])
  const [referenceAnswers, setReferenceAnswers] = useState([''])
  const [difficulty, setDifficulty] = useState('medium')
  const [explanation, setExplanation] = useState('')
  const [defaultScore, setDefaultScore] = useState('1')
  const [submitting, setSubmitting] = useState(false)
  const [newCategoryName, setNewCategoryName] = useState('')
  const [newKpName, setNewKpName] = useState('')
  const [revision, setRevision] = useState<{ id: string; baseVersionId: string } | null>(null)
  const reviseQuestionId = revision?.id
  const [conflict, setConflict] = useState('')
  const [historyQuestionId, setHistoryQuestionId] = useState('')
  const [historyVersions, setHistoryVersions] = useState<QuestionVersionDto[]>([])
  const [busyQuestionId, setBusyQuestionId] = useState('')
  const [copyQuestion, setCopyQuestion] = useState<QuestionDto | null>(null)
  const [banks, setBanks] = useState<BankDto[]>([])
  const [copyBankId, setCopyBankId] = useState('')
  const [copyCategories, setCopyCategories] = useState<CategoryDto[]>([])
  const [copyCategoryId, setCopyCategoryId] = useState('')
  const [copying, setCopying] = useState(false)
  const kpRequest = useRef(0)
  const copyRequest = useRef(0)
  const [categoryError, setCategoryError] = useState('')

  const isEssay = type === 'essay'
  const isMultiple = type === 'multipleChoice'

  const loadKnowledgePoints = useCallback(async (selectedCategoryId: string, signal?: AbortSignal) => {
    const current = ++kpRequest.current
    if (!selectedCategoryId) {
      setKnowledgePoints([])
      return
    }
    try {
      const { data } = await apiFetch<KnowledgePointDto[]>(
        `/categories/${selectedCategoryId}/knowledge-points`, { signal },
      )
      if (signal?.aborted || current !== kpRequest.current) return
      setKnowledgePoints(data)
      setKnowledgePointId((prev) => (data.some((kp) => kp.id === prev) ? prev : ''))
    } catch (err) {
      if (signal?.aborted || current !== kpRequest.current) return
      setKnowledgePoints([])
      setKnowledgePointId('')
      setError(err instanceof Error ? err.message : '无法加载知识点')
    }
  }, [])

  const readCategories = useCallback(async (signal: AbortSignal) => {
    if (!bankId) return
    try {
      const { data } = await apiFetch<CategoryDto[]>(`/question-banks/${bankId}/categories`, { signal })
      if (signal.aborted) return
      setCategoryError('')
      setCategories(data)
      setCategoryId(data[0]?.id || '')
      await loadKnowledgePoints(data[0]?.id || '', signal)
    } catch (err) {
      if (!signal.aborted) setCategoryError(err instanceof Error ? err.message : '加载分类失败')
    }
  }, [bankId, loadKnowledgePoints])
  const taxonomy = usePageLoad(readCategories)

  const read = useCallback(async (signal: AbortSignal) => {
    if (!bankId) return
    const params = new URLSearchParams({ page: String(page), pageSize: '50' })
    if (query.trim()) params.set('keyword', query.trim())
    if (filterCategory) params.set('categoryId', filterCategory)
    try {
      const { data } = await apiFetch<PagedQuestions>(`/question-banks/${bankId}/questions?${params}`, { signal })
      if (signal.aborted) return
      setQuestions(data.items)
      setTotal(data.total)
    } catch (err) {
      if (signal.aborted) return
      setError(err instanceof Error ? err.message : '加载失败')
      setQuestions([])
      setTotal(0)
    }
  }, [bankId, filterCategory, page, query])

  const { loading, reload } = usePageLoad(read)

  function changePage(next: number) {
    setError('')
    setPage(next)
  }

  function handleTypeChange(next: string) {
    setType(next)
    setOptionRows(defaultOptions(next))
    setAnswerKeys(next === 'essay' ? [] : ['A'])
    setReferenceAnswers([''])
  }

  function updateOption(index: number, field: keyof OptionRow, value: string) {
    if (field === 'key') setAnswerKeys(prev => prev.map(key => key === optionRows[index].key ? value : key))
    setOptionRows((prev) => prev.map((row, i) => (i === index ? { ...row, [field]: value } : row)))
  }

  function addOption() {
    const nextKey = String.fromCharCode(65 + optionRows.length)
    setOptionRows((prev) => [...prev, { key: nextKey, text: `选项${nextKey}` }])
  }

  function removeOption(index: number) {
    setAnswerKeys(prev => prev.filter(key => key !== optionRows[index].key))
    setOptionRows((prev) => prev.filter((_, i) => i !== index))
  }

  function toggleAnswer(key: string) {
    if (isMultiple) {
      setAnswerKeys((prev) =>
        prev.includes(key) ? prev.filter((k) => k !== key) : [...prev, key],
      )
    } else {
      setAnswerKeys([key])
    }
  }

  function versionPayload() {
    const score = Number(defaultScore)
    return {
      type,
      stem: stem.trim(),
      options: isEssay ? [] : optionRows,
      standardAnswer: isEssay ? referenceAnswers.map(value => value.trim()) : answerKeys,
      difficulty,
      explanation: explanation.trim() || undefined,
      defaultScore: Number.isFinite(score) && score > 0 ? score : 1,
    }
  }

  async function renameNode(kind: 'categories' | 'knowledge-points') {
    const isCategory = kind === 'categories'
    const current = isCategory ? categories.find(c => c.id === categoryId) : knowledgePoints.find(k => k.id === knowledgePointId)
    if (!current) return
    const name = window.prompt(`输入新的${isCategory ? '分类' : '知识点'}名称。已保存的题目版本仍保留原名称。`, current.name)?.trim()
    if (!name || name === current.name) return
    setError('')
    try {
      await apiFetch(`/${kind}/${current.id}`, { method: 'PATCH', body: JSON.stringify({ name }) })
      if (isCategory) setCategories(all => all.map(c => c.id === current.id ? { ...c, name } : c))
      else setKnowledgePoints(all => all.map(k => k.id === current.id ? { ...k, name } : k))
    } catch (err) {
      setError(err instanceof Error ? err.message : '改名失败')
    }
  }

  async function handleCreateCategory(e: FormEvent) {
    e.preventDefault()
    if (!bankId || !newCategoryName.trim()) return
    setError('')
    try {
      const { data } = await apiFetch<CategoryDto>(`/question-banks/${bankId}/categories`, {
        method: 'POST',
        body: JSON.stringify({ name: newCategoryName.trim() }),
      })
      setCategories((prev) => [...prev, data])
      setCategoryId(data.id)
      setNewCategoryName('')
      await loadKnowledgePoints(data.id)
    } catch (err) {
      setError(err instanceof Error ? err.message : '创建分类失败')
    }
  }

  async function handleCreateKnowledgePoint(e: FormEvent) {
    e.preventDefault()
    if (!categoryId || !newKpName.trim()) return
    setError('')
    try {
      const { data } = await apiFetch<KnowledgePointDto>(
        `/categories/${categoryId}/knowledge-points`,
        {
          method: 'POST',
          body: JSON.stringify({ name: newKpName.trim() }),
        },
      )
      setKnowledgePoints((prev) => [...prev, data])
      setKnowledgePointId(data.id)
      setNewKpName('')
    } catch (err) {
      setError(err instanceof Error ? err.message : '创建知识点失败')
    }
  }

  async function handleCreate(e: FormEvent) {
    e.preventDefault()
    if (!bankId || !categoryId || submitting || conflict || busyQuestionId) return
    if (!stem.trim()) {
      setError('请填写题干')
      return
    }
    if (isEssay && referenceAnswers.some(value => !value.trim())) {
      setError('请填写所有参考答案，或移除多余的空白项')
      return
    }
    if (isEssay && new Set(referenceAnswers.map(value => value.trim().replace(/\s+/g, ' '))).size !== referenceAnswers.length) {
      setError('合并连续空白后有重复的参考答案，请移除重复项')
      return
    }
    if (!isEssay && (optionRows.length < 2 || optionRows.some((row) => !row.text.trim()))) {
      setError('请至少填写两个选项')
      return
    }
    if (!isEssay && (new Set(optionRows.map(o => o.key.trim())).size !== optionRows.length || optionRows.some(o => !o.key.trim()))) {
      setError('选项标识不能为空或重复')
      return
    }
    if (isMultiple && answerKeys.length < 2) {
      setError('多选题至少需要两个正确选项')
      return
    }
    if (!isEssay && (!answerKeys.length || answerKeys.some(key => !optionRows.some(o => o.key === key)))) {
      setError('请选择标准答案')
      return
    }
    setSubmitting(true)
    setError('')
    try {
      if (revision) {
        await apiFetch(`/questions/${reviseQuestionId}/versions`, {
          method: 'POST',
          body: JSON.stringify({ ...versionPayload(), categoryId, knowledgePointId, baseVersionId: revision.baseVersionId }),
        })
        setRevision(null)
      } else {
        await apiFetch(`/question-banks/${bankId}/questions`, {
          method: 'POST',
          body: JSON.stringify({
            categoryId,
            knowledgePointId: knowledgePointId || undefined,
            version: versionPayload(),
          }),
        })
      }
      setEditorOpen(false)
      setStem('')
      setReferenceAnswers([''])
      setExplanation('')
      setDefaultScore('1')
      setOptionRows(defaultOptions(type))
      setAnswerKeys(type === 'essay' ? [] : ['A'])
      await reload()
    } catch (err) {
      if (revision && err instanceof ApiError && err.status === 409) {
        setConflict(err.message)
        await reload()
        document.getElementById('question-editor')?.focus()
      } else {
        setError(err instanceof Error ? err.message : '保存失败')
      }
    } finally {
      setSubmitting(false)
    }
  }

  async function startRevise(id: string) {
    if (busyQuestionId || submitting) return
    if ((stem.trim() || conflict) && !await confirmAction('载入最新版本会替换当前未发布的内容，请先保存需要保留的文字。', '载入最新版本')) return
    setBusyQuestionId(id)
    setError('')
    let question: QuestionDto
    let current: QuestionVersionDto
    try {
      question = (await apiFetch<QuestionDto>(`/questions/${encodeURIComponent(id)}`)).data
      const versionId = question.latestVersionId
      if (!versionId) throw new Error('题目缺少可修订的版本')
      const { data } = await apiFetch<QuestionVersionDto>(`/question-versions/${encodeURIComponent(versionId)}`)
      current = data
    } catch (err) {
      setError(err instanceof Error ? err.message : '读取题目详情失败')
      return
    } finally {
      setBusyQuestionId('')
    }
    setEditorOpen(true)
    setRevision({ id, baseVersionId: current.id })
    setConflict('')
    setCategoryId(question.categoryId)
    setKnowledgePointId(question.knowledgePointId || '')
    setType(current.type)
    setStem(current.stem)
    setDifficulty(current.difficulty)
    setExplanation(current.explanation ?? '')
    setDefaultScore(current.defaultScore != null ? String(current.defaultScore) : '1')
    setOptionRows(
      current.type === 'essay' ? [] : (current.options?.length ? current.options : defaultOptions(current.type)),
    )
    if (current.type === 'essay') {
      setAnswerKeys([])
      setReferenceAnswers(current.standardAnswer?.length ? current.standardAnswer : [''])
    } else {
      setAnswerKeys(current.standardAnswer ?? ['A'])
      setReferenceAnswers([''])
    }
    await loadKnowledgePoints(question.categoryId)
    document.getElementById('question-editor')?.focus()
  }

  async function toggleQuestionStatus(question: QuestionDto) {
    const next = question.status === 'active' ? 'disabled' : 'active'
    if (next === 'disabled' && !await confirmAction('停用后不再进入新练习、模拟和未发布组卷，已发布考试不受影响。确认停用？', '停用试题')) {
      return
    }
    setBusyQuestionId(question.id)
    setError('')
    try {
      await apiFetch(`/questions/${question.id}`, {
        method: 'PATCH',
        body: JSON.stringify({ status: next }),
      })
      await reload()
    } catch (err) {
      setError(err instanceof Error ? err.message : '更新状态失败')
    } finally {
      setBusyQuestionId('')
    }
  }

  async function showHistory(questionId: string) {
    setError('')
    try {
      const { data } = await apiFetch<QuestionVersionDto[]>(`/questions/${questionId}/versions`)
      setHistoryQuestionId(questionId)
      setHistoryVersions(data)
    } catch (err) {
      setError(err instanceof Error ? err.message : '加载版本失败')
    }
  }

  async function openCopy(question: QuestionDto) {
    setError('')
    const request = ++copyRequest.current
    setCopyBankId('')
    setCopyCategoryId('')
    setCopyCategories([])
    setBanks([])
    setCopyQuestion(question)
    try {
      const { data } = await apiFetch<BankDto[]>('/question-banks')
      if (request !== copyRequest.current) return
      const activeBanks = data.filter((bank) => bank.status === 'active')
      setBanks(activeBanks)
      const nextBankId = bankId && activeBanks.some((b) => b.id === bankId)
        ? bankId
        : activeBanks[0]?.id || ''
      setCopyBankId(nextBankId)
      if (nextBankId) {
        const cats = await apiFetch<CategoryDto[]>(`/question-banks/${nextBankId}/categories`)
        if (request !== copyRequest.current) return
        setCopyCategories(cats.data)
        setCopyCategoryId(
          nextBankId === bankId ? question.categoryId : cats.data[0]?.id || '',
        )
      }
    } catch (err) {
      if (request !== copyRequest.current) return
      setError(err instanceof Error ? err.message : '加载题库失败')
      setCopyQuestion(null)
    }
  }

  async function handleCopyBankChange(nextBankId: string) {
    const request = ++copyRequest.current
    setCopyBankId(nextBankId)
    setCopyCategoryId('')
    setCopyCategories([])
    setError('')
    if (!nextBankId) return
    try {
      const cats = await apiFetch<CategoryDto[]>('/question-banks/' + nextBankId + '/categories')
      if (request !== copyRequest.current) return
      setCopyCategories(cats.data)
      setCopyCategoryId(cats.data[0]?.id || '')
    } catch (err) {
      if (request === copyRequest.current) setError(err instanceof Error ? err.message : '分类加载失败')
    }
  }

  async function submitCopy() {
    if (!copyQuestion || !copyBankId || !copyCategoryId) {
      setError('请选择启用的目标题库和分类')
      return
    }
    setCopying(true)
    setError('')
    try {
      await apiFetch(`/questions/${copyQuestion.id}/copy`, {
        method: 'POST',
        body: JSON.stringify({
          targetBankId: copyBankId,
          categoryId: copyCategoryId,
        }),
      })
      setCopyQuestion(null)
      await reload()
    } catch (err) {
      setError(err instanceof Error ? err.message : '复制失败')
    } finally {
      setCopying(false)
    }
  }

  useEffect(() => {
    if (error && !copyQuestion) document.getElementById('question-error')?.focus()
  }, [error, copyQuestion])

  return (
    <div className="page">
      <header className="page-header">
        <h1>题目管理</h1>
        <p className="page-desc">
          修订会生成新版本，已发布的考试保留原试题。 <Link to="/question-banks">返回题库</Link>
        </p>
        <div className="page-actions">
          <button aria-expanded={categoryOpen} onClick={() => setCategoryOpen(!categoryOpen)}>分类与知识点</button>
          <button className="btn-primary" aria-expanded={editorOpen} onClick={() => {
            setEditorOpen(!editorOpen)
            if (!categories.length) setCategoryOpen(true)
          }}>{editorOpen ? '收起编辑区' : reviseQuestionId ? '继续修订' : '新建题目'}</button>
        </div>
      </header>

      {error && !copyQuestion && <p className="form-error" role="alert" id="question-error" tabIndex={-1}>{error}</p>}

      {categoryError && <p className="form-error" role="alert">{categoryError} <button type="button" onClick={taxonomy.reload}>重试</button></p>}
      <section className="card" hidden={!categoryOpen && (taxonomy.loading || categories.length > 0)}>
        <h2>分类与知识点</h2>
        <form className="inline-form" onSubmit={handleCreateCategory}>
          <label>
            新分类名称
            <input
              value={newCategoryName}
              onChange={(e) => setNewCategoryName(e.target.value)}
              placeholder="例如：安全生产"
              required
            />
          </label>
          <button type="submit" className="btn-secondary">
            创建分类
          </button>
        </form>
        {categories.length > 0 && (
          <form className="inline-form" onSubmit={handleCreateKnowledgePoint}>
            <label>
              所属分类
              <select
                value={categoryId}
                onChange={(e) => {
                  setCategoryId(e.target.value)
                  setKnowledgePointId(''); setKnowledgePoints([]); void loadKnowledgePoints(e.target.value)
                }}
              >
                {categories.map((c) => (
                  <option key={c.id} value={c.id}>
                    {c.name}
                  </option>
                ))}
              </select>
            </label>
            <button type="button" className="btn-text" onClick={() => void renameNode('categories')}>分类改名</button>
            <label>
              新知识点
              <input
                value={newKpName}
                onChange={(e) => setNewKpName(e.target.value)}
                placeholder="例如：消防器材"
                required
              />
            </label>
            <button type="submit" className="btn-secondary">
              创建知识点
            </button>
          </form>
        )}
      </section>

      <section className="card" tabIndex={-1} id="question-editor" hidden={!editorOpen}>
        <h2>{reviseQuestionId ? '发布新版本（原版本只读保留）' : '新建题目'}</h2>
        {conflict && reviseQuestionId && <div className="form-error" role="alert">
          {conflict} 当前输入已保留，尚未发布。
          <div className="row-actions">
            <button type="button" onClick={() => void showHistory(reviseQuestionId)}>对照版本历史</button>
            <button type="button" disabled={!!busyQuestionId} onClick={() => void startRevise(reviseQuestionId)}>载入最新版本</button>
          </div>
        </div>}
        {categories.length === 0 ? (
          <p>暂无分类，请先在上方创建分类。</p>
        ) : (
          <form className="stack-form" onSubmit={handleCreate}>
            <p className="field-hint">题干、选项和解析仅支持纯文本与换行。修订分类或知识点会创建新版本，历史名称保持不变。</p>
            <div className="form-row">
              <label>
                分类
                <select
                  value={categoryId}
                  onChange={(e) => {
                    setCategoryId(e.target.value)
                    setKnowledgePointId(''); setKnowledgePoints([]); void loadKnowledgePoints(e.target.value)
                  }}
                >
                  {categories.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.name}
                    </option>
                  ))}
                </select>
              </label>
              <label>
                知识点
                <select value={knowledgePointId} onChange={(e) => setKnowledgePointId(e.target.value)}>
                  <option value="">未指定</option>
                  {knowledgePoints.map((kp) => (
                    <option key={kp.id} value={kp.id}>
                      {kp.name}
                    </option>
                  ))}
                </select>
              </label>
              {knowledgePointId && (
                <button type="button" className="btn-text" onClick={() => void renameNode('knowledge-points')}>知识点改名</button>
              )}
              <label>
                题型
                <select value={type} onChange={(e) => handleTypeChange(e.target.value)}>
                  <option value="singleChoice">单选</option>
                  <option value="multipleChoice">多选</option>
                  <option value="trueFalse">判断</option>
                  <option value="essay">解答题</option>
                </select>
              </label>
              <label>
                难度
                <select value={difficulty} onChange={(e) => setDifficulty(e.target.value)}>
                  <option value="easy">简单</option>
                  <option value="medium">中等</option>
                  <option value="hard">困难</option>
                </select>
              </label>
            </div>

            <label className="field-block">
              题干
              <textarea
                rows={5}
                value={stem}
                onChange={(e) => setStem(e.target.value)}
                placeholder="请输入题目内容，支持多行"
                required
              />
            </label>

            {isEssay ? (
              <fieldset className="paper-mode">
                <legend>解答题参考答案</legend>
                <p className="field-hint">每条答案支持换行。去除首尾空白、合并连续空白后，与任意一条完全一致即得分。</p>
                {referenceAnswers.map((answer, index) => (
                  <div className="option-editor-row" key={index}>
                    <label className="option-text-input">
                      参考答案 {index + 1}
                      <textarea
                        rows={2}
                        value={answer}
                        onChange={e => setReferenceAnswers(all => all.map((value, i) => i === index ? e.target.value : value))}
                        placeholder="请输入一条完整答案"
                        required
                      />
                    </label>
                    {referenceAnswers.length > 1 && (
                      <button type="button" className="btn-text danger" aria-label={`移除参考答案 ${index + 1}`}
                        onClick={() => setReferenceAnswers(all => all.filter((_, i) => i !== index))}>移除</button>
                    )}
                  </div>
                ))}
                <button type="button" className="btn-secondary" onClick={() => setReferenceAnswers(all => [...all, ''])}>添加等价答案</button>
              </fieldset>
            ) : (
              <div className="field-block">
                <span className="field-legend">选项与标准答案</span>
                {optionRows.map((row, index) => (
                  <div className="option-editor-row" key={`${row.key}-${index}`}>
                    <input
                      className="option-key-input"
                      value={row.key}
                      onChange={(e) => updateOption(index, 'key', e.target.value.toUpperCase())}
                      maxLength={2}
                      aria-label="选项键"
                    />
                    <textarea
                      rows={2}
                      className="option-text-input"
                      value={row.text}
                      onChange={(e) => updateOption(index, 'text', e.target.value)}
                      placeholder={`选项${row.key}`}
                    />
                    <label className="option-answer">
                      <input
                        type={isMultiple ? 'checkbox' : 'radio'}
                        name="standard-answer"
                        checked={answerKeys.includes(row.key)}
                        onChange={() => toggleAnswer(row.key)}
                      />
                      答案
                    </label>
                    {optionRows.length > 2 && type !== 'trueFalse' && (
                      <button type="button" className="btn-text" onClick={() => removeOption(index)}>
                        删除
                      </button>
                    )}
                  </div>
                ))}
                {type !== 'trueFalse' && (
                  <button type="button" className="btn-secondary" onClick={addOption}>
                    添加选项
                  </button>
                )}
              </div>
            )}

            <label className="field-block">
              解析（选填）
              <textarea
                rows={3}
                value={explanation}
                onChange={(e) => setExplanation(e.target.value)}
                placeholder="交卷后按考试公开策略展示"
              />
            </label>
            <label>
              默认分值
              <input
                type="number"
                min={0.01}
                step={0.01}
                value={defaultScore}
                onChange={(e) => setDefaultScore(e.target.value)}
                required
              />
            </label>

            <div className="form-actions">
              <button type="submit" className="btn-primary" disabled={submitting || !!conflict || !!busyQuestionId}>
                {submitting ? '保存中…' : reviseQuestionId ? '发布新版本' : '创建'}
              </button>
              {reviseQuestionId && (
                <button
                  type="button"
                  className="btn-text"
                  onClick={() => {
                    setRevision(null)
                    setConflict('')
                    setStem('')
                    setReferenceAnswers([''])
                    setExplanation('')
                    setDefaultScore('1')
                  }}
                >
                  取消修订
                </button>
              )}
            </div>
          </form>
        )}
      </section>

      <section className="card">
        <div className="filter-box">
          <h2>题目列表 <small>共 {total} 题</small></h2>
          <select aria-label="按分类筛选" value={filterCategory} onChange={e => { setFilterCategory(e.target.value); changePage(1) }}>
            <option value="">全部分类</option>
            {categories.map(category => <option value={category.id} key={category.id}>{category.name}</option>)}
          </select>
          <input type="search" aria-label="搜索题干" placeholder="在此题库搜索题干" value={query} onChange={e => { setQuery(e.target.value); changePage(1) }} />
          {(query || filterCategory) && <button type="button" className="btn-text" onClick={() => {setQuery(''); setFilterCategory(''); changePage(1)}}>清除筛选</button>}
          {error && <button onClick={() => { setError(''); void reload() }}>重试</button>}
        </div>
        {loading ? (
          <p>加载中…</p>
        ) : (
          <table className="data-table">
            <thead>
              <tr>
                <th>题型</th>
                <th>题干</th>
                <th>难度</th>
                <th>状态</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              {questions.map((q) => {
                const v = q.currentVersion
                return (
                  <tr key={q.id}>
                    <td>{TYPE_LABELS[v?.type ?? ''] ?? v?.type ?? '—'}</td>
                    <td className="stem-cell">{v?.stem ?? '—'}</td>
                    <td>{DIFFICULTY_LABELS[v?.difficulty ?? ''] ?? v?.difficulty ?? '—'}</td>
                    <td>{q.status === 'active' ? '启用' : '停用'}</td>
                    <td>
                      <button type="button" className="btn-text" disabled={!!busyQuestionId || submitting || !(v?.id || q.latestVersionId)} onClick={() => void startRevise(q.id)}>
                        修订新版本
                      </button>
                      <button type="button" className="btn-text" onClick={() => void openCopy(q)}>
                        复制为新题
                      </button>
                      <button type="button" className="btn-text" onClick={() => void showHistory(q.id)}>
                        版本历史
                      </button>
                      <button
                        type="button"
                        className={q.status === 'active' ? 'btn-text danger' : 'btn-text'}
                        disabled={!!busyQuestionId}
                        onClick={() => void toggleQuestionStatus(q)}
                      >
                        {q.status === 'active' ? '停用' : '启用'}
                      </button>
                    </td>
                  </tr>
                )
              })}
              {questions.length === 0 && (
                <tr>
                  <td colSpan={5}>{error ? '题目未加载' : filterCategory || query ? '未找到匹配题目' : '暂无题目'}</td>
                </tr>
              )}
            </tbody>
          </table>
        )}
        {total > 50 && <div className="inline-form">
          <button disabled={loading || page <= 1} onClick={() => changePage(page - 1)}>上一页</button>
          第 {page} / {Math.ceil(total / 50)} 页
          <button disabled={loading || page * 50 >= total} onClick={() => changePage(page + 1)}>下一页</button>
        </div>}
        {historyQuestionId && (
          <Dialog label="版本历史" onDismiss={() => setHistoryQuestionId('')} busy={false}>
            <h3>版本历史 · {historyQuestionId}</h3>
            <table className="data-table">
              <thead>
                <tr>
                  <th>版本</th>
                  <th>当时分类</th>
                  <th>当时知识点</th>
                  <th>题型</th>
                  <th>题干</th>
                  <th>创建时间</th>
                </tr>
              </thead>
              <tbody>
                {historyVersions.map((item) => (
                  <tr key={item.id}>
                    <td>v{item.versionNo ?? '—'}</td>
                    <td>{item.categoryName ?? '未留存'}</td>
                    <td>{item.knowledgePointName ?? '—'}</td>
                    <td>{TYPE_LABELS[item.type] ?? item.type}</td>
                    <td className="stem-cell">{item.stem}
                      <details><summary>查看修订内容</summary>
                        {item.options?.map(option => <div key={option.key}>{option.key} · {option.text}</div>)}
                        {item.type !== 'essay' && <p>答案　{item.standardAnswer?.join('、')}</p>}
                        <p>解析　{item.explanation || '无'}</p>
                        <p>难度　{item.difficulty}　分值　{item.defaultScore}</p>
                      </details>
                      {item.type === 'essay' && !!item.standardAnswer?.length && (
                        <details><summary>参考答案 · 任一即可</summary><ol className="answer-list">
                          {item.standardAnswer.map((answer, i) => <li key={i}>{answer}</li>)}
                        </ol></details>
                      )}
                    </td>
                    <td>{formatEnterpriseTime(item.createdAt)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
            <button type="button" className="btn-text" onClick={() => setHistoryQuestionId('')}>
              关闭
            </button>
          </Dialog>
        )}
      </section>

      {copyQuestion && (
        <Dialog label="复制为新题" onDismiss={() => setCopyQuestion(null)} busy={copying} error={error}>
            <h2>复制为新题</h2>
            <p className="page-desc">将生成独立逻辑题目。停用原题需另行确认，不会与复制合并。</p>
            <label className="field">
              目标题库（仅启用）
              <select
                value={copyBankId}
                onChange={(e) => void handleCopyBankChange(e.target.value)}
              >
                {banks.map((bank) => (
                  <option key={bank.id} value={bank.id}>
                    {bank.name}
                  </option>
                ))}
              </select>
            </label>
            <label className="field">
              目标分类
              <select
                value={copyCategoryId}
                onChange={(e) => setCopyCategoryId(e.target.value)}
              >
                {copyCategories.map((category) => (
                  <option key={category.id} value={category.id}>
                    {category.name}
                  </option>
                ))}
              </select>
            </label>
            <div className="modal-actions">
              <button
                type="button"
                className="btn-secondary"
                onClick={() => setCopyQuestion(null)}
                disabled={copying}
              >
                取消
              </button>
              <button
                type="button"
                className="btn-primary"
                onClick={() => void submitCopy()}
                disabled={copying || !copyBankId || !copyCategoryId}
              >
                {copying ? '复制中…' : '确认复制'}
              </button>
            </div>
        </Dialog>
      )}
    </div>
  )
}
