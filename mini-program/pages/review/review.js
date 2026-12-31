const { examResultView } = require('../../utils/examLabels')
const { request } = require('../../utils/learning')
const app = getApp()

function viewItem(item, index, allowAnswers, allowExplanation, showOwn) {
  return {
    itemId: item.itemId || item.questionVersionId || index + 1,
    order: item.order || index + 1,
    stem: item.stem,
    categoryName: item.categoryName || '', knowledgePointName: item.knowledgePointName || '',
    isCorrect: allowAnswers && typeof item.isCorrect === 'boolean' ? item.isCorrect : null,
    userAnswerText: showOwn ? (item.userAnswer || []).join('、') || '未作答' : '',
    standardAnswerText: !allowAnswers ? '' : item.type === 'essay' && item.standardAnswer?.length > 1
      ? '（任一即可）\n' + item.standardAnswer.join('\n或　') : (item.standardAnswer || []).join('、'),
    explanation: allowExplanation ? item.explanation || '' : '',
  }
}

function resultView(kind, data) {
  const rows = data.items || []
  if (kind === 'exam') {
    const { notice, summary, canReview } = examResultView(data)
    const items = canReview ? rows.map((item, index) => {
      const { showAnswers, showExplanation } = data.visibility
      return viewItem(item, index, showAnswers, showExplanation, showAnswers)
    }) : []
    return { items, scoreText: summary, subtitle: notice || (items.length ? '共 ' + items.length + ' 题' : '逐题复盘暂不可用') }
  }
  if (kind === 'practice') {
    const items = rows.filter(item => item.userAnswer).map((item, index) => viewItem(item, index, true, true, true))
    return { items, subtitle: (data.status === 'abandoned' ? '已主动结束 · ' : '') + '已提交 ' + items.length + ' 题' }
  }
  const abandoned = !!data.abandoned
  const items = rows.map((item, index) => viewItem(item, index, !abandoned, !abandoned, true))
  if (abandoned) return { items, abandoned, subtitle: '已放弃模拟，仅保留本人作答，不评分' }
  const missed = items.length - data.correctCount - data.wrongCount
  return {
    items,
    scoreText: data.totalScore != null && data.maxScore != null ? data.totalScore + ' / ' + data.maxScore + ' 分' : '',
    subtitle: '共 ' + items.length + ' 题 · 正确 ' + data.correctCount + ' · 错误 ' + data.wrongCount + ' · 未答 ' + missed,
  }
}

Page({
  data: {
    kind: '', id: '', title: '复盘', subtitle: '', scoreText: '',
    abandoned: false, items: [], loading: true, error: '',
  },

  onLoad(options) {
    const titles = { mock: '模拟复盘', exam: '正式考试复盘', practice: '练习复盘' }
    const kind = options.kind === 'mock' || options.kind === 'exam' ? options.kind : 'practice'
    this.setData({ kind, id: options.id || '', title: titles[kind] })
  },

  async onShow() {
    if (!app.requireAccess()) return
    const { id, kind } = this.data
    if (!id) return this.setData({ error: '未找到记录', loading: false })
    const marker = this.currentRequest = {}
    this.setData({ items: [], subtitle: '', scoreText: '', loading: true, error: '' })
    const key = encodeURIComponent(id)
    const path = kind === 'mock' ? '/mock/attempts/' + key + '/result'
      : kind === 'practice' ? '/practice/sessions/' + key + '/review' : '/attempts/' + key + '/result'
    try {
      const result = await request(path)
      if (marker === this.currentRequest) this.setData({ ...resultView(kind, result), loading: false })
    } catch (error) {
      if (marker === this.currentRequest) this.setData({ error: error.message, loading: false })
    }
  },

  onHide() {
    this.currentRequest = null
    if (this.data.kind === 'exam') this.setData({ items: [], subtitle: '', scoreText: '', loading: true, error: '' })
  },

  onUnload() { this.currentRequest = null },

  onBack() {
    if (getCurrentPages().length > 1) return wx.navigateBack()
    wx.switchTab({ url: this.data.kind === 'exam' ? '/pages/exam-tasks/exam-tasks' : '/pages/practice/practice' })
  },
})
