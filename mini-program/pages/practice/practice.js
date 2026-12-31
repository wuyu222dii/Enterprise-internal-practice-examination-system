const { request, choices, endPractice, mockProgress, practiceProgress } = require('../../utils/learning')
const app = getApp()
const MODE_TITLE = { sequential: '顺序练习', random: '随机练习', targeted: '专项练习' }

Page({
  taxonomyId: 0,
  data: {
    banks: [],
    mode: 'sequential',
    modes: Object.entries(MODE_TITLE).map(([value, label]) => ({ value, label })),
    activeSession: null,
    selectedBankId: '',
    selectedBankName: '',
    categories: [],
    selectedCategoryIndex: 0,
    selectedKpIndex: 0,
    loading: false,
    starting: false,
    error: '',
    ...choices(0),
  },

  async onShow() {
    if (!app.requireAccess()) return
    ++this.taxonomyId
    const selectedMode = app.globalData.practiceMode
    app.globalData.practiceMode = null
    const load = this.loadingId = (this.loadingId || 0) + 1
    this.setData({
      mode: MODE_TITLE[selectedMode] ? selectedMode : this.data.mode,
      loading: true, error: '', failed: false, activeSession: null, activeMock: null, mockFailed: false,
    })
    this.loadMock(load)
    try {
      const session = practiceProgress(await request('/practice/sessions/active'))
      if (load !== this.loadingId) return
      if (session) return this.setData({ activeSession: session })
      const banks = await request('/practice/banks')
      if (load !== this.loadingId) return
      this.setData({ banks })
      const selected = banks.find(bank => bank.id === this.data.selectedBankId) || banks[0]
      if (selected) await this.selectBank(selected)
    } catch (err) {
      if (load === this.loadingId) this.setData({ error: err.message, failed: true })
    } finally {
      if (load === this.loadingId) this.setData({ loading: false })
    }
  },

  async loadMock(load) {
    try {
      const activeMock = mockProgress(await request('/mock/attempts/active'))
      if (load === this.loadingId) this.setData({ activeMock })
    } catch {
      if (load === this.loadingId) this.setData({ mockFailed: true })
    }
  },

  onMode(e) {
    const mode = e.currentTarget.dataset.mode
    if (mode === this.data.mode) return
    this.setData({ mode })
    this.selectBank(this.data.banks[this.data.bankIndex])
  },

  async selectBank(bank) {
    const lookup = ++this.taxonomyId
    const targeted = this.data.mode === 'targeted'
    this.setData({
      bankIndex: this.data.banks.findIndex(item => item.id === bank.id),
      selectedBankId: bank.id,
      selectedBankName: bank.name,
      roundCompleted: !!bank.roundCompleted,
      ...choices(targeted ? 0 : bank.availableCount),
      categories: [],
      categoryNames: ['请选择分类'],
      selectedCategoryIndex: 0,
      selectedCategoryName: '请选择分类',
      knowledgePoints: [],
      kpNames: ['全部知识点'],
      selectedKpIndex: 0,
      selectedKpName: '全部知识点',
      error: '',
    })
    if (targeted) {
      try {
        const categories = await request('/practice/banks/' + bank.id + '/taxonomy')
        if (lookup === this.taxonomyId) {
          this.setData({ categories, categoryNames: ['请选择分类', ...categories.map((item) => item.name)] })
        }
      } catch (err) {
        if (lookup === this.taxonomyId) this.setData({ error: err.message })
      }
    }
  },

  onBankChange(e) {
    const bank = this.data.banks[Number(e.detail.value)]
    if (bank) this.selectBank(bank)
  },

  onCategoryChange(e) {
    const index = Number(e.detail.value)
    const category = this.data.categories[index - 1]
    const knowledgePoints = category?.knowledgePoints || []
    this.setData({
      selectedCategoryIndex: index,
      selectedCategoryName: this.data.categoryNames[index],
      knowledgePoints,
      kpNames: ['全部知识点', ...knowledgePoints.map((point) => point.name)],
      selectedKpIndex: 0,
      selectedKpName: '全部知识点',
      ...choices(category?.availableCount || 0),
    })
  },

  onKpChange(e) {
    const index = Number(e.detail.value)
    const scope = this.data.knowledgePoints[index - 1] || this.data.categories[this.data.selectedCategoryIndex - 1]
    this.setData({ selectedKpIndex: index, selectedKpName: this.data.kpNames[index], ...choices(scope?.availableCount || 0) })
  },

  onCountChange(e) {
    const countIndex = Number(e.detail.value)
    this.setData({ countIndex, questionCount: this.data.counts[countIndex] })
  },

  onContinue() {
    wx.navigateTo({ url: '/pages/practice-session/practice-session?id=' + this.data.activeSession.id })
  },

  onEnd() {
    endPractice(this.data.activeSession.id, () => this.onShow())
  },

  onStart() {
    if (this.data.mode === 'sequential' && this.data.roundCompleted) {
      wx.showModal({
        title: '本轮已完成',
        content: '确认从本题库第一道可用题重新开始吗？',
        success: ({ confirm }) => { if (confirm) this.start(true) },
      })
    } else {
      this.start(false)
    }
  },

  async start(restartRound) {
    const { selectedBankId, questionCount, mode, selectedCategoryIndex, selectedKpIndex, categories, knowledgePoints } = this.data
    if (!selectedBankId || this.data.starting || this.data.activeSession || this.data.loading || !this.data.availableCount) return
    if (mode !== 'sequential' && !questionCount) return
    if (mode === 'targeted' && !categories[selectedCategoryIndex - 1]) return
    const payload = { questionBankId: selectedBankId, mode }
    if (mode === 'sequential') payload.restartRound = restartRound
    else payload.questionCount = questionCount
    if (mode === 'targeted') {
      payload.scope = { categoryId: categories[selectedCategoryIndex - 1]?.id }
      if (selectedKpIndex) payload.scope.knowledgePointId = knowledgePoints[selectedKpIndex - 1].id
    }
    this.setData({ starting: true, error: '' })
    try {
      const session = await request('/practice/sessions', 'POST', payload)
      wx.navigateTo({ url: '/pages/practice-session/practice-session?id=' + session.id })
    } catch (err) {
      if (err.status === 409 || err.status === 422) await this.onShow()
      this.setData({ error: err.message })
    } finally {
      this.setData({ starting: false })
    }
  },
})
