import { apiFetch } from './client'

const LIFECYCLE_LABEL: Record<string, string> = {
  draft: '草稿',
  notStarted: '未开始',
  openForAttempt: '开放作答',
  closing: '收尾中',
  ended: '已结束',
  cancelled: '已取消',
}

export function lifecycleLabel(value?: string | null) {
  if (!value) return '—'
  return LIFECYCLE_LABEL[value] ?? value
}

export interface ExamSummary {
  id: string
  title: string
  makeupOf?: string | null
  lifecycle: string
  runStatus: string
  resultLocked?: boolean
  resultState?: string | null
  reviewRequired?: boolean
  reviewReason?: string
}

export async function publishedExams(selectedId: string) {
  const { data } = await apiFetch<{ items: ExamSummary[] }>('/admin/exams?page=1&pageSize=50')
  const items = data.items.filter(exam => exam.lifecycle !== 'draft')
  // An exam opened from a later page must stay selected, even when it is outside the latest 50.
  if (selectedId && !items.some(exam => exam.id === selectedId)) {
    const { data: exam } = await apiFetch<ExamSummary>(`/admin/exams/${encodeURIComponent(selectedId)}`)
    if (exam.lifecycle !== 'draft') items.unshift(exam)
  }
  return items
}

export interface Assignee {
  employeeId: string
  employeeNo: string
  displayName: string
  departmentPath: string
}

export interface MakeupCandidate extends Assignee {
  status: string
  active: boolean
  passed: boolean
}

export interface Coverage {
  rootExamId: string
  assignedCount: number
  passedCount: number
  pendingCount: number
  canMakeup: boolean
  rounds: Pick<ExamSummary, 'id' | 'title' | 'lifecycle'>[]
  employees: MakeupCandidate[]
}

export async function copyExam(examId: string, employeeIds?: string[]) {
  const { data } = await apiFetch<{ id: string }>(`/admin/exams/${encodeURIComponent(examId)}/copy`, {
    method: 'POST',
    body: JSON.stringify(employeeIds ? { makeup: true, employeeIds } : { makeup: false }),
  })
  return data.id
}

export interface AdminAttempt {
  attemptId: string
  employeeId: string
  attemptNumber: number
  attemptStatus: string
  voided: boolean
  startedAt: string | null
  submittedAt?: string | null
  totalScore?: number | null
  maxScore?: number | null
  passed?: boolean | null
  employeeVisibleReason?: string | null
  internalReason?: string | null
}

const ATTEMPT_STATUS: Record<string, string> = {
  inProgress: '考试中',
  submitting: '交卷处理中',
  completed: '已交卷',
  cancelled: '已取消',
  voided: '已作废',
}

export function attemptStatusLabel(attempt: Pick<AdminAttempt, 'attemptStatus' | 'voided'>) {
  return attempt.voided ? '已作废' : ATTEMPT_STATUS[attempt.attemptStatus] ?? attempt.attemptStatus
}
