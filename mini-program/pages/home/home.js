const { request, practiceProgress, mockProgress } = require('../../utils/learning')
const { taskSummary, copyExam } = require('../../utils/examLabels')
const { ENTERPRISE_TIMEZONE } = require('../../utils/formatTime')
const app = getApp()

function priority(t) {
  if (t.lifecycle === 'cancelled') return 5
  if (t.activeAttemptId) return 0
  if (t.canStartNewAttempt) return 1
  if (t.lifecycle === 'notStarted') return 2
  if (t.lifecycle === 'closing' || t.resultLocked || t.runStatus === 'paused') return 3
  return 4
}

const sections = {
  exam: async () => {
    const tasks = await request('/exams/tasks')
    tasks.sort((a, b) => priority(a) - priority(b) || Date.parse(a.stopAttemptAt) - Date.parse(b.stopAttemptAt))
    return tasks.length && priority(tasks[0]) < 4 ? taskSummary(tasks[0]) : null
  },
  practice: async () => practiceProgress(await request('/practice/sessions/active')),
  mock: async () => mockProgress(await request('/mock/attempts/active')),
}

Page({
  data: {
    displayName: '', zone: ENTERPRISE_TIMEZONE,
    modes: [
      { mode: 'sequential', icon: 'mode-sequential', name: '顺序练习' },
      { mode: 'random', icon: 'mode-random', name: '随机练习' },
      { mode: 'targeted', icon: 'mode-topic', name: '专项练习' },
      { mode: 'wrong', icon: 'mode-wrong', name: '错题本' },
    ],
  },

  onShow() {
    if (!app.requireAccess()) return
    const session = app.globalData.session
    this.setData({ displayName: session.displayName || session.employeeNo || '员工' })
    for (const key of Object.keys(sections)) this.load(key)
  },

  async load(key) {
    const marker = {}
    this[key] = marker
    this.setData({ [key]: { loading: true } })
    try {
      const value = await sections[key]()
      if (this[key] === marker) this.setData({ [key]: value })
    } catch (err) {
      if (this[key] === marker) this.setData({ [key]: { error: err.message } })
    }
  },

  retry(e) { this.load(e.currentTarget.dataset.section) },

  onStartMode(e) {
    const mode = e.currentTarget.dataset.mode
    if (mode === 'wrong') return wx.navigateTo({ url: '/pages/wrong-book/wrong-book' })
    app.globalData.practiceMode = mode
    wx.switchTab({ url: '/pages/practice/practice', fail: () => { app.globalData.practiceMode = null } })
  },

  onCopyCode() { copyExam(this.data.exam?.examCode, '考试码') },
})
