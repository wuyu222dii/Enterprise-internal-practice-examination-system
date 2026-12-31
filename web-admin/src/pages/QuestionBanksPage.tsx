import { usePageLoad } from '../usePageLoad'
import { confirmAction } from '../confirmAction'
import { useCallback, useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { apiFetch } from '../api/client'

interface QuestionBankDto {
  id: string
  name: string
  status: string
  practiceEnabled: boolean
  mockEnabled: boolean
  createdAt: string
}

export default function QuestionBanksPage() {
  const [banks, setBanks] = useState<QuestionBankDto[]>([])
  const [error, setError] = useState('')
  const [filter, setFilter] = useState('')
  const [name, setName] = useState('')
  const [practiceEnabled, setPracticeEnabled] = useState(true)
  const [mockEnabled, setMockEnabled] = useState(true)
  const [submitting, setSubmitting] = useState(false)
  const [updatingId, setUpdatingId] = useState('')

  const read = useCallback(async (signal: AbortSignal) => {
    try {
      const { data } = await apiFetch<QuestionBankDto[]>('/question-banks', { signal })
      if (!signal.aborted) setBanks(data)
    } catch (err) {
      if (!signal.aborted) setError(err instanceof Error ? err.message : '加载失败')
    }
  }, [])

  const { loading, reload } = usePageLoad(read)

  async function handleCreate(e: FormEvent) {
    e.preventDefault()
    setSubmitting(true)
    setError('')
    try {
      await apiFetch('/question-banks', {
        method: 'POST',
        body: JSON.stringify({ name, practiceEnabled, mockEnabled }),
      })
      setName('')
      await reload()
    } catch (err) {
      setError(err instanceof Error ? err.message : '创建失败')
    } finally {
      setSubmitting(false)
    }
  }

  async function patchBank(id: string, body: Record<string, unknown>) {
    if (updatingId) return
    if (body.status === 'disabled' && !await confirmAction('停用「' + banks.find(item => item.id === id)?.name + '」后，不再用于新的练习和模拟。已发布试卷保持不变。', '停用题库')) return
    setUpdatingId(id)
    setError('')
    try {
      await apiFetch(`/question-banks/${id}`, {
        method: 'PATCH',
        body: JSON.stringify(body),
      })
      await reload()
    } catch (err) {
      setError(err instanceof Error ? err.message : '更新失败')
    } finally {
      setUpdatingId('')
    }
  }

  const shown = banks.filter(bank => bank.name.toLowerCase().includes(filter.trim().toLowerCase()))
  return (
    <div className="page">
      <header className="page-header">
        <h1>题库管理</h1>
        <p className="page-desc">点击题库名称管理试题。练习与模拟分别开放，停用后保留已发布试卷。</p>
      </header>

      {error && <p className="form-error" role="alert">{error}</p>}

      <section className="card">
        <h2>新建题库</h2>
        <form className="inline-form" onSubmit={handleCreate}>
          <label>
            题库名称
            <input
              type="text"
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="题库名称"
              required
            />
          </label>
          <label className="checkbox-label">
            <input
              type="checkbox"
              checked={practiceEnabled}
              onChange={(e) => setPracticeEnabled(e.target.checked)}
            />
            开放练习
          </label>
          <label className="checkbox-label">
            <input
              type="checkbox"
              checked={mockEnabled}
              onChange={(e) => setMockEnabled(e.target.checked)}
            />
            开放模拟
          </label>
          <button type="submit" className="btn-primary" disabled={submitting}>
            {submitting ? '创建中…' : '创建'}
          </button>
        </form>
      </section>

      <section className="card">
        <div className="filter-box">
          <h2>题库列表 <small>共 {shown.length} 个</small></h2>
          <input type="search" aria-label="搜索题库" value={filter} onChange={e => setFilter(e.target.value)} placeholder="搜索题库名称" />
          {error && <button onClick={() => { setError(''); void reload() }}>重试加载</button>}
        </div>
        {loading ? (
          <p>加载中…</p>
        ) : (
          <table className="data-table">
            <thead>
              <tr>
                <th>名称</th>
                <th>状态</th>
                <th>练习</th>
                <th>模拟</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              {shown.map((b) => (
                <tr key={b.id}>
                  <td><Link to={'/question-banks/' + b.id + '/questions'}>{b.name}</Link></td>
                  <td><span className={b.status === 'active' ? 'badge ok' : 'badge'}>{b.status === 'active' ? '启用' : '停用'}</span></td>
                  <td>
                    <label className="checkbox-label">
                      <input
                        type="checkbox"
                        role="switch" aria-label={b.name + '开放练习'} checked={b.practiceEnabled}
                        disabled={!!updatingId}
                        onChange={(e) => patchBank(b.id, { practiceEnabled: e.target.checked })}
                      />
                      {b.practiceEnabled ? '开' : '关'}
                    </label>
                  </td>
                  <td>
                    <label className="checkbox-label">
                      <input
                        type="checkbox"
                        role="switch" aria-label={b.name + '开放模拟'} checked={b.mockEnabled}
                        disabled={!!updatingId}
                        onChange={(e) => patchBank(b.id, { mockEnabled: e.target.checked })}
                      />
                      {b.mockEnabled ? '开' : '关'}
                    </label>
                  </td>
                  <td>
                    <Link to={`/question-banks/${b.id}/questions`}>题目</Link>
                    {' · '}
                    <Link to={`/import?bankId=${b.id}`}>导入</Link>
                    {' · '}
                    <button
                      type="button"
                      className={b.status === 'active' ? 'btn-text danger' : 'btn-text'}
                      disabled={!!updatingId}
                      onClick={() =>
                        patchBank(b.id, {
                          status: b.status === 'active' ? 'disabled' : 'active',
                        })
                      }
                    >
                      {b.status === 'active' ? '停用题库' : '启用题库'}
                    </button>
                  </td>
                </tr>
              ))}
              {shown.length === 0 && (
                <tr>
                  <td colSpan={5}>{error ? '列表加载失败' : filter ? '暂无匹配题库' : '暂无题库'}</td>
                </tr>
              )}
            </tbody>
          </table>
        )}
      </section>
    </div>
  )
}
