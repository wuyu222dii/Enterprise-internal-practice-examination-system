const { lifecycleLabel, examResultView } = require('../../utils/examLabels')
const { formatEnterpriseTime, ENTERPRISE_TIMEZONE } = require('../../utils/formatTime')
const { request, practiceProgress } = require('../../utils/learning')
const app = getApp()

const tabs = [
  { id: 'practice', label: '练习' },
  { id: 'mock', label: '模拟' },
  { id: 'exam', label: '正式考试' },
]

function recordView(item, tab) {
  if (tab === 'exam') {
    const status = {
      inProgress: '作答中', submitting: '交卷处理中', completed: '已提交作答',
      voided: '已作废', terminated: '已终止',
    }
    return {
      id: item.attemptId,
      title: (item.examTitle || '正式考试') + ' · 第 ' + item.attemptNumber + ' 次',
      status: status[item.attemptStatus] || '暂无提交记录',
      meta: lifecycleLabel(item.lifecycle),
      time: item.submittedAt ? '提交于 ' + formatEnterpriseTime(item.submittedAt, false) : '',
      opportunity: item.canStartNewAttempt && item.remainingAttempts > 0
        ? '可在企业内网电脑再次考试，剩余 ' + item.remainingAttempts + ' 次' : '',
      ...examResultView(item),
    }
  }
  const practice = tab === 'practice'
  const status = {
    finished: '已完成', completed: '已交卷', abandoned: '已结束', terminated: '已放弃', in_progress: '进行中',
  }
  const active = item.status === 'in_progress'
  return {
    id: item.id,
    title: practice ? practiceProgress(item).label : '模拟考试',
    status: status[item.status] || '状态待更新',
    meta: practice ? '已完成 ' + item.currentIndex + ' / ' + item.questionCount + ' 题'
      : item.questionCount + ' 题 · 限时 ' + item.durationMinutes + ' 分钟',
    time: formatEnterpriseTime(practice ? item.createdAt : item.startedAt, false),
    canReview: (practice ? ['finished', 'abandoned'] : ['completed', 'terminated']).includes(item.status),
    active,
  }
}

Page({
  data: {
    tab: 'practice', tabs, zone: ENTERPRISE_TIMEZONE,
    records: [], page: 1, total: 0, hasMore: false, loading: true, error: '',
  },

  onLoad(options) {
    this.positions = {}
    if (tabs.some(tab => tab.id === options.tab)) this.setData({ tab: options.tab })
  },

  onShow() {
    if (app.requireAccess()) return this.loadRecords(this.data.tab)
  },

  onPageScroll(e) { this.scrollTop = e.scrollTop },

  savePosition() {
    if (!this.data.loading && !this.data.error) {
      this.positions[this.data.tab] = { page: this.data.page, top: this.scrollTop || 0 }
    }
  },

  onHide() {
    this.savePosition()
    this.currentRequest = null
    this.setData({ records: [], total: 0, hasMore: false, loading: true })
  },

  onUnload() { this.currentRequest = null },

  onTabChange(e) {
    const tab = e.currentTarget.dataset.tab
    if (tab === this.data.tab) return
    this.savePosition()
    return this.loadRecords(tab)
  },

  onMore() {
    if (this.data.hasMore && !this.data.loading) return this.loadRecords(this.data.tab, this.data.page + 1)
  },

  onPrev() {
    if (this.data.page > 1 && !this.data.loading) return this.loadRecords(this.data.tab, this.data.page - 1)
  },

  onRetry() { return this.loadRecords(this.data.tab) },

  async loadRecords(tab, nextPage) {
    const position = this.positions[tab]
    const page = nextPage || position?.page || 1
    const top = nextPage ? 0 : position?.top || 0
    this.positions[tab] = { page, top }
    const marker = this.currentRequest = {}
    this.setData({ tab, page, records: [], loading: true, error: '', total: 0, hasMore: false })
    try {
      const result = await request('/' + (tab === 'exam' ? 'exams' : tab) + '/records?page=' + page + '&pageSize=20')
      if (marker !== this.currentRequest) return
      if (page > 1 && !result.items.length) {
        return this.loadRecords(tab, Math.max(1, Math.min(page - 1, Math.ceil(result.total / 20))))
      }
      const records = result.items.map(item => recordView(item, tab))
      this.setData({ records, total: result.total, loading: false, hasMore: page * 20 < result.total }, () => {
        if (marker !== this.currentRequest) return
        this.scrollTop = top
        wx.pageScrollTo({ scrollTop: top, duration: 0 })
      })
    } catch (error) {
      if (marker === this.currentRequest) this.setData({ error: error.message, loading: false })
    }
  },

  onOpenReview(e) {
    const item = this.data.records.find(row => row.id === e.currentTarget.dataset.id)
    if (!item?.id) return
    if (item.active) {
      const page = this.data.tab === 'practice' ? 'practice-session' : 'mock-exam'
      wx.navigateTo({ url: '/pages/' + page + '/' + page + '?id=' + item.id })
    } else if (item.canReview) {
      wx.navigateTo({ url: '/pages/review/review?kind=' + this.data.tab + '&id=' + item.id })
    }
  },
})
