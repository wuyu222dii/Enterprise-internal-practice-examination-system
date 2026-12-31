import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import { apiDownload, apiFetch } from '../api/client'

interface QuestionBankDto {
  id: string
  name: string
  status: string
}

interface ImportTaskDto {
  id: string
  questionBankId: string
  status: string
  importableCount: number
  errorCount: number
  totalCount?: number
  fileAvailable: boolean
  importedCount: number
}

interface ValidRow {
  sheetName?: string
  rowNum: number
  type: string
  stem: string
  difficulty: string
  defaultScore?: number
  categoryName?: string
  knowledgePointName?: string
}

interface ErrorRow {
  sheetName?: string
  rowNum: number
  message: string
  errorType?: string
  field?: string
  stemSummary?: string
}

interface ImportPreview {
  taskId: string
  status: string
  confirmToken: string | null
  importableCount: number
  errorCount: number
  totalCount?: number
  validRows: ValidRow[]
  errorRows: ErrorRow[]
  pendingHierarchy?: {
    categories?: string[]
    knowledgePoints?: { category: string; name: string }[]
  }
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

const STATUS_LABELS: Record<string, string> = {
  preview_ready: '待确认',
  needs_revalidation: '需重新校验',
  completed: '已完成',
  cancelled: '已取消',
  expired: '已过期',
  failed: '失败',
}

const PAGE_SIZE = 20

export default function ImportPage() {
  const [searchParams] = useSearchParams()
  const taskId = searchParams.get('taskId')
  const bankId = searchParams.get('bankId') ?? ''
  return <ImportForm key={taskId ? `task:${taskId}` : `bank:${bankId}`} taskId={taskId} initialBankId={bankId} />
}

function ImportForm({ taskId, initialBankId }: { taskId: string | null; initialBankId: string }) {
  const [banks, setBanks] = useState<QuestionBankDto[]>([])
  const [bankId, setBankId] = useState(initialBankId)
  const [file, setFile] = useState<File | null>(null)
  const [task, setTask] = useState<ImportTaskDto | null>(null)
  const [preview, setPreview] = useState<ImportPreview | null>(null)
  const [loading, setLoading] = useState(Boolean(taskId))
  const [error, setError] = useState('')
  const [confirming, setConfirming] = useState(false)
  const [confirmed, setConfirmed] = useState(false)
  const [hierarchyConfirmed, setHierarchyConfirmed] = useState(false)
  const [validPage, setValidPage] = useState(1)
  const [errorPage, setErrorPage] = useState(1)

  useEffect(() => {
    apiFetch<QuestionBankDto[]>('/question-banks')
      .then(({ data }) => setBanks(data))
      .catch(() => setError('题库加载失败，请重试。'))
  }, [])

  const loadPreview = useCallback(async (taskId: string, signal?: AbortSignal) => {
    const { data } = await apiFetch<ImportPreview>(`/import/tasks/${taskId}/preview`, {signal})
    if (signal?.aborted) return
    setPreview(data)
    const pendingCats = data.pendingHierarchy?.categories ?? []
    const pendingKps = data.pendingHierarchy?.knowledgePoints ?? []
    setHierarchyConfirmed(pendingCats.length === 0 && pendingKps.length === 0)
    setValidPage(1)
    setErrorPage(1)
  }, [])

  useEffect(() => {
    if (!taskId) return
    const controller = new AbortController()
    const { signal } = controller
    apiFetch<ImportTaskDto>(`/import/tasks/${taskId}`, { signal })
      .then(async ({ data }) => {
        if (signal.aborted) return
        setTask(data)
        setBankId(data.questionBankId)
        await loadPreview(data.id, signal)
      })
      .catch(err => { if (!signal.aborted) setError(err instanceof Error ? err.message : '加载任务失败') })
      .finally(() => { if (!signal.aborted) setLoading(false) })
    return () => controller.abort()
  }, [taskId, loadPreview])

  const totalCount = preview
    ? (preview.totalCount ?? preview.importableCount + preview.errorCount)
    : 0
  const validRows = preview?.validRows ?? []
  const errorRows = preview?.errorRows ?? []
  const validPages = Math.max(1, Math.ceil(validRows.length / PAGE_SIZE))
  const errorPages = Math.max(1, Math.ceil(errorRows.length / PAGE_SIZE))
  const pagedValid = validRows.slice((validPage - 1) * PAGE_SIZE, validPage * PAGE_SIZE)
  const pagedErrors = errorRows.slice((errorPage - 1) * PAGE_SIZE, errorPage * PAGE_SIZE)

  async function handleUpload(e: FormEvent) {
    e.preventDefault()
    if (!bankId || !file) return
    setTask(null)
    setPreview(null)
    if (!/\.xlsx$/i.test(file.name) || !file.size || file.size > 10 * 1024 * 1024) {
      setError('请选择非空且不超过 10 MB 的 .xlsx 文件')
      return
    }
    setLoading(true)
    setError('')
    setConfirmed(false)
    try {
      const formData = new FormData()
      formData.append('file', file)
      formData.append('questionBankId', bankId)
      const { data: created } = await apiFetch<ImportTaskDto>('/import/tasks', { method: 'POST', body: formData })
      setTask(created)
      await loadPreview(created.id)
    } catch (err) {
      setError(err instanceof Error ? err.message : '上传失败')
    } finally {
      setLoading(false)
    }
  }

  async function handleConfirm() {
    if (!task || !preview?.confirmToken || confirming || loading || !canConfirm) return
    const pendingCats = preview.pendingHierarchy?.categories ?? []
    const pendingKps = preview.pendingHierarchy?.knowledgePoints ?? []
    if ((pendingCats.length > 0 || pendingKps.length > 0) && !hierarchyConfirmed) {
      setError('存在未知分类或知识点，请确认创建后再导入')
      return
    }
    setConfirming(true)
    setError('')
    try {
      const needsHierarchy = pendingCats.length > 0 || pendingKps.length > 0
      const { data } = await apiFetch<{ importedCount: number }>(`/import/tasks/${task.id}/confirm`, {
        method: 'POST',
        headers: { 'Idempotency-Key': `import-${task.id}` },
        body: JSON.stringify({
          confirmToken: preview.confirmToken,
          confirmPendingHierarchy: needsHierarchy,
          ...(needsHierarchy ? { hierarchyConfirm: { confirmPendingHierarchy: true } } : {}),
        }),
      })
      setConfirmed(true)
      setTask({ ...task, status: 'completed', importedCount: data.importedCount })
    } catch (err) {
      setError(err instanceof Error ? err.message : '确认失败')
      try {
        const { data } = await apiFetch<ImportTaskDto>(`/import/tasks/${task.id}`)
        setTask(data)
        await loadPreview(data.id)
      } catch {
        // keep original error
      }
    } finally {
      setConfirming(false)
    }
  }

  async function handleRevalidate() {
    if (!task) return
    setLoading(true)
    setError('')
    try {
      await apiFetch(`/import/tasks/${task.id}/revalidate`, { method: 'POST' })
      const { data } = await apiFetch<ImportTaskDto>(`/import/tasks/${task.id}`)
      setTask(data)
      setConfirmed(false)
      await loadPreview(data.id)
    } catch (err) {
      setError(err instanceof Error ? err.message : '重新校验失败')
    } finally {
      setLoading(false)
    }
  }

  async function download(path: string, filename: string) {
    setError('')
    try {
      await apiDownload(path, filename)
    } catch (err) {
      setError(err instanceof Error ? err.message : '下载失败')
    }
  }

  const statusLabel = STATUS_LABELS[task?.status ?? preview?.status ?? '']
    ?? task?.status
    ?? preview?.status
    ?? ''
  const canConfirm = Boolean(
    preview
      && preview.importableCount > 0
      && task?.id === preview.taskId
      && !confirmed
      && task?.status === 'preview_ready'
      && preview.confirmToken,
  )
  const canRevalidate = task?.fileAvailable
    && (task.status === 'needs_revalidation' || task.status === 'expired' || task.status === 'preview_ready')

  return (
    <div className="page">
      <header className="page-header">
        <h1>题目导入</h1>
        <p className="page-desc">上传 Excel 后先检查校验结果，确认后才写入题库。</p>
        <div className="page-actions"><Link to="/import/tasks">查看导入任务 →</Link></div>
      </header>

      {error && <p className="form-error" role="alert">{error}</p>}

      <section className="card">
        <ol className="step-track" aria-label="导入进度">
          {['上传 Excel', '校验预览', '确认导入'].map((text, index) => {
            const progress = task?.status === 'completed' ? 3 : confirming ? 2 : preview || task ? 1 : 0
            return <li key={text} aria-current={index === progress ? 'step' : undefined} className={index === progress ? 'current' : index < progress ? 'done' : undefined}>
              <b>{index < progress ? '✓' : index + 1}</b>{text}
            </li>
          })}
        </ol>
        <h2>上传 Excel</h2>
        <p className="page-desc">
          使用标准 .xlsx 模板，最多 1,000 行、10 MB，兼容历史九列模板。请保留表头顺序，不要插入公式、宏或外部链接。
          单选、多选的选项按 A 到 D 分列。判断题填写“正确”或“错误”，解答题在“正确答案”列填写一条完整答案（可换行），额外答案在“等价答案”列每行填写一条。判断题和解答题的选项留空。难度默认中等，分值默认 1 分。
        </p>
        <form className="inline-form" onSubmit={handleUpload}>
          <label>
            目标题库
            <select value={bankId} disabled={loading || confirming} onChange={(e) => {
              setBankId(e.target.value)
              setTask(null)
              setPreview(null)
            }} required>
              <option value="">请选择</option>
              {banks.map((b) => (
                <option key={b.id} value={b.id} disabled={b.status !== 'active'}>
                  {b.name}
                </option>
              ))}
            </select>
          </label>
          <label>
            Excel 文件
            <input
              type="file"
              accept=".xlsx"
              onChange={(e) => setFile(e.target.files?.[0] ?? null)}
              required
            />
          </label>
          <button type="button" className="btn-text" onClick={() => void download(`/import/template?questionBankId=${bankId}`, 'import-template.xlsx')} disabled={!bankId}>
            下载模板
          </button>
          <button type="submit" className="btn-primary" disabled={loading || confirming || !bankId || !file}>
            {loading ? '上传中…' : '上传并校验'}
          </button>
        </form>
      </section>

      {task && !preview && !loading && (
        <p className="locked-banner">任务 {task.id} 已保留。<Link to="/import/tasks">返回任务列表继续处理</Link></p>
      )}
      {preview && (
        <section className="card">
          <h2>校验预览 <small>{statusLabel}</small></h2>
          {preview.errorCount > 0 && <p className="locked-banner">
            发现 {preview.errorCount} 条不可导入记录。<a href="#rejected-rows">定位问题行</a>
          </p>}
          <p>
            总数 {totalCount} = 可导入 {preview.importableCount} + 不可导入 {preview.errorCount}
            {task && ` · 任务 ${task.id} · 状态 ${statusLabel}`}
          </p>

          <p>
            待建分类 {preview.pendingHierarchy?.categories?.length ?? 0} 个，待建知识点 {preview.pendingHierarchy?.knowledgePoints?.length ?? 0} 个。
            {task?.status === 'completed' && `本次已导入 ${task.importedCount} 题。`}
            {task?.fileAvailable === false && '文件和错误报告已清理，保留任务摘要。如需导入，请重新上传。'}
          </p>
          {preview.errorCount > 0 && task?.fileAvailable && (
            <p>
              <button type="button" className="btn-text" onClick={() => void download(`/import/tasks/${task.id}/errors`, 'import-errors.xlsx')}>
                下载错误报告
              </button>
            </p>
          )}

          {canRevalidate && task?.status !== 'completed' && (
            <p>
              <button type="button" className="btn-text" onClick={() => void handleRevalidate()} disabled={loading || confirming}>
                {loading ? '校验中…' : '重新校验'}
              </button>
              {task?.status === 'expired' && '（已过期，不可直接确认）'}
              {task?.status === 'needs_revalidation' && '（题库依据已变化，请重新校验后再导入）'}
            </p>
          )}

          {validRows.length > 0 && (
            <>
              <h3>可导入行</h3>
              <table className="data-table">
                <thead>
                  <tr>
                    <th>工作表</th>
                    <th>行号</th>
                    <th>分类</th>
                    <th>知识点</th>
                    <th>题型</th>
                    <th>题干</th>
                    <th>难度</th>
                    <th>分值</th>
                  </tr>
                </thead>
                <tbody>
                  {pagedValid.map((row) => (
                    <tr key={`${row.sheetName ?? ''}-${row.rowNum}`}>
                      <td>{row.sheetName ?? '—'}</td>
                      <td>{row.rowNum}</td>
                      <td>{row.categoryName ?? '—'}
                        {canConfirm && row.categoryName && preview.pendingHierarchy?.categories?.includes(row.categoryName) && '（待建）'}
                      </td>
                      <td>{row.knowledgePointName ?? '—'}
                        {canConfirm && preview.pendingHierarchy?.knowledgePoints?.some(k =>
                          k.category === row.categoryName && k.name === row.knowledgePointName) && '（待建）'}
                      </td>
                      <td>{TYPE_LABELS[row.type] ?? row.type}</td>
                      <td className="stem-cell">{row.stem}</td>
                      <td>{DIFFICULTY_LABELS[row.difficulty] ?? row.difficulty}</td>
                      <td>{row.defaultScore ?? 1}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {validPages > 1 && (
                <p>
                  <button type="button" className="btn-text" disabled={validPage <= 1} onClick={() => setValidPage((p) => p - 1)}>
                    上一页
                  </button>
                  {' '}第 {validPage} / {validPages} 页{' '}
                  <button type="button" className="btn-text" disabled={validPage >= validPages} onClick={() => setValidPage((p) => p + 1)}>
                    下一页
                  </button>
                </p>
              )}
            </>
          )}

          {errorRows.length > 0 && (
            <>
              <h3 id="rejected-rows" tabIndex={-1}>不可导入行</h3>
              <table className="data-table">
                <thead>
                  <tr>
                    <th>工作表</th>
                    <th>行号</th>
                    <th>类型</th>
                    <th>字段</th>
                    <th>题干摘要</th>
                    <th>错误说明</th>
                  </tr>
                </thead>
                <tbody>
                  {pagedErrors.map((row) => (
                    <tr key={`${row.sheetName ?? ''}-${row.rowNum}-${row.message}`}>
                      <td>{row.sheetName ?? '—'}</td>
                      <td>{row.rowNum}</td>
                      <td>{row.errorType === 'duplicate' ? '重复' : row.errorType === 'conflict' ? '答案冲突' : '校验错误'}</td>
                      <td>{row.field ?? '—'}</td>
                      <td>{row.stemSummary ?? '—'}</td>
                      <td>{row.message}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {errorPages > 1 && (
                <p>
                  <button type="button" className="btn-text" disabled={errorPage <= 1} onClick={() => setErrorPage((p) => p - 1)}>
                    上一页
                  </button>
                  {' '}第 {errorPage} / {errorPages} 页{' '}
                  <button type="button" className="btn-text" disabled={errorPage >= errorPages} onClick={() => setErrorPage((p) => p + 1)}>
                    下一页
                  </button>
                </p>
              )}
            </>
          )}

          {canConfirm && (
            <div style={{ marginTop: '1rem' }}>
              {(preview.pendingHierarchy?.categories?.length ?? 0) > 0
                || (preview.pendingHierarchy?.knowledgePoints?.length ?? 0) > 0 ? (
                <div className="hierarchy-confirm">
                  <p>Excel 中含未知分类或知识点，确认后将一并创建并归入对应题目：</p>
                  {(preview.pendingHierarchy?.categories?.length ?? 0) > 0 && (
                    <>
                      <p>待建分类</p>
                      <ul>
                        {preview.pendingHierarchy?.categories?.map((name) => (
                          <li key={name}>{name}</li>
                        ))}
                      </ul>
                    </>
                  )}
                  {(preview.pendingHierarchy?.knowledgePoints?.length ?? 0) > 0 && (
                    <>
                      <p>待建知识点</p>
                      <ul>
                        {preview.pendingHierarchy?.knowledgePoints?.map((item) => (
                          <li key={`${item.category}-${item.name}`}>
                            {item.category} / {item.name}
                          </li>
                        ))}
                      </ul>
                    </>
                  )}
                  <label className="checkbox-label">
                    <input
                      type="checkbox"
                      checked={hierarchyConfirmed}
                      onChange={(e) => setHierarchyConfirmed(e.target.checked)}
                    />
                    确认创建未知分类和知识点
                  </label>
                </div>
              ) : null}
              <button
                type="button"
                className="btn-primary"
                onClick={handleConfirm}
                disabled={
                  loading || confirming
                  || (((preview.pendingHierarchy?.categories?.length ?? 0) > 0
                    || (preview.pendingHierarchy?.knowledgePoints?.length ?? 0) > 0)
                    && !hierarchyConfirmed)
                }
              >
                {confirming ? '导入中…' : `确认导入 ${preview.importableCount} 题`}
              </button>
            </div>
          )}

          {confirmed && <p className="form-success" role="status">导入完成</p>}
        </section>
      )}
    </div>
  )
}
