const { taskSummary, copyExam } = require('../../utils/examLabels')
const { formatEnterpriseTime, ENTERPRISE_TIMEZONE } = require('../../utils/formatTime')
const { request } = require('../../utils/learning')
const app = getApp()

Page({
  data: { zone: ENTERPRISE_TIMEZONE, examId: '', exam: null, loading: true, error: '' },

  onLoad(options) {
    this.setData({ examId: options.id || '' })
  },

  async onShow() {
    if (!app.requireAccess()) return
    if (!this.data.examId) return this.setData({ error: '未找到考试', loading: false })
    const load = this.currentLoad = {}
    this.setData({ loading: true, error: '', exam: null })
    try {
      const exam = await request('/exams/' + encodeURIComponent(this.data.examId))
      if (load !== this.currentLoad) return
      this.setData({
        exam: { ...exam, ...taskSummary(exam) },
        openText: formatEnterpriseTime(exam.openStartAt, false),
        stopText: formatEnterpriseTime(exam.stopAttemptAt, false),
        loading: false,
      })
    } catch (err) {
      if (load === this.currentLoad) this.setData({ loading: false, error: err.message })
    }
  },

  onCopyCode() { copyExam(this.data.exam?.examCode, '考试码') },
  onCopyPortal() {
    if (!this.data.exam?.cancelled) copyExam(this.data.exam?.portalUrl, '电脑端地址')
  },
})
