const { request, choices, mockProgress } = require('../../utils/learning')
const app = getApp()

Page({
  data: {
    banks: [],
    activeAttempt: null,
    selectedBankId: '',
    selectedBankName: '',
    ...choices(0),
    durationMinutes: 30,
    loading: false,
    starting: false,
    error: '',
  },

  onShow() {
    if (!app.requireAccess()) {
      return
    }
    this.loadData()
  },

  async loadData() {
    const load = this.currentLoad = (this.currentLoad || 0) + 1
    this.setData({ loading: true, error: '', failed: false, activeAttempt: null, banks: [] })
    try {
      const activeAttempt = mockProgress(await request('/mock/attempts/active'))
      if (load !== this.currentLoad) return
      if (activeAttempt) return this.setData({ activeAttempt })
      const banks = await request('/mock/banks')
      if (load !== this.currentLoad) return
      this.setData({ banks })
      if (banks.length) this.chooseBank(banks.find(b => b.id === this.data.selectedBankId) || banks[0])
    } catch (error) {
      if (load === this.currentLoad) this.setData({ error: error.message, failed: true })
    } finally {
      if (load === this.currentLoad) this.setData({ loading: false })
    }
  },

  chooseBank(bank) {
    this.setData({ selectedBankId: bank.id, selectedBankName: bank.name,
      bankIndex: this.data.banks.findIndex(item => item.id === bank.id), ...choices(bank.availableCount) })
  },

  onBankChange(e) {
    this.chooseBank(this.data.banks[Number(e.detail.value)])
  },

  onCountChange(e) {
    const countIndex = Number(e.detail.value)
    this.setData({ countIndex, questionCount: this.data.counts[countIndex] })
  },

  onDurationChange(e) {
    this.setData({ durationMinutes: e.detail.value, error: '' })
  },

  onContinue() {
    const { activeAttempt } = this.data
    if (activeAttempt?.id) {
      wx.redirectTo({
        url: `/pages/mock-exam/mock-exam?id=${activeAttempt.id}`,
      })
    }
  },

  onStart() {
    const { selectedBankId, questionCount } = this.data
    const durationMinutes = Number(this.data.durationMinutes)
    if (this.data.starting || this.data.loading || this.data.activeAttempt || !questionCount) return
    if (!Number.isInteger(durationMinutes) || durationMinutes < 10 || durationMinutes > 180) {
      this.setData({ error: '时长须为 10 至 180 分钟的整数' })
      return
    }
    if (!selectedBankId) {
      this.setData({ error: '请选择题库' })
      return
    }
    const signature = JSON.stringify([selectedBankId, questionCount, durationMinutes])
    if (signature !== this.signature) {
      this.signature = signature
      this.createKey = app.newIdempotencyKey()
    }
    this.setData({ starting: true, error: '' })
    app.request({
      url: `${app.globalData.apiBase}/mock/attempts`,
      method: 'POST',
      header: {
        'Content-Type': 'application/json',
        'Idempotency-Key': this.createKey,
      },
      data: {
        questionBankId: selectedBankId,
        questionCount,
        durationMinutes,
      },
      success: (res) => {
        if ((res.statusCode === 201 || res.statusCode === 200) && res.data?.data?.attemptId) {
          this.setData({ activeAttempt: { id: res.data.data.attemptId, questionCount, durationMinutes } })
          wx.redirectTo({
            url: `/pages/mock-exam/mock-exam?id=${res.data.data.attemptId}`,
          })
        } else if (res.statusCode === 409) {
          this.setData({ error: '已有进行中的模拟，请先继续或放弃' })
          this.loadData()
        } else {
          this.setData({ error: res.data?.error?.message || '开始模拟失败' })
        }
      },
      fail: () => {
        this.setData({ error: '网络错误' })
      },
      complete: () => {
        this.setData({ starting: false })
      },
    })
  },
})
