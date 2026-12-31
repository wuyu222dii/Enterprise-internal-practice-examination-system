import { usePageLoad } from '../usePageLoad'
import { confirmAction } from '../confirmAction'
import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { apiFetch } from '../api/client'

interface DepartmentDto {
  id: string
  name: string
  parentId: string | null
  path: string
  status: string
  employeeCount: number
  children?: DepartmentDto[]
}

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

export default function DepartmentsPage() {
  const [departments, setDepartments] = useState<DepartmentDto[]>([])
  const [error, setError] = useState('')
  const [filter, setFilter] = useState('')
  const [changedId, setChangedId] = useState('')
  const [name, setName] = useState('')
  const [parentId, setParentId] = useState('dept_root')
  const [submitting, setSubmitting] = useState(false)
  const [editingId, setEditingId] = useState('')
  const [editName, setEditName] = useState('')
  const [editParentId, setEditParentId] = useState('')
  const [updatingId, setUpdatingId] = useState('')

  const read = useCallback(async (signal: AbortSignal) => {
    try {
      const { data } = await apiFetch<DepartmentDto[]>('/departments?format=tree', { signal })
      if (!signal.aborted) setDepartments(data)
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
      const {data} = await apiFetch<DepartmentDto>('/departments', {
        method: 'POST',
        body: JSON.stringify({ name, parentId }),
      })
      setChangedId(data.id)
      setName('')
      setFilter('')
      await reload()
    } catch (err) {
      setError(err instanceof Error ? err.message : '创建失败')
    } finally {
      setSubmitting(false)
    }
  }

  async function patchDepartment(id: string, body: Record<string, string>) {
    const target = flat.find(d => d.id === id)
    if (!target || updatingId) return
    if (body.status === 'disabled' && !await confirmAction('停用「' + target.path + '」后，该部门将无法接收新员工。', '确认停用')) return
    if (body.parentId && flattenDepartments([target]).some(child => child.id === body.parentId)) {
      setError('不能移动到本部门或其下级部门，请重新选择上级部门。')
      return
    }
    if (body.parentId && target.parentId !== body.parentId && !await confirmAction('将「' + target.path + '」移至「' + flat.find(d => d.id === body.parentId)?.path + '」，下级部门的路径也会改变。', '确认移动')) return
    setUpdatingId(id)
    setError('')
    try {
      await apiFetch(`/departments/${id}`, {
        method: 'PATCH',
        body: JSON.stringify(body),
      })
      setEditingId('')
      setFilter('')
      setChangedId(id)
      await reload()
    } catch (err) {
      setError(err instanceof Error ? err.message : '更新失败')
    } finally {
      setUpdatingId('')
    }
  }

  const flat = flattenDepartments(departments)
  const shown = flat.filter(d => d.path.toLowerCase().includes(filter.trim().toLowerCase()))
  useEffect(() => {
    if (!loading && changedId) document.getElementById('dept-' + changedId)?.scrollIntoView({ block: 'nearest' })
  }, [loading, changedId])

  return (
    <div className="page">
      <header className="page-header">
        <h1>部门管理</h1>
        <p className="page-desc">按组织层级查看员工归属，移动部门时下级路径会一起更新。</p>
      </header>

      {error && <p className="form-error" role="alert">{error}</p>}

      <section className="card">
        <h2>新建部门</h2>
        <form className="inline-form" onSubmit={handleCreate}>
          <label>
            部门名称
            <input
              type="text"
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="部门名称"
              required
            />
          </label>
          <label>
            上级部门
            <select value={parentId} onChange={(e) => setParentId(e.target.value)}>
              {flat.map((d) => (
                <option key={d.id} value={d.id}>
                  {d.path}
                </option>
              ))}
            </select>
          </label>
          <button type="submit" className="btn-primary" disabled={submitting}>
            {submitting ? '创建中…' : '创建'}
          </button>
        </form>
      </section>

      <section className="card">
        <div className="filter-box">
          <h2>组织层级 <small>{shown.length} 个部门</small></h2>
          <input aria-label="按部门路径筛选" type="search" placeholder="按部门路径筛选" disabled={!!editingId} value={filter} onChange={e => setFilter(e.target.value)} />
          {error && <button onClick={() => { setError(''); void reload() }}>重试加载</button>}
        </div>
        {loading ? (
          <p>加载中…</p>
        ) : (
          <table className="data-table">
            <thead>
              <tr>
                <th>路径</th>
                <th>状态</th>
                <th>员工数</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              {shown.map((d) => (
                <tr key={d.id} id={'dept-' + d.id} className={changedId === d.id ? 'highlight' : undefined}>
                  <td>
                    {editingId === d.id ? (
                      <div className="inline-form">
                        <input
                          value={editName}
                          onChange={(e) => setEditName(e.target.value)}
                          aria-label="部门名称"
                        />
                        {d.parentId && <select
                          value={editParentId}
                          onChange={(e) => setEditParentId(e.target.value)}
                          aria-label="上级部门"
                        >
                          {flat
                            .filter((item) => item.id !== d.id)
                            .map((item) => (
                              <option key={item.id} value={item.id}>
                                {item.path}
                              </option>
                            ))}
                        </select>}
                      </div>
                    ) : (
                      <div style={{paddingLeft: Math.min(5, Math.max(0, d.path.split('/').length - 2)) * 16}}>
                        <strong>{d.parentId && '↳ '}{d.name}</strong>
                        <small className="sub-line">{d.path}</small>
                      </div>
                    )}
                  </td>
                  <td>{d.status === 'active' ? '启用' : '停用'}</td>
                  <td>{d.employeeCount}</td>
                  <td>
                    {editingId === d.id ? (
                      <>
                        <button
                          type="button"
                          className="btn-text"
                          disabled={updatingId === d.id}
                          onClick={() =>
                            patchDepartment(d.id, {
                              name: editName,
                              ...(d.parentId && {parentId: editParentId}),
                            })
                          }
                        >
                          保存
                        </button>
                        <button type="button" className="btn-text" onClick={() => setEditingId('')}>
                          取消
                        </button>
                      </>
                    ) : (
                      <>
                        <button
                          type="button"
                          disabled={!!updatingId}
                          className="btn-text"
                          onClick={() => {
                            setEditingId(d.id)
                            setEditName(d.name)
                            setEditParentId(d.parentId || 'dept_root')
                          }}
                        >
                          {d.parentId ? '改名 / 移动' : '改名'}
                        </button>
                        {d.id !== 'dept_root' && (
                          <button
                            type="button"
                            className={d.status === 'active' ? 'btn-text danger' : 'btn-text'}
                            disabled={!!updatingId}
                            onClick={() =>
                              patchDepartment(d.id, {
                                status: d.status === 'active' ? 'disabled' : 'active',
                              })
                            }
                          >
                            {d.status === 'active' ? '停用' : '启用'}
                          </button>
                        )}
                      </>
                    )}
                  </td>
                </tr>
              ))}
              {shown.length === 0 && (
                <tr>
                  <td colSpan={4}>{error ? '加载失败' : filter ? '未找到匹配部门，请修改筛选条件' : '暂无部门'}</td>
                </tr>
              )}
            </tbody>
          </table>
        )}
      </section>
    </div>
  )
}
