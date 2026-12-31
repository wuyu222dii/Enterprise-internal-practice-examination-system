const { request } = require('../../utils/learning')
const app = getApp()

Page({
  data: {
    cardOpen: false, cells: [], pendingCount: 0, unanswered: 0, time: '',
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
    this.path = '/mock/attempts/' + encodeURIComponent(options.id)
    this.submitKey = app.newIdempotencyKey()
    this.answers = {}
    this.versions = {}
    this.pending = {}
    return this.load()
  },

  onShow() {
    if (this.data.paper && !this.data.submitted) return this.syncTiming()
  },

  onUnload() {
    this.disposed = true
    clearInterval(this.timer)
  },

  async load() {
    if (this.loadingPaper) return
    this.loadingPaper = true
    this.setData({ loading: true, error: '' })
    try {
      const detail = await request(this.path)
      if (detail.status !== 'in_progress') return this.review()
      this.clock(detail.timing)
      const paper = await request(this.path + '/paper')
      if (this.disposed) return
      this.mergeAnswers(detail.confirmedAnswers)
      this.setData({ paper })
      this.showQuestion(0)
      this.timer = setInterval(() => this.tick(), 1000)
      this.tick()
    } catch (err) {
      this.setData({ error: err.message })
    } finally {
      this.loadingPaper = false
      if (!this.disposed) this.setData({ loading: false })
    }
  },

  mergeAnswers(rows = []) {
    for (const { itemId, confirmedVersion, answer } of rows) {
      if (confirmedVersion < (this.versions[itemId] || 0)) continue
      const draft = this.pending[itemId]
      if (draft && (!draft.answerVersion || confirmedVersion < draft.answerVersion)) continue
      this.versions[itemId] = confirmedVersion
      if (draft && JSON.stringify(draft.answer) !== JSON.stringify(answer)) {
        // Replace the draft object so a late write response cannot clear this conflict.
        this.pending[itemId] = { answer: draft.answer, answerVersion: draft.answerVersion, status: '版本冲突' }
        continue
      }
      delete this.pending[itemId]
      this.answers[itemId] = answer
    }
  },

  async syncTiming() {
    const sync = this.currentSync = {}
    this.setData({ syncing: true, syncFailed: false })
    try {
      const detail = await request(this.path)
      if (this.disposed || this.data.submitted || sync !== this.currentSync) return
      if (detail.status !== 'in_progress') return this.review()
      this.clock(detail.timing)
      this.mergeAnswers(detail.confirmedAnswers)
      this.showQuestion(this.data.currentIndex, this.data.cardOpen)
      clearInterval(this.timer)
      this.timer = setInterval(() => this.tick(), 1000)
      this.tick()
    } catch {
      if (!this.disposed && sync === this.currentSync) this.setData({ syncFailed: true })
    } finally {
      if (!this.disposed && sync === this.currentSync) this.setData({ syncing: false })
    }
  },

  clock(timing) {
    this.deadline = Date.now() + Date.parse(timing.expiresAt) - Date.parse(timing.serverNow)
  },

  tick() {
    if (this.disposed || this.data.submitted) return
    const remainingSeconds = Math.max(0, Math.ceil((this.deadline - Date.now()) / 1000))
    const hours = Math.floor(remainingSeconds / 3600)
    const minutes = Math.floor(remainingSeconds / 60) % 60
    const parts = [minutes, remainingSeconds % 60]
    if (hours) parts.unshift(hours)
    const time = parts.map(value => String(value).padStart(2, '0')).join(':')
    this.setData({ remainingSeconds, time })
    if (!remainingSeconds && !this.data.submitting && !this.data.syncing) {
      clearInterval(this.timer)
      this.syncTiming()
    }
  },

  updateCard() {
    if (this.disposed || !this.data.paper) return
    let unanswered = 0
    const cells = this.data.paper.items.map(({ itemId }, index) => {
      const answered = !!this.answers[itemId]?.length
      if (!answered) unanswered++
      const pending = this.pending[itemId]
      return {
        index, answered,
        status: pending?.status || (answered ? '已答' : '未答'),
        pending: !!pending,
      }
    })
    const pendingCount = Object.keys(this.pending).length
    const conflict = cells.find(cell => cell.status === '版本冲突')
    const conflictMessage = conflict ? '第 ' + (conflict.index + 1) + ' 题与其他页面冲突，本页答案已保留。请在答题卡中查看。' : ''
    const pending = cells.find(cell => cell.pending)
    const pendingError = this.data.pendingError && pending ? '第 ' + (pending.index + 1) + ' 题尚未保存，请先处理。' : ''
    this.setData({ cells, unanswered, pendingCount, pendingError, conflictMessage })
  },

  toggleCard() {
    this.setData({ cardOpen: !this.data.cardOpen })
    wx.pageScrollTo({ scrollTop: 0, duration: 0 })
  },

  jump(e) { this.showQuestion(Number(e.currentTarget.dataset.index)) },

  showQuestion(currentIndex, cardOpen = false) {
    const currentItem = this.data.paper?.items[currentIndex]
    if (!currentItem) return
    const moved = this.data.currentIndex !== currentIndex || (this.data.cardOpen && !cardOpen)
    const id = currentItem.itemId
    const selectedKeys = this.answers[id] || []
    const displayOptions = (currentItem.options || []).map((opt) => {
      const key = opt.key || opt.label || opt.id
      return { ...opt, key, state: selectedKeys.includes(key) ? 'selected' : '' }
    })
    this.setData({
      currentItem, currentIndex, cardOpen, selectedKeys, displayOptions, isEssay: currentItem.type === 'essay',
      essayText: currentItem.type === 'essay' ? selectedKeys[0] || '' : '',
      saveStatus: this.pending[id]?.status || (this.versions[id] ? '已保存' : '未作答'),
    })
    this.updateCard()
    if (moved) wx.pageScrollTo({ scrollTop: 0, duration: 0 })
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
    if (this.data.syncing || this.data.syncFailed) return
    if (this.data.submitting || this.data.submitted || Date.now() >= this.deadline || this.data.saveStatus === '版本冲突') return
    const id = this.data.currentItem.itemId
    const previous = this.pending[id]?.request
    this.answers[id] = answer
    this.pending[id] = { answer, previous, status: '保存中' }
    this.showQuestion(this.data.currentIndex)
    this.persist(id)
  },

  persist(id) {
    const draft = this.pending[id]
    if (!draft || draft.request) return draft?.request
    if (draft.status === '版本冲突' || Date.now() >= this.deadline || this.disposed) return
    if (draft.previous) {
      draft.request = draft.previous.then(() => {
        draft.request = null
        if (this.pending[id] === draft) return this.persist(id)
      })
      draft.previous = null
      return draft.request
    }
    draft.answerVersion = (this.versions[id] || 0) + 1
    draft.status = '保存中'
    if (this.data.currentItem.itemId === id) this.setData({ saveStatus: draft.status })
    draft.request = request(this.path + '/answers/' + id, 'PUT', {
      answer: draft.answer, answerVersion: draft.answerVersion,
    }).then((result) => {
      if (result.saveStatus !== 'saved' || result.confirmedVersion !== draft.answerVersion) throw new Error()
      this.versions[id] = Math.max(this.versions[id] || 0, result.confirmedVersion)
      if (this.pending[id] !== draft) return
      delete this.pending[id]
      if (this.data.currentItem.itemId === id) this.setData({ saveStatus: '已保存' })
    }).catch(async (err) => {
      if (this.pending[id] !== draft) return
      draft.status = '保存失败'
      if (err.code === 'ANS_ATTEMPT_TERMINATED') return this.syncTiming()
      if (err.code === 'ANS_VERSION_CONFLICT') {
        draft.status = '版本冲突'
      }
      if (this.data.currentItem.itemId === id) this.setData({ saveStatus: draft.status })
    }).finally(() => {
      draft.request = null
      if (!this.pending[id] || this.pending[id] === draft) this.updateCard()
    })
    return draft.request
  },

  onRetry() {
    if (this.data.syncing || this.data.syncFailed) return
    this.setData({ error: '' })
    this.persist(this.data.currentItem.itemId)
    this.updateCard()
  },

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
    if (this.data.syncing || this.data.syncFailed) return
    const sync = this.currentSync
    const { unanswered, pendingCount } = this.data
    wx.showModal({
      title: abandon ? '放弃模拟' : '交卷确认',
      content: abandon ? '已保存的答案将保留，本次不评分。确定放弃吗？'
        : '未答 ' + unanswered + ' 题，待保存 ' + pendingCount + ' 题。'
          + (pendingCount ? '将先补存，未确认时不会交卷。' : '提交后不可修改。') + '确定交卷吗？',
      confirmText: abandon ? '确定放弃' : '确定交卷',
      success: ({ confirm }) => { if (confirm && sync === this.currentSync) this.finish(abandon) },
    })
  },

  async finish(abandon) {
    if (this.data.submitting || this.data.submitted || this.disposed) return
    if (this.data.syncing || this.data.syncFailed) return
    const sync = this.currentSync
    if (Date.now() >= this.deadline) return this.tick()
    this.setData({ submitting: true, error: '' })
    try {
      if (!abandon) {
        await Promise.all(Object.keys(this.pending).map(id => this.persist(id)))
        if (sync !== this.currentSync || this.data.submitted || this.disposed || Date.now() >= this.deadline) return
        const index = this.data.paper.items.findIndex(item => this.pending[item.itemId])
        if (index >= 0) {
          this.showQuestion(index)
          this.setData({ pendingError: '第 ' + (index + 1) + ' 题尚未保存，请先处理。' })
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
