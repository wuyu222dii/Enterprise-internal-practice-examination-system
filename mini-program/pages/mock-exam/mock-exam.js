const { request } = require('../../utils/learning')
const app = getApp()

Page({
  data: {
    attemptId: '', paper: null, currentIndex: 0, currentItem: null,
    selectedKeys: [], displayOptions: [], isEssay: false, essayText: '',
    remainingSeconds: 0, loading: true, submitting: false, submitted: false, error: '', saveStatus: '',
  },

  onLoad(options) {
    if (!app.requireAccess()) return
    if (!options.id) {
      this.setData({ error: '缺少模拟 ID', loading: false })
      return
    }
    this.setData({ attemptId: options.id })
    this.path = '/mock/attempts/' + options.id
    this.submitKey = app.newIdempotencyKey()
    this.answers = {}
    this.versions = {}
    this.pending = {}
    this.load()
  },

  onShow() {
    if (this.data.paper && !this.data.submitted) this.syncTiming()
  },

  onUnload() {
    this.disposed = true
    clearInterval(this.timer)
  },

  async load() {
    this.setData({ loading: true, error: '' })
    try {
      const detail = await request(this.path)
      if (detail.status !== 'in_progress') return this.review()
      this.clock(detail.timing)
      const paper = await request(this.path + '/paper')
      if (this.disposed) return
      for (const answer of detail.confirmedAnswers || []) {
        this.answers[answer.itemId] = answer.answer
        this.versions[answer.itemId] = answer.confirmedVersion
      }
      this.setData({ paper })
      this.showQuestion(0)
      this.tick()
      this.timer = setInterval(() => this.tick(), 1000)
    } catch (err) {
      this.setData({ error: err.message })
    } finally {
      this.setData({ loading: false })
    }
  },

  async syncTiming() {
    try {
      const detail = await request(this.path)
      if (detail.status !== 'in_progress') return this.review()
      this.clock(detail.timing)
      this.tick()
    } catch (err) {
      this.setData({ error: err.message })
    }
  },

  clock(timing) {
    this.deadline = Date.now() + Date.parse(timing.expiresAt) - Date.parse(timing.serverNow)
  },

  tick() {
    if (this.disposed || this.data.submitted) return
    const remainingSeconds = Math.max(0, Math.ceil((this.deadline - Date.now()) / 1000))
    this.setData({ remainingSeconds })
    if (!remainingSeconds && !this.data.submitting) {
      clearInterval(this.timer)
      this.syncExpiry()
    }
  },

  async syncExpiry() {
    // Only the server decides whether time is up. A device clock jump must never submit a live attempt.
    this.setData({ submitting: true })
    try {
      const detail = await request(this.path)
      if (detail.status !== 'in_progress') return this.review()
      this.clock(detail.timing)
      this.timer = setInterval(() => this.tick(), 1000)
    } catch (err) {
      this.setData({ error: '正在等待服务端确认交卷，请重试' })
    } finally {
      this.setData({ submitting: false })
    }
  },

  showQuestion(currentIndex) {
    const currentItem = this.data.paper?.items[currentIndex]
    if (!currentItem) return
    const id = currentItem.itemId
    const selectedKeys = this.answers[id] || []
    const displayOptions = (currentItem.options || []).map((opt) => {
      const key = opt.key || opt.label || opt.id
      return { ...opt, key, state: selectedKeys.includes(key) ? 'selected' : '' }
    })
    this.setData({
      currentItem, currentIndex, selectedKeys, displayOptions, isEssay: currentItem.type === 'essay',
      essayText: currentItem.type === 'essay' ? selectedKeys[0] || '' : '',
      saveStatus: this.pending[id]?.status || (this.versions[id] ? '已保存' : '未作答'),
    })
  },

  onPrev() { this.showQuestion(this.data.currentIndex - 1) },
  onNext() { this.showQuestion(this.data.currentIndex + 1) },

  onEssayInput(e) {
    const text = e.detail.value
    this.change(text.trim() ? [text] : [])
  },

  onSelectOption(e) {
    const key = e.currentTarget.dataset.key
    const keys = this.data.selectedKeys
    if (!key) return
    if (this.data.currentItem.type !== 'multipleChoice') return this.change([key])
    this.change(keys.includes(key) ? keys.filter(k => k !== key) : [...keys, key].sort())
  },

  change(answer) {
    if (this.data.submitting || this.data.submitted || Date.now() >= this.deadline) return
    const id = this.data.currentItem.itemId
    const answerVersion = (this.versions[id] || 0) + 1
    this.versions[id] = answerVersion
    this.answers[id] = answer
    this.pending[id] = { answer, answerVersion, status: '保存中' }
    this.showQuestion(this.data.currentIndex)
    this.persist(id)
  },

  persist(id) {
    const draft = this.pending[id]
    if (!draft || draft.request) return draft?.request
    draft.status = '保存中'
    if (this.data.currentItem.itemId === id) this.setData({ saveStatus: draft.status })
    draft.request = request(this.path + '/answers/' + id, 'PUT', {
      answer: draft.answer, answerVersion: draft.answerVersion,
    }).then((result) => {
      if (result.saveStatus !== 'saved' || result.confirmedVersion !== draft.answerVersion) throw new Error()
      if (this.pending[id] !== draft) return
      delete this.pending[id]
      if (this.data.currentItem.itemId === id) this.setData({ saveStatus: '已保存' })
    }).catch(async (err) => {
      if (this.pending[id] !== draft) return
      if (err.code === 'ANS_ATTEMPT_TERMINATED') return this.syncTiming()
      draft.status = '保存失败'
      if (err.code === 'ANS_VERSION_CONFLICT') {
        draft.status = '版本冲突'
        this.setData({ error: '其他页面已修改答案，请重新加载服务器记录后作答。' })
      }
      if (this.data.currentItem.itemId === id) this.setData({ saveStatus: draft.status })
    }).finally(() => { draft.request = null })
    return draft.request
  },

  onRetry() { this.persist(this.data.currentItem.itemId) },

  onReload() {
    wx.showModal({
      title: '重新加载',
      content: '将使用服务器已确认的答案，未保存的本地修改会丢失。确定继续吗？',
      success: ({ confirm }) => {
        if (confirm) wx.redirectTo({ url: '/pages/mock-exam/mock-exam?id=' + this.data.attemptId })
      },
    })
  },

  onSubmitExam() { this.confirm(false) },
  onAbandon() { this.confirm(true) },

  confirm(abandon) {
    if (this.data.submitting || this.data.submitted || !this.data.remainingSeconds) return
    wx.showModal({
      title: abandon ? '放弃模拟' : '交卷确认',
      content: abandon ? '已保存答案将保留，不评分。确定放弃吗？' : '提交后不可修改，确定交卷吗？',
      confirmText: abandon ? '确定放弃' : '确定交卷',
      success: ({ confirm }) => { if (confirm) this.finish(abandon) },
    })
  },

  async finish(abandon) {
    if (this.data.submitting || this.data.submitted) return
    this.setData({ submitting: true, error: '' })
    try {
      if (!abandon) {
        await Promise.all(Object.keys(this.pending).map(id => this.persist(id)))
        if (this.data.submitted) return
        const index = this.data.paper.items.findIndex(item => this.pending[item.itemId])
        if (index >= 0) {
          this.showQuestion(index)
          this.setData({ error: '第 ' + (index + 1) + ' 题尚未保存，请先处理。' })
          return
        }
      }
      await request(this.path + (abandon ? '/abandon' : '/submit'), 'POST', {}, abandon ? null : this.submitKey)
      this.review()
    } catch (err) {
      this.setData({ error: err.message })
    } finally {
      this.setData({ submitting: false })
    }
  },

  review() {
    if (this.disposed || this.data.submitted) return
    this.setData({ submitted: true })
    clearInterval(this.timer)
    wx.redirectTo({ url: '/pages/review/review?kind=mock&id=' + this.data.attemptId })
  },
})
