const { request, choices, endPractice } = require('../../utils/learning')
const { formatEnterpriseTime, ENTERPRISE_TIMEZONE } = require('../../utils/formatTime')
const app = getApp()

function pointChoices(category) {
  return [{ name: '全部知识点' }, ...(category?.knowledgePoints || [])]
}

Page({
  data: {
    zone: ENTERPRISE_TIMEZONE, entries: [], banks: [], selected: null, history: false, loading: false, starting: false,
    categories: [], categoryIndex: 0, points: [], pointIndex: 0,
    error: '', page: 1, total: 0, activeSession: null, ...choices(0, true),
  },

  async onShow() {
    if (!app.requireAccess()) return
    const marker = this.sequence = {}
    this.setData({ loading: true, error: '', activeSession: null, entries: [], total: 0, ...choices(0) })
    try {
      const [allBanks, active] = await Promise.all([request('/practice/banks'), request('/practice/sessions/active')])
      if (marker !== this.sequence) return
      const banks = allBanks.filter(bank => bank.wrongBookCount > 0)
      const selected = banks.find((bank) => bank.id === this.data.selected?.id) || banks[0]
      this.setData({ banks, bankIndex: banks.indexOf(selected), selected: selected || null, activeSession: active.id ? { id: active.id } : null })
      await this.load(1, true)
    } catch (error) {
      if (marker === this.sequence) this.setData({ error: error.message, loading: false })
    }
  },

  scope() {
    const { categories, categoryIndex, points, pointIndex } = this.data
    const scope = {}
    if (categoryIndex) scope.categoryId = categories[categoryIndex].id
    if (pointIndex) scope.knowledgePointId = points[pointIndex].id
    return scope
  },

  async load(page, refresh = false) {
    const marker = this.sequence = {}
    const { selected, history } = this.data
    if (!selected && !history) return this.setData({ loading: false, total: 0, entries: [], ...choices(0) })
    this.setData({ loading: true, error: '', ...(page === 1 ? { entries: [], total: 0, ...choices(0) } : {}) })
    try {
      let filter = ''
      if (!history) {
        const bank = encodeURIComponent(selected.id)
        if (refresh) {
          const scope = this.scope()
          const taxonomy = await request('/practice/banks/' + bank + '/taxonomy?wrongBook=true')
          if (marker !== this.sequence) return
          const categories = [{ name: '全部分类' }, ...taxonomy]
          const categoryIndex = Math.max(0, categories.findIndex(item => item.id === scope.categoryId))
          const points = pointChoices(categories[categoryIndex])
          const pointIndex = Math.max(0, points.findIndex(item => item.id === scope.knowledgePointId))
          this.setData({ categories, categoryIndex, points, pointIndex })
        }
        filter = '&questionBankId=' + bank
        for (const [key, value] of Object.entries(this.scope())) filter += '&' + key + '=' + encodeURIComponent(value)
      }
      const result = await request('/practice/wrong-book?pageSize=50&page=' + page + '&history=' + history + filter)
      if (marker !== this.sequence) return
      const rows = result.items.map(item => ({ ...item, time: formatEnterpriseTime(item.lastWrongAt, false) }))
      this.setData({
        page,
        entries: page === 1 ? rows : this.data.entries.concat(rows),
        total: result.total,
        ...(page === 1 || result.total !== this.data.total ? choices(history ? 0 : result.total, true) : {}),
      })
    } catch (error) {
      if (marker === this.sequence) this.setData({ error: error.message })
    } finally {
      if (marker === this.sequence) this.setData({ loading: false })
    }
  },

  onBankChange(e) {
    const bankIndex = Number(e.detail.value)
    this.setData({ selected: this.data.banks[bankIndex], bankIndex, categories: [], categoryIndex: 0, points: [], pointIndex: 0 })
    return this.load(1, true)
  },

  onCategoryChange(e) {
    const categoryIndex = Number(e.detail.value)
    this.setData({ categoryIndex, points: pointChoices(this.data.categories[categoryIndex]), pointIndex: 0 })
    return this.load(1)
  },

  onPointChange(e) {
    this.setData({ pointIndex: Number(e.detail.value) })
    return this.load(1)
  },

  onToggleHistory(e) {
    const history = e.currentTarget.dataset.tab === 'history'
    if (history === this.data.history) return
    this.setData({ history })
    return this.load(1, true)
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
    if (this.data.starting || this.data.loading || this.data.history || !this.data.selected || !this.data.questionCount || this.data.activeSession) return
    this.setData({ starting: true, error: '' })
    try {
      const session = await request('/practice/sessions', 'POST', {
        questionBankId: this.data.selected.id, mode: 'wrongBook', scope: this.scope(), questionCount: this.data.questionCount,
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
