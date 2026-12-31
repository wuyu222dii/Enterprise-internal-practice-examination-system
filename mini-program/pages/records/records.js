const { lifecycleLabel, examResultView } = require('../../utils/examLabels')
const { formatEnterpriseTime } = require('../../utils/formatTime')
const app = getApp()

Page({
  data: {
    tab: 'practice',
    practiceRecords: [],
    mockRecords: [],
    examRecords: [],
    examPage: 1,
    examHasMore: false,
    loading: false,
    error: '',
  },

  onLoad(options) {
    if (options.tab === 'exam') this.setData({ tab: 'exam' })
  },

  onShow() {
    if (!app.requireAccess()) {
      return
    }
    this.loadRecords()
  },

  onTabChange(e) {
    const tab = e.currentTarget.dataset.tab
    this.setData({ tab })
  },

  loadRecords() {
    this.setData({ loading: true, error: '', examRecords: [], examHasMore: false })
    Promise.all([
      this.fetchPracticeRecords(),
      this.fetchMockRecords(),
      this.fetchExamRecords(),
    ])
      .catch(() => {
        this.setData({ error: '加载失败' })
      })
      .finally(() => {
        this.setData({ loading: false })
      })
  },

  fetchPracticeRecords() {
    return new Promise((resolve, reject) => {
      wx.request({
        url: `${app.globalData.apiBase}/practice/records?page=1&pageSize=20`,
        header: app.authHeader(),
        success: (res) => {
          if (res.statusCode === 200 && res.data?.data) {
            this.setData({ practiceRecords: res.data.data.items || [] })
            resolve()
          } else {
            reject()
          }
        },
        fail: reject,
      })
    })
  },

  fetchMockRecords() {
    return new Promise((resolve, reject) => {
      wx.request({
        url: `${app.globalData.apiBase}/mock/records?page=1&pageSize=20`,
        header: app.authHeader(),
        success: (res) => {
          if (res.statusCode === 200 && res.data?.data) {
            this.setData({ mockRecords: res.data.data.items || [] })
            resolve()
          } else {
            reject()
          }
        },
        fail: reject,
      })
    })
  },

  onMoreExams() {
    if (this.data.loading || !this.data.examHasMore) return
    this.setData({ loading: true, error: '' })
    this.fetchExamRecords(this.data.examPage + 1)
      .catch(() => this.setData({ error: '加载失败，请重试' }))
      .finally(() => this.setData({ loading: false }))
  },

  fetchExamRecords(page = 1) {
    return new Promise((resolve, reject) => {
      wx.request({
        url: `${app.globalData.apiBase}/exams/records?page=${page}&pageSize=20`,
        header: app.authHeader(),
        success: (res) => {
          if (res.statusCode === 200 && res.data?.data) {
            const rows = (res.data.data.items || []).map((item) => ({
              attemptId: item.attemptId,
              examTitle: item.examTitle,
              attemptNumber: item.attemptNumber,
              lifecycleLabel: lifecycleLabel(item.lifecycle),
              fact: {
                inProgress: '作答进行中',
                submitting: '交卷处理中',
                completed: '已提交作答',
                voided: '该次作答已作废',
                terminated: '该次作答已终止',
              }[item.attemptStatus] || '暂无提交记录',
              submittedAtText: formatEnterpriseTime(item.submittedAt),
              opportunity: item.canStartNewAttempt && item.remainingAttempts > 0
                ? `可在电脑端再次考试，剩余 ${item.remainingAttempts} 次` : '',
              ...examResultView(item),
            }))
            const examRecords = page === 1 ? rows : this.data.examRecords.concat(rows)
            this.setData({ examRecords, examPage: page, examHasMore: examRecords.length < res.data.data.total })
            resolve()
          } else {
            reject()
          }
        },
        fail: reject,
      })
    })
  },

  onOpenPracticeReview(e) {
    const id = e.currentTarget.dataset.id
    const status = e.currentTarget.dataset.status
    if (!id || !['finished', 'abandoned'].includes(status)) return
    wx.navigateTo({ url: `/pages/review/review?kind=practice&id=${id}` })
  },

  onOpenMockReview(e) {
    const id = e.currentTarget.dataset.id
    const status = e.currentTarget.dataset.status
    if (!id) return
    if (status === 'completed' || status === 'terminated') {
      wx.navigateTo({ url: `/pages/review/review?kind=mock&id=${id}` })
    }
  },

  onOpenExamReview(e) {
    const id = e.currentTarget.dataset.id
    const canReview = e.currentTarget.dataset.review
    if (!id || String(canReview) !== '1') return
    wx.navigateTo({ url: `/pages/review/review?kind=exam&id=${id}` })
  },
})
