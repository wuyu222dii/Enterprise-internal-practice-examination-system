const { request, choices, endPractice } = require('../../utils/learning')
const app = getApp()
const MODE_TITLE = { sequential: '顺序练习', random: '随机练习', targeted: '专项练习' }

Page({
  data: {
    banks: [],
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

  onLoad(options) {
    const mode = MODE_TITLE[options.mode] ? options.mode : 'targeted'
    this.setData({ mode, modeTitle: MODE_TITLE[mode] })
    wx.setNavigationBarTitle({ title: MODE_TITLE[mode] })
  },

  async onShow() {
    if (!app.requireAccess()) return
    this.setData({ loading: true, error: '' })
    try {
      const [banks, activeSession] = await Promise.all([request('/practice/banks'), request('/practice/sessions/active')])
      this.setData({ banks, activeSession: activeSession.id ? activeSession : null })
      const selected = banks.find((bank) => bank.id === this.data.selectedBankId) || banks[0]
      if (selected) await this.selectBank(selected)
    } catch (err) {
      this.setData({ error: err.message })
    } finally {
      this.setData({ loading: false })
    }
  },

  async selectBank(bank) {
    const targeted = this.data.mode === 'targeted'
    this.setData({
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
        if (this.data.selectedBankId === bank.id) {
          this.setData({ categories, categoryNames: ['请选择分类', ...categories.map((item) => item.name)] })
        }
      } catch (err) {
        this.setData({ error: err.message })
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
    if (!selectedBankId || this.data.starting || this.data.activeSession) return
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
