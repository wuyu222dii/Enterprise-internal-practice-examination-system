const { request, practiceProgress } = require('../../utils/learning')
const { formatEnterpriseTime } = require('../../utils/formatTime')
const app = getApp()

function accuracy({ answered, correct }) {
  return answered ? Math.round(correct * 1000 / answered) / 10 + '%' : '—'
}

function trend(daily, source, period) {
  const totals = { correct: 0, answered: 0, unanswered: 0 }
  const bars = daily.slice(-period).map(row => {
    const counts = row[source]
    totals.correct += counts.correct
    totals.answered += counts.answered
    totals.unanswered += counts.unanswered
    return { date: row.date.slice(5), ...counts, value: accuracy(counts) }
  })
  const last = bars.filter(day => day.answered).pop()
  return { source, period, bars, focus: last || null, totals, rate: accuracy(totals) }
}

Page({
  data: { loading: true, error: '', source: 'practice', period: 7, starting: false, report: null },

  onLoad(options) { this.reviewOnly = options.review === '1' },

  async onShow() {
    if (!app.requireAccess()) return
    const load = this.load = {}
    this.setData({ loading: true, error: '', report: null, active: null, starting: false })
    try {
      const [report, active] = await Promise.all([request('/practice/report'), request('/practice/sessions/active')])
      if (load !== this.load) return
      report.reviews = report.reviews.map(row => ({
        ...row, date: formatEnterpriseTime(row.dueAt, false), count: Math.min(50, row.dueCount),
      }))
      report.recommendations = report.recommendations.map((row, index) => ({
        ...row, index, rate: accuracy(row), sourceName: row.source === 'practice' ? '日常练习' : '模拟考试',
      }))
      report.scores = report.scores.map((score, index) => ({
        ...score, index, percent: score.max > 0 ? Math.round(100 * score.score / score.max) : 0,
      }))
      this.setData({
        loading: false, report, active: practiceProgress(active),
        ...trend(report.daily, this.data.source, this.data.period),
      }, () => {
        if (this.reviewOnly) wx.pageScrollTo({ selector: '#reviews', duration: 0 })
        this.reviewOnly = false
      })
    } catch (error) {
      if (load === this.load) this.setData({ loading: false, error: error.message })
    }
  },

  onHide() { this.load = null },
  onUnload() { this.load = null },

  onTrend(event) {
    const { source, period } = event.currentTarget.dataset
    this.setData(trend(this.data.report.daily, source || this.data.source, Number(period) || this.data.period))
  },

  onInspect(event) {
    this.setData({ focus: this.data.bars[event.currentTarget.dataset.index] })
  },

  async onStart(event) {
    if (this.data.starting || !app.requireAccess()) return
    const { mode, index } = event.currentTarget.dataset
    const { active, report } = this.data
    if (active) return wx.navigateTo({ url: '/pages/practice-session/practice-session?id=' + active.id })
    const item = mode === 'review' ? report.reviews[index] : report.recommendations[index]
    if (!item) return
    const payload = { mode, questionBankId: item.questionBankId }
    if (mode === 'targeted') {
      payload.questionCount = 10
      payload.scope = { categoryId: item.categoryId }
      if (item.knowledgePointId) payload.scope.knowledgePointId = item.knowledgePointId
    }
    this.setData({ starting: true })
    const load = this.load
    try {
      const session = await request('/practice/sessions', 'POST', payload)
      if (load === this.load) wx.navigateTo({ url: '/pages/practice-session/practice-session?id=' + session.id })
    } catch (err) {
      if (load !== this.load) return
      wx.showToast({ title: err.message, icon: 'none' })
      if (err.status === 409 || err.status === 422) await this.onShow()
    } finally {
      if (load === this.load) this.setData({ starting: false })
    }
  },
})
