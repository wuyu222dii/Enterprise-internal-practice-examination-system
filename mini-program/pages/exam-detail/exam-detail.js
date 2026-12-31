const { taskSummary, copyExam } = require('../../utils/examLabels')
const { formatEnterpriseTime, ENTERPRISE_TIMEZONE } = require('../../utils/formatTime')
const { request } = require('../../utils/learning')
const app = getApp()

Page({
  data: { zone: ENTERPRISE_TIMEZONE, examId: '', exam: null, loading: true, error: '' },

  onLoad(options) {
    const id = /^exm_[a-zA-Z0-9_-]+$/.test(options.id || '') ? options.id : ''
    this.setData({ examId: id })
    if (options.reminder && id) app.globalData.pendingExam = id
  },

  async onShow() {
    if (!app.requireAccess()) return
    if (!this.data.examId) return this.setData({ error: '未找到考试', loading: false })
    const load = this.currentLoad = {}
    this.setData({ loading: true, error: '', exam: null, reminders: [], reminderError: '' })
    try {
      const exam = await request('/exams/' + encodeURIComponent(this.data.examId))
      if (load !== this.currentLoad) return
      app.globalData.pendingExam = null
      if (exam.lifecycle === 'notStarted' || exam.canStartNewAttempt) this.loadReminders(load)
      this.setData({
        exam: { ...exam, ...taskSummary(exam) },
        openText: formatEnterpriseTime(exam.openStartAt, false),
        stopText: formatEnterpriseTime(exam.stopAttemptAt, false),
        loading: false,
      })
    } catch (err) {
      if (load === this.currentLoad) {
        app.globalData.pendingExam = null
        this.setData({ error: err.message, loading: false })
      }
    }
  },

  async loadReminders(load) {
    try {
      const data = await request('/reminders/' + this.data.examId)
      if (load === this.currentLoad) this.showOptions(data)
    } catch {
      if (load === this.currentLoad) this.setData({ reminderError: '微信提醒暂不可用，考试任务仍可正常查看。' })
    }
  },

  showOptions({ templateId, events, subscriptions }) {
    const reminders = events.map(event => {
      const state = subscriptions.find(row => row.event === event)?.state
      const status = { pending: '已订阅', sending: '发送中', sent: '已发送', simulated: '模拟发送成功' }[state]
      return { event, label: event === 'start' ? '开考前' : '停止开卷前',
        state: status || (state ? '请以任务页为准' : '') }
    })
    this.setData({ templateId, reminders, reminderError: '' })
  },

  onSubscribe(e) {
    const { templateId, examId, subscribing } = this.data
    const event = e.currentTarget.dataset.event
    if (subscribing || !templateId) return
    if (!wx.requestSubscribeMessage) {
      this.setData({ reminderError: '当前微信版本不支持订阅，请在任务页查看提醒。' })
      return
    }
    this.setData({ subscribing: true, reminderError: '' })
    wx.requestSubscribeMessage({
      tmplIds: [templateId],
      success: async res => {
        try {
          if (res[templateId] !== 'accept') {
            this.setData({ reminderError: '未订阅微信提醒，可在考试页查看任务。' })
            return
          }
          this.showOptions(await request('/reminders/' + examId, 'POST', { templateId, event, accepted: true }))
        } catch (err) {
          this.setData({ reminderError: err.message || '未能保存订阅，请刷新重试。' })
        } finally {
          this.setData({ subscribing: false })
        }
      },
      fail: () => this.setData({ subscribing: false, reminderError: '未能订阅，请在考试页查看安排。' }),
    })
  },

  onCopyCode() { copyExam(this.data.exam?.examCode, '考试码') },
  onCopyPortal() {
    if (!this.data.exam?.cancelled) copyExam(this.data.exam?.portalUrl, '电脑端地址')
  },
})
