import Dialog from '../Dialog'
import { confirmAction } from '../confirmAction'
import { useEffect, useState } from 'react'
import { ApiError, apiFetch, getStoredSession } from '../api/client'
import { FiveDomainStatus } from '../FiveDomainStatus'
import { Link, useSearchParams } from 'react-router-dom'
import { attemptStatusLabel, publishedExams, type ExamSummary } from '../api/exams'
import ExamStats, { type ExamStatsData } from '../ExamStats'
import { formatEnterpriseTime } from '../formatTime'

interface Monitor extends ExamStatsData {
  attentionAttempts: {
    attemptId: string
    employeeNo: string
    displayName: string
    attemptNumber: number
    reason: string
    attemptStatus: string
  }[]
}

interface OutageEvent {
  id: string
  status: string
  affectedExamIds: string[]
  lockedExamIds: string[]
  phase: 'detected' | 'awaitingConfirmation' | 'underReview' | 'resolved' | 'closed'
  candidateStartedAt: string
  openIntervalEnd?: string
  proposals?: { version: number; proposal: { estimatedSeconds: number; attemptIds: string[] } }[]
  latestProposalVersion: number
  source?: string
  createdAt: string
}

interface PagedOutageEvents {
  items: OutageEvent[]
  total: number
}

export default function MonitorPage() {
  const [exams, setExams] = useState<ExamSummary[]>([])
  const [params, setParams] = useSearchParams()
  const requestedId = params.get('examId') ?? ''
  const examId = requestedId || exams[0]?.id || ''
  const [timeZone, setTimeZone] = useState<string>()
  const [latest, setMonitor] = useState<Monitor | null>(null)
  const monitor = latest?.examId === examId ? latest : null
  const [outages, setOutages] = useState<OutageEvent[]>([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [success, setSuccess] = useState('')
  const [canManage, setCanManage] = useState(false)
  const [reviewing, setReviewing] = useState<OutageEvent | null>(null)
  const [note, setNote] = useState('')
  const [cancelling, setCancelling] = useState(false)
  const [publicReason, setPublicReason] = useState('')
  const [internalReason, setInternalReason] = useState('')
  const [confirmingId, setConfirmingId] = useState('')
  const [rejectingId, setRejectingId] = useState('')
  const [rejectTarget, setRejectTarget] = useState<OutageEvent | null>(null)
  const [rejectReason, setRejectReason] = useState('')

  const [updated, setUpdated] = useState('')
  const [refresh, setRefresh] = useState(0)

  useEffect(() => {
    let active = true
    publishedExams(requestedId)
      .then(choices => {
        if (active) setExams(choices.sort((a, b) => Number(Boolean(b.resultLocked)) - Number(Boolean(a.resultLocked))))
      })
      .catch(err => { if (active) setError(err instanceof Error ? err.message : '加载考试列表失败') })
      .finally(() => { if (active) setLoading(false) })
    return () => { active = false }
  }, [requestedId, refresh])

  useEffect(() => {
    if (!examId) return
    const controller = new AbortController()
    const { signal } = controller
    const canReadEvents = getStoredSession<{hasOutageDisposition: boolean}>()?.hasOutageDisposition
    Promise.all([
      apiFetch<Monitor>(`/admin/exams/${encodeURIComponent(examId)}/monitor`, { signal }),
      canReadEvents ? apiFetch<PagedOutageEvents>('/admin/outage-events?page=1&pageSize=100', { signal }).catch(err => {
        if (err instanceof ApiError && err.status === 403) return null
        throw err
      }) : null,
    ]).then(([stats, events]) => {
      if (signal.aborted) return
      setTimeZone(stats.meta.timezone)
      setMonitor(stats.data)
      setUpdated(stats.meta.serverNow)
      setCanManage(Boolean(events))
      setOutages(events?.data.items.filter(item => item.affectedExamIds.includes(examId)) ?? [])
    }).catch(err => {
      if (signal.aborted) return
      setMonitor(null)
      setCanManage(false)
      setOutages([])
      setError(err instanceof Error ? err.message : '加载监控数据失败')
    })
    return () => controller.abort()
  }, [examId, refresh])

  function refreshMonitor() {
    setError('')
    setMonitor(null)
    setOutages([])
    setCanManage(false)
    setRefresh(value => value + 1)
  }

  async function cancelLocked() {
    if (!publicReason.trim() || !internalReason.trim()) {
      setError('请填写员工可见说明及内部原因')
      return
    }
    if (!await confirmAction('取消「' + selectedExam?.title + '」后无法恢复。确定取消并保留历史记录吗？', '取消整场考试')) return
    setCancelling(true)
    try {
      await apiFetch('/admin/exams/' + examId + '/cancel', {
        method: 'POST', body: JSON.stringify({ employeeVisibleReason: publicReason.trim(), internalReason: internalReason.trim() }),
      })
      setSuccess('已取消整场考试，请人工创建新场次。')
      setPublicReason('')
      setInternalReason('')
      refreshMonitor()
    } catch (err) {
      setError(err instanceof Error ? err.message : '取消失败')
    } finally {
      setCancelling(false)
    }
  }

  function clearRevokedAccess(err: unknown) {
    if (err instanceof ApiError && err.status === 403) {
      setOutages([])
      setCanManage(false)
      setReviewing(null)
      setRejectTarget(null)
    }
  }

  async function openReview(event: OutageEvent) {
    setError('')
    setConfirmingId(event.id)
    try {
      const { data } = await apiFetch<OutageEvent>('/admin/outage-events/' + event.id)
      if (data.phase !== 'awaitingConfirmation' || data.lockedExamIds.length) {
        refreshMonitor()
        return
      }
      setReviewing(data)
      setNote('')
    } catch (err) {
      clearRevokedAccess(err)
      setError(err instanceof Error ? err.message : '读取提案失败')
    } finally {
      setConfirmingId('')
    }
  }

  async function handleConfirmProposal(event: OutageEvent) {
    if (!note.trim()) return
    if (!await confirmAction(`确认故障事件 ${event.id} 的提案 v${event.latestProposalVersion}？确认后考试将按提案恢复运行。`, '确认补时')) return
    setConfirmingId(event.id)
    setError('')
    setSuccess('')
    try {
      await apiFetch(
        `/admin/outage-events/${event.id}/proposals/${event.latestProposalVersion}/confirm`,
        {
          method: 'POST',
          body: JSON.stringify({ confirmationNote: note.trim() }),
        },
      )
      setReviewing(null)
      setSuccess('故障提案已确认')
      refreshMonitor()
    } catch (err) {
      setReviewing(null)
      clearRevokedAccess(err)
      setError(err instanceof Error ? err.message : '确认失败')
    } finally {
      setConfirmingId('')
    }
  }

  async function handleRejectProposal() {
    if (!rejectTarget) return
    if (!rejectReason.trim()) {
      setError('请填写驳回原因')
      return
    }
    setRejectingId(rejectTarget.id)
    setError('')
    setSuccess('')
    try {
      await apiFetch(
        `/admin/outage-events/${rejectTarget.id}/proposals/${rejectTarget.latestProposalVersion}/reject`,
        {
          method: 'POST',
          body: JSON.stringify({ rejectReason: rejectReason.trim() }),
        },
      )
      setSuccess('故障提案已驳回')
      setRejectTarget(null)
      setRejectReason('')
      refreshMonitor()
    } catch (err) {
      clearRevokedAccess(err)
      setError(err instanceof Error ? err.message : '驳回失败')
    } finally {
      setRejectingId('')
    }
  }

  const selectedExam = exams.find((exam) => exam.id === examId)
  const participation = monitor?.participation
  const resultLocked = Boolean(monitor?.resultLocked ?? selectedExam?.resultLocked)
  const paused = (monitor?.runStatus ?? selectedExam?.runStatus) === 'paused'
  const cancelled = (monitor?.lifecycle ?? selectedExam?.lifecycle) === 'cancelled'
  const proposal = reviewing?.proposals?.find(item => item.version === reviewing.latestProposalVersion)?.proposal
  const phases = { detected: '等待技术恢复', awaitingConfirmation: '待复核', underReview: '系统复核中', resolved: '已补时恢复', closed: '已关闭' }
  const participationLabel = participation
    ? `应考 ${participation.assignedCount ?? 0} · 进行中 ${participation.inProgressCount ?? 0}`
    : null

  return (
    <div className="page">
      <header className="page-header">
        <h1>考试监控</h1>
        <p className="page-desc">{monitor && updated ? '更新于 ' + formatEnterpriseTime(updated, timeZone) : '查看考试进度、成绩与故障状态'}</p>
        <div className="page-actions">
          <button type="button" disabled={loading || !!confirmingId || cancelling} onClick={refreshMonitor}>
            刷新监控
          </button>
        </div>
      </header>

      <div className="monitor-select">
            <select aria-label="选择考试" value={examId} onChange={(e) => {
              setParams({ examId: e.target.value })
              setSuccess('')
              setPublicReason('')
              setInternalReason('')
              setOutages([])
              setCanManage(false)
              setError('')
            }} disabled={loading || cancelling || !!confirmingId}>
              <option value="" disabled>请选择考试</option>
              {exams.map((exam) => (
                <option key={exam.id} value={exam.id}>
                  {exam.resultLocked ? '【结果锁定】 ' : ''}
                  {exam.title}
                </option>
              ))}
            </select>
          {selectedExam && <Link to={'/scores?examId=' + encodeURIComponent(selectedExam.id)}>查看成绩 →</Link>}
      </div>
      {!monitor && !error && (loading || examId) && <p role="status" className="stub-note">正在获取监控数据…</p>}

      {error && <p className="form-error" role="alert">{error}</p>}
      {success && <p className="form-success" role="status">{success}</p>}
      {resultLocked && !cancelled && (
        <section className="card">
          <p className="locked-banner" role="alert">观察窗失守，本场结果已锁定。必须取消整场考试，随后人工新建。</p>
          <label className="field">员工可见说明<textarea value={publicReason} onChange={e => setPublicReason(e.target.value)} /></label>
          <label className="field">内部原因<textarea value={internalReason} onChange={e => setInternalReason(e.target.value)} /></label>
          <button className="btn-danger" type="button" disabled={cancelling} onClick={() => void cancelLocked()}>取消整场考试</button>
        </section>
      )}
      {resultLocked && cancelled && <p>已取消该场考试。<Link to="/exams/wizard">新建考试</Link></p>}

      {!loading && !error && !examId && <p className="stub-note">暂无已发布考试，请在考试列表中查看其他场次。</p>}
      {monitor && selectedExam && (
        <section className="card monitor-dense">
          <h2>监控概览</h2>
          <FiveDomainStatus
            lifecycle={monitor.lifecycle ?? selectedExam.lifecycle}
            runStatus={monitor.runStatus ?? selectedExam.runStatus}
            resultLocked={resultLocked}
            resultState={selectedExam.resultState}
            participationLabel={participationLabel}
            attemptCount={monitor.attemptCount}
          />

          <ExamStats data={monitor} />
          {paused && !cancelled && !resultLocked && (
            <p className="page-desc">{canManage
              ? '考试已暂停。技术恢复后，请在下方复核补时提案。'
              : '考试已暂停。请联系具备故障处置权限的管理员复核补时提案。'}</p>
          )}
        </section>
      )}

      {monitor && !cancelled && (
        <section className="card">
          <h2>异常作答 <small>共 {monitor.attentionAttempts?.length ?? 0} 条</small></h2>
          {!monitor.attentionAttempts?.length ? <p className="page-desc">暂无需要关注的交卷或评分异常。</p> : (
            <>
              <p className="page-desc">请核对以下作答，恢复后刷新监控。关注标记不改变原成绩和参与人数。</p>
              <table className="data-table">
                <thead><tr><th>员工 / 工号</th><th>次数</th><th>当前状态</th><th>异常原因</th><th>操作</th></tr></thead>
                <tbody>{monitor.attentionAttempts.map(row => (
                  <tr key={row.attemptId}>
                    <td>{row.displayName}<small className="sub-line">{row.employeeNo}</small></td>
                    <td>第 {row.attemptNumber} 次</td>
                    <td>{attemptStatusLabel({attemptStatus: row.attemptStatus, voided: false})}</td>
                    <td className="danger">{row.reason}</td>
                    <td><Link to={`/exams/${examId}/attempts/${row.attemptId}?from=monitor`}>查看作答</Link></td>
                  </tr>
                ))}</tbody>
              </table>
            </>
          )}
        </section>
      )}

      {monitor && canManage && <section className="card">
        <h2>本场故障事件</h2>
        {outages.length === 0 ? (
          <p className="stub-note">暂无故障事件</p>
        ) : (
          <table className="data-table">
            <thead>
              <tr>
                <th>事件 ID</th>
                <th>状态</th>
                <th>受影响考试</th>
                <th>来源</th>
                <th>提案</th>
                <th>创建时间</th>
                <th>操作</th>
              </tr>
            </thead>
            <tbody>
              {outages.map((event) => (
                <tr key={event.id}>
                  <td>{event.id}</td>
                  <td>{phases[event.phase]}</td>
                  <td>{event.affectedExamIds.join(', ') || '—'}</td>
                  <td>{event.source === 'auto' ? '自动检测' : '人工'}</td>
                  <td>
                    v{event.latestProposalVersion}
                    {event.source === 'auto' ? '（只读）' : ''}
                  </td>
                  <td>{formatEnterpriseTime(event.createdAt, timeZone)}</td>
                  <td>
                    {event.lockedExamIds.length > 0 && event.lockedExamIds.map(id =>
                      <Link key={id} to={'/monitor?examId=' + encodeURIComponent(id)}>先取消锁定场次 {id}</Link>
                    )}
                    {event.phase === 'awaitingConfirmation' && !event.lockedExamIds.length && !cancelled && (
                      <>
                        <button
                          type="button"
                          className="btn-text"
                          disabled={confirmingId === event.id}
                          onClick={() => void openReview(event)}
                        >
                          {confirmingId === event.id ? '确认中…' : '查看提案'}
                        </button>
                        <button
                          type="button"
                          className="btn-text"
                          disabled={rejectingId === event.id}
                          onClick={() => { setRejectTarget(event); setRejectReason(''); setError('') }}
                        >
                          驳回
                        </button>
                      </>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </section>}

      {reviewing && (
        <Dialog label="复核故障提案" onDismiss={() => setReviewing(null)} busy={!!confirmingId} error={error}>
            <h2>复核故障提案 v{reviewing.latestProposalVersion}</h2>
            <p>受影响场次 {reviewing.affectedExamIds.join('、')}</p>
            <p>影响开始 {formatEnterpriseTime(reviewing.candidateStartedAt, timeZone)}</p>
            <p>技术恢复 {formatEnterpriseTime(reviewing.openIntervalEnd, timeZone)}</p>
            <p>受影响作答 {proposal?.attemptIds?.length ?? 0} 次，提案生成时已暂停 {proposal?.estimatedSeconds ?? 0} 秒。</p>
            <p>系统按各场次与进行中作答的实际暂停时长补时，包括等待复核的时间。</p>
            <label className="field">复核意见（必填）<textarea value={note} onChange={e => setNote(e.target.value)} /></label>
            <div className="modal-actions">
              <button type="button" className="btn-secondary" disabled={!!confirmingId} onClick={() => setReviewing(null)}>返回</button>
              <button type="button" className="btn-primary" disabled={!!confirmingId || !note.trim()} onClick={() => void handleConfirmProposal(reviewing)}>确认提案</button>
            </div>
        </Dialog>
      )}

      {rejectTarget && (
        <Dialog label="驳回故障提案" onDismiss={() => setRejectTarget(null)} busy={!!rejectingId} error={error}>
            <h2>驳回故障提案</h2>
            <p className="page-desc">事件 {rejectTarget.id} · v{rejectTarget.latestProposalVersion}</p>
            <label className="field">
              驳回原因（必填）
              <textarea
                rows={3}
                value={rejectReason}
                onChange={(e) => setRejectReason(e.target.value)}
              />
            </label>
            <div className="modal-actions">
              <button
                type="button"
                className="btn-secondary"
                onClick={() => setRejectTarget(null)}
                disabled={Boolean(rejectingId)}
              >
                返回
              </button>
              <button
                type="button"
                className="btn-danger"
                onClick={() => void handleRejectProposal()}
                disabled={Boolean(rejectingId) || !rejectReason.trim()}
              >
                {rejectingId ? '驳回中…' : '确认驳回'}
              </button>
            </div>
        </Dialog>
      )}
    </div>
  )
}
