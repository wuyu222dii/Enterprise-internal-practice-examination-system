const { examResultView } = require('../../utils/examLabels')
const app = getApp()

Page({
  data: {
    kind: '',
    id: '',
    title: '复盘',
    subtitle: '',
    scoreText: '',
    abandoned: false,
    items: [],
    loading: true,
    error: '',
  },

  onLoad(options) {
    if (!app.requireAccess()) {
      return
    }
    const kind = options.kind === 'mock' ? 'mock' : options.kind === 'exam' ? 'exam' : 'practice'
    const id = options.id || ''
    if (!id) {
      this.setData({ error: '缺少复盘 ID', loading: false })
      return
    }
    const titles = { mock: '模拟复盘', exam: '正式考试复盘', practice: '练习复盘' }
    this.setData({
      kind,
      id,
      title: titles[kind] || '复盘',
    })
    if (kind === 'mock') {
      this.loadMock()
    } else if (kind === 'practice') {
      this.loadPractice()
    }
  },

  onShow() {
    if (this.data.kind === 'exam' && app.requireAccess()) {
      this.setData({ items: [], subtitle: '', scoreText: '', loading: true, error: '' })
      this.loadExam()
    }
  },

  loadPractice() {
    wx.request({
      url: `${app.globalData.apiBase}/practice/sessions/${this.data.id}/review`,
      header: app.authHeader(),
      success: (res) => {
        if (res.statusCode === 200 && res.data?.data) {
          const data = res.data.data
          const items = (data.items || []).filter(item => item.userAnswer).map((item, index) => ({
            ...item,
            order: item.order || index + 1,
            userAnswerText: (item.userAnswer || []).join(', ') || '未作答',
            standardAnswerText: (item.standardAnswer || []).join(', '),
          }))
          this.setData({
            items,
            subtitle: (data.status === 'abandoned' ? '已主动结束 · ' : '') + '已提交 ' + items.length + ' 题',
          })
        } else {
          this.setData({ error: res.data?.error?.message || '加载复盘失败' })
        }
      },
      fail: () => this.setData({ error: '网络错误' }),
      complete: () => this.setData({ loading: false }),
    })
  },

  loadMock() {
    wx.request({
      url: `${app.globalData.apiBase}/mock/attempts/${this.data.id}/result`,
      header: app.authHeader(),
      success: (res) => {
        if (res.statusCode === 200 && res.data?.data) {
          const data = res.data.data
          if (data.abandoned) {
            this.setData({
              abandoned: true,
              subtitle: '本次模拟已放弃，不生成成绩',
              items: (data.items || []).map(item => ({
                ...item, userAnswerText: (item.userAnswer || []).join(', ') || '未作答',
              })),
            })
            return
          }
          const items = (data.items || []).map((item, index) => ({
            ...item,
            order: item.order || index + 1,
            userAnswerText: (item.userAnswer || []).join(', ') || '未作答',
            standardAnswerText: (item.standardAnswer || []).join(', '),
          }))
          const scoreText =
            data.totalScore != null && data.maxScore != null
              ? `得分 ${data.totalScore} / ${data.maxScore}`
              : ''
          this.setData({
            items,
            scoreText,
            subtitle: '共 ' + items.length + ' 题 · 正确 ' + data.correctCount + ' · 错误 ' + data.wrongCount + ' · 未答 ' + (items.length - data.correctCount - data.wrongCount),
          })
        } else {
          this.setData({ error: res.data?.error?.message || '加载复盘失败' })
        }
      },
      fail: () => this.setData({ error: '网络错误' }),
      complete: () => this.setData({ loading: false }),
    })
  },

  loadExam() {
    wx.request({
      url: `${app.globalData.apiBase}/attempts/${this.data.id}/result`,
      header: app.authHeader(),
      success: (res) => {
        if (res.statusCode === 200 && res.data?.data) {
          const data = res.data.data
          const { notice, summary, canReview } = examResultView(data)
          const visibility = data.visibility || {}
          const items = canReview
            ? (data.items || []).map((item, index) => ({
                itemId: item.itemId,
                order: item.order || index + 1,
                stem: item.stem,
                isCorrect: visibility.showAnswers ? item.isCorrect : null,
                userAnswerText: visibility.showAnswers ? (item.userAnswer || []).join(', ') || '未作答' : '',
                standardAnswerText: visibility.showAnswers ? (item.standardAnswer || []).join(', ') : '',
                explanation: visibility.showExplanation ? item.explanation : '',
              }))
            : []
          this.setData({
            items,
            scoreText: summary,
            subtitle: notice || (items.length ? `共 ${items.length} 题` : '逐题复盘暂不可用'),
          })
        } else {
          this.setData({ error: res.data?.error?.message || '加载复盘失败' })
        }
      },
      fail: () => this.setData({ error: '网络错误' }),
      complete: () => this.setData({ loading: false }),
    })
  },

  onBack() {
    if (this.data.kind === 'mock') {
      wx.navigateBack({ delta: 2 })
    } else if (this.data.kind === 'exam') {
      wx.navigateBack()
    } else {
      wx.switchTab({ url: '/pages/home/home' })
    }
  },
})
