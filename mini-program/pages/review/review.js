const { examResultView } = require('../../utils/examLabels')
const { request } = require('../../utils/learning')
const app = getApp()

function viewItem(item, index, { showAnswers, showExplanation, showScore }, showOwn = showAnswers) {
  const mark = !showAnswers || typeof item.isCorrect !== 'boolean' ? ''
    : !item.userAnswer?.length ? '未答' : item.isCorrect ? '正确' : '错误'
  return {
    itemId: item.itemId || item.questionVersionId || index + 1,
    order: item.order || index + 1,
    stem: item.stem,
    categoryName: item.categoryName || '', knowledgePointName: item.knowledgePointName || '',
    mark,
    options: showOwn ? (item.options || []).map(({ key, text }) => ({ key, text })) : [],
    points: showAnswers && item.score != null ? '分值 ' + item.score : '',
    earned: showAnswers && showScore && item.earnedScore != null ? '得分 ' + item.earnedScore : '',
    userAnswerText: showOwn ? (item.userAnswer || []).join('、') || '未作答' : '',
    standardAnswerText: !showAnswers ? '' : item.type === 'essay' && item.standardAnswer?.length > 1
      ? '（任一即可）\n' + item.standardAnswer.join('\n或　') : (item.standardAnswer || []).join('、'),
    explanation: showExplanation ? item.explanation || '' : '',
  }
}

function resultView(kind, data) {
  const rows = data.items || []
  if (kind === 'exam') {
    const { notice, summary, canReview } = examResultView(data)
    const items = canReview ? rows.map((item, index) => viewItem(item, index, data.visibility)) : []
    return { items, scoreText: summary, subtitle: notice || (items.length ? '共 ' + items.length + ' 题' : '逐题复盘暂不可用') }
  }
  if (kind === 'practice') {
    const items = rows.filter(item => item.userAnswer)
      .map((item, index) => viewItem(item, index, { showAnswers: true, showExplanation: true }))
    return { items, subtitle: (data.status === 'abandoned' ? '已主动结束 · ' : '') + '已提交 ' + items.length + ' 题' }
  }
  const abandoned = !!data.abandoned || data.status === 'terminated'
  const visibility = { showAnswers: !abandoned, showExplanation: !abandoned, showScore: !abandoned }
  const items = rows.map((item, index) => viewItem(item, index, visibility, true))
  if (abandoned) return { items, subtitle: '已放弃模拟，仅保留本人作答，不评分' }
  return {
    items,
    filters: ['全部', '错误', '未答', '正确'].map(label => ({
      label, count: label === '全部' ? items.length : items.filter(item => item.mark === label).length,
    })),
    scoreText: data.totalScore != null && data.maxScore != null ? data.totalScore + ' / ' + data.maxScore + ' 分' : '',
    subtitle: '共 ' + items.length + ' 题 · 不计入正式成绩',
  }
}

Page({
  data: {
    kind: '', id: '', title: '复盘', subtitle: '', scoreText: '',
    items: [], filters: [], filter: '全部', loading: true, error: '',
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
    this.setData({ items: [], filters: [], filter: '全部', subtitle: '', scoreText: '', loading: true, error: '' })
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

  onFilter(e) {
    this.setData({ filter: e.currentTarget.dataset.label })
  },

  onBack() {
    if (getCurrentPages().length > 1) return wx.navigateBack()
    wx.switchTab({ url: this.data.kind === 'exam' ? '/pages/exam-tasks/exam-tasks' : '/pages/practice/practice' })
  },
})
