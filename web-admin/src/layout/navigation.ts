import { getStoredSession } from '../api/client'

export interface AdminIdentity {
  employeeId: string
  displayName: string
  employeeNo: string
  isAdmin: boolean
}

export const groups = [
  { label: '组织与员工', items: [
    { to: '/departments', label: '部门管理', icon: 'M8 3h8v5H8zM12 8v5M5 16v-3h14v3M2 16h6v5H2zM16 16h6v5h-6z' },
    { to: '/learning', label: '学习统计', icon: 'M2 5l5-1 5 2 5-2 5 1v14l-5-1-5 2-5-2-5 1zM12 6v14M5 14v-3m4 4V9m6 6v-4m4 3V8' },
    { to: '/employees', label: '员工管理', icon: 'M15 21v-2a6 5 0 0 0-12 0v2M13 7a4 4 0 1 1-8 0 4 4 0 1 1 8 0M17 4a4 4 0 0 1 0 7m0 4q4 0 4 6' },
  ] },
  { label: '题库', items: [
    { to: '/question-banks', label: '题库管理', icon: 'M3 5h4v15H3zM7 3h5v17H7zM13 6l4-1 4 14-4 1zM4 16h7' },
    { to: '/import', label: '题目导入', icon: 'M12 16V3m-5 5 5-5 5 5M4 13v7h16v-7' },
    { to: '/import/tasks', label: '导入任务', icon: 'M8 5H4v16h16V5h-4M8 3h8v4H8zM8 14l3 3 5-6' },
  ] },
  { label: '考试', items: [
    { to: '/exams', label: '考试管理', icon: 'M4 4h16v17H4zM8 2v4M16 2v4M4 9h16M8 14h4m-4 3h7' },
    { to: '/monitor', label: '考试监控', icon: 'M2 4h20v13H2zM5 11h3l2-4 3 7 2-4h4M12 17v4M8 21h8' },
    { to: '/scores', label: '成绩报表', icon: 'M3 3v18h18M8 17v-6m5 6V5m5 12V9' },
  ] },
  { label: '审计', items: [
    { to: '/audit', label: '审计日志', icon: 'M12 2 4 5v6q0 7 8 11 8-4 8-11V5zM8 12l3 3 5-6' },
  ] },
]

const destinations = groups.flatMap(group => group.items)
export function sectionFor(path: string) {
  if (/^\/exams\/[^/]+\/attempts\//.test(path)) return '/scores'
  return destinations.findLast(({ to }) => path === to || path.startsWith(to + '/'))?.to
}

// Remember only navigation entries, never a form, search term or employee identifier in the URL.
function lastSectionKey(session: AdminIdentity) {
  return 'exam_admin_section:' + session.employeeId
}

export function rememberSection(session: AdminIdentity | null, path: string) {
  const current = sectionFor(path)
  if (session?.isAdmin && session.employeeId && current) localStorage.setItem(lastSectionKey(session), current)
}

export function adminHome() {
  const session = getStoredSession<AdminIdentity>()
  const last = session?.isAdmin && session.employeeId && localStorage.getItem(lastSectionKey(session))
  return destinations.find(item => item.to === last)?.to ?? '/employees'
}
