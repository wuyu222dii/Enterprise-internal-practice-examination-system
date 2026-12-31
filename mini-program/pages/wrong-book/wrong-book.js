const { request, choices, endPractice } = require('../../utils/learning')
const app = getApp()

Page({
  data: {
    entries: [], banks: [], selected: null, history: false, loading: false, starting: false,
    error: '', page: 1, total: 0, activeSession: null, ...choices(0, true),
  },

  async onShow() {
    if (!app.requireAccess()) return
    this.setData({ loading: true, error: '' })
    try {
      const [banks, active] = await Promise.all([request('/practice/banks'), request('/practice/sessions/active')])
      const selected = banks.find((bank) => bank.id === this.data.selected?.id) || banks.find((bank) => bank.wrongBookCount) || banks[0]
      this.setData({ banks, selected: selected || null, activeSession: active.id ? active : null })
      await this.load(1)
    } catch (error) {
      this.setData({ error: error.message, loading: false })
    }
  },

  async load(page) {
    const { selected, history } = this.data
    const filter = !history && selected ? '&questionBankId=' + encodeURIComponent(selected.id) : ''
    this.setData({ loading: true, error: '' })
    try {
      const result = await request('/practice/wrong-book?pageSize=50&page=' + page + '&history=' + history + filter)
      this.setData({
        page,
        entries: page === 1 ? result.items : this.data.entries.concat(result.items),
        total: result.total,
        ...choices(history ? 0 : result.total, true),
      })
    } catch (error) {
      this.setData({ error: error.message })
    } finally {
      this.setData({ loading: false })
    }
  },

  onBankChange(e) {
    this.setData({ selected: this.data.banks[Number(e.detail.value)], entries: [] })
    this.load(1)
  },

  onToggleHistory() {
    this.setData({ history: !this.data.history, entries: [] })
    this.load(1)
  },

  onMore() { this.load(this.data.page + 1) },

  onCountChange(e) {
    const countIndex = Number(e.detail.value)
    this.setData({ countIndex, questionCount: this.data.counts[countIndex] })
  },

  onContinue() {
    wx.navigateTo({ url: '/pages/practice-session/practice-session?id=' + this.data.activeSession.id })
  },

  onEnd() { endPractice(this.data.activeSession.id, () => this.onShow()) },

  async onStart() {
    if (this.data.starting || !this.data.selected || !this.data.questionCount || this.data.activeSession) return
    this.setData({ starting: true, error: '' })
    try {
      const session = await request('/practice/sessions', 'POST', {
        questionBankId: this.data.selected.id, mode: 'wrongBook', questionCount: this.data.questionCount,
      })
      wx.navigateTo({ url: '/pages/practice-session/practice-session?id=' + session.id })
    } catch (err) {
      if (err.status === 409 || err.status === 422) await this.onShow()
      this.setData({ error: err.message })
    } finally {
      this.setData({ starting: false })
    }
  },
})
