const { endPractice } = require('../../utils/learning')
const app = getApp()

Page({
  data: {
    sessionId: '',
    session: null,
    currentIndex: 0,
    currentItem: null,
    selectedKeys: [],
    displayOptions: [],
    isEssay: false,
    essayText: '',
    feedback: null,
    loading: false,
    submitting: false,
    error: '',
    finished: false,
  },

  onLoad(options) {
    if (!app.requireAccess()) {
      return
    }
    const sessionId = options.id
    if (!sessionId) {
      this.setData({ error: '缺少练习会话 ID' })
      return
    }
    this.setData({ sessionId })
    this.loadSession()
  },

  loadSession() {
    this.setData({ loading: true, error: '' })
    app.request({
      url: `${app.globalData.apiBase}/practice/sessions/${this.data.sessionId}`,
      success: (res) => {
        if (res.statusCode === 200 && res.data?.data) {
          const session = res.data.data
          const index = session.currentIndex || 0
          const currentItem = session.items?.[index] || null
          this.setData({
            session,
            currentIndex: index,
            currentItem,
            finished: session.status !== 'in_progress',
            selectedKeys: [], feedback: null,
            isEssay: currentItem?.type === 'essay',
            essayText: '',
            displayOptions: this.buildOptions(currentItem, [], null),
          })
        } else {
          this.setData({ error: res.data?.error?.message || '加载失败' })
        }
      },
      fail: () => {
        this.setData({ error: '网络错误' })
      },
      complete: () => {
        this.setData({ loading: false })
      },
    })
  },

  isMultiple(type) {
    return type === 'multipleChoice'
  },

  isEssay(type) {
    return type === 'essay'
  },

  optionKey(opt) {
    return opt.key || opt.label || opt.id
  },

  buildOptions(item, selectedKeys, feedback) {
    const selected = new Set(selectedKeys || [])
    const standard = new Set(feedback?.standardAnswer || [])
    return (item?.options || []).map((opt) => {
      const key = this.optionKey(opt)
      const isSelected = selected.has(key)
      let state = ''
      if (feedback) {
        if (standard.has(key)) state = 'correct'
        else if (isSelected) state = 'wrong'
      } else if (isSelected) {
        state = 'selected'
      }
      return { ...opt, key, selected: isSelected, state }
    })
  },

  applySelection(selectedKeys, feedback) {
    this.setData({
      selectedKeys,
      feedback: feedback || null,
      displayOptions: this.buildOptions(this.data.currentItem, selectedKeys, feedback),
    })
  },

  onEssayInput(e) {
    if (this.data.feedback || this.data.submitting) return
    const text = e.detail.value || ''
    this.setData({
      essayText: text,
      selectedKeys: text.trim() ? [text] : [],
    })
  },

  onSelectOption(e) {
    if (this.data.feedback || this.data.submitting) return
    const key = e.currentTarget.dataset.key
    if (!key) return
    const type = this.data.currentItem?.type
    let next = [key]
    if (this.isMultiple(type)) {
      const set = new Set(this.data.selectedKeys)
      if (set.has(key)) set.delete(key)
      else set.add(key)
      next = [...set]
    }
    this.applySelection(next, null)
  },

  onSubmitAnswer() {
    const { currentItem, selectedKeys, sessionId, submitting, feedback } = this.data
    if (submitting || feedback || !currentItem) return
    if (selectedKeys.length === 0) {
      wx.showToast({
        title: this.isEssay(currentItem?.type) ? '请填写答案' : '请选择答案',
        icon: 'none',
      })
      return
    }
    this.setData({ submitting: true, answerError: '' })
    app.request({
      url: `${app.globalData.apiBase}/practice/sessions/${sessionId}/answers`,
      method: 'POST',
      header: {
        'Content-Type': 'application/json',
      },
      data: {
        questionVersionId: currentItem.questionVersionId,
        answer: [...selectedKeys].sort(),
      },
      success: (res) => {
        if (res.statusCode === 200 && res.data?.data) {
          const fb = res.data.data
          if (Array.isArray(fb.standardAnswer)) {
            fb.standardAnswerText = this.isEssay(currentItem.type) && fb.standardAnswer.length > 1
              ? '（任一即可）\n' + fb.standardAnswer.join('\n或　')
              : fb.standardAnswer.join(', ')
          }
          this.applySelection(this.data.selectedKeys, fb)
        } else {
          if (res.statusCode === 409) {
            wx.showToast({ title: '进度已变更，正在同步', icon: 'none' })
            this.loadSession()
          } else {
            this.setData({ answerError: res.data?.error?.message || '提交失败，请重试' })
          }
        }
      },
      fail: () => {
        this.setData({ answerError: '网络错误，答案已保留在当前页面，请重试' })
      },
      complete: () => {
        this.setData({ submitting: false })
      },
    })
  },

  onNext() {
    if (!this.data.feedback || this.data.submitting) return
    const { session, currentIndex } = this.data
    const items = session?.items || []
    const nextIndex = currentIndex + 1
    if (nextIndex >= items.length) {
      this.onFinish()
      return
    }
    wx.pageScrollTo({ scrollTop: 0, duration: 0 })
    this.setData({
      currentIndex: nextIndex,
      currentItem: items[nextIndex],
      selectedKeys: [],
      isEssay: items[nextIndex]?.type === 'essay',
      essayText: '',
      feedback: null,
      displayOptions: this.buildOptions(items[nextIndex], [], null),
    })
  },

  onFinish() {
    if (this.data.submitting) return
    this.setData({ submitting: true })
    app.request({
      url: `${app.globalData.apiBase}/practice/sessions/${this.data.sessionId}/finish`,
      method: 'POST',
      success: (res) => {
        if (res.statusCode !== 200) {
          wx.showToast({ title: res.data?.error?.message || '完成练习失败', icon: 'none' })
          return
        }
        wx.redirectTo({
          url: `/pages/review/review?kind=practice&id=${this.data.sessionId}`,
        })
      },
      fail: () => wx.showToast({ title: '网络错误，请重试', icon: 'none' }),
      complete: () => this.setData({ submitting: false }),
    })
  },

  onEnd() {
    endPractice(this.data.sessionId, () => getCurrentPages().length > 1 ? wx.navigateBack() : this.onBackHome())
  },

  onBackHome() {
    wx.switchTab({ url: '/pages/practice/practice' })
  },
})
