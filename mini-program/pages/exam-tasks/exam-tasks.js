const { request } = require('../../utils/learning')
const { taskSummary, copyExam } = require('../../utils/examLabels')
const { ENTERPRISE_TIMEZONE } = require('../../utils/formatTime')
const app = getApp()

Page({
  data: { tasks: [], zone: ENTERPRISE_TIMEZONE, loading: true, error: '' },

  async onShow() {
    if (!app.requireAccess()) return
    const load = this.currentLoad = {}
    this.setData({ loading: true, error: '', tasks: [] })
    try {
      const tasks = await request('/exams/tasks')
      if (this.currentLoad === load) this.setData({ tasks: tasks.map(taskSummary), loading: false })
    } catch (err) {
      if (this.currentLoad === load) this.setData({ error: err.message, loading: false })
    }
  },

  onTaskTap(e) {
    const id = e.currentTarget.dataset.id
    if (id) wx.navigateTo({ url: '/pages/exam-detail/exam-detail?id=' + id })
  },

  onCopyCode(e) {
    const task = this.data.tasks.find(t => t.id === e.currentTarget.dataset.id)
    copyExam(task?.examCode, '考试码')
  },
})
