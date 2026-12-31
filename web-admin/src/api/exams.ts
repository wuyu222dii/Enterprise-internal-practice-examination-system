import { apiFetch } from './client'

export interface ExamSummary {
  id: string
  title: string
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

export function attemptStatusLabel(attempt: AdminAttempt) {
  return attempt.voided ? '已作废' : ATTEMPT_STATUS[attempt.attemptStatus] ?? attempt.attemptStatus
}
