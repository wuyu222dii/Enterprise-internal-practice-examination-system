const { apiBase, localWechatCode } = require('./config.js')

App({
  globalData: {
    apiBase,
    token: '',
    session: null,
  },

  onLaunch() {
    const token = wx.getStorageSync('exam_token')
    const session = wx.getStorageSync('exam_session')
    if (apiBase && token && typeof session?.wechatMatched === 'boolean') {
      this.globalData.token = token
      this.globalData.session = session
    } else {
      this.clearAuth()
    }
  },

  setAuth(token, session) {
    this.globalData.token = token
    this.globalData.session = session
    wx.setStorageSync('exam_token', token)
    wx.setStorageSync('exam_session', session)
  },

  clearAuth() {
    this.globalData.practiceMode = null
    this.globalData.token = ''
    this.globalData.session = null
    wx.removeStorageSync('exam_token')
    wx.removeStorageSync('exam_session')
  },

  logout(keepDestination = false) {
    if (!keepDestination) this.globalData.pendingExam = null
    if (this.globalData.token) {
      this.request({ url: this.globalData.apiBase + '/auth/logout', method: 'POST' })
    }
    this.clearAuth()
  },

  authHeader() {
    return { Authorization: `Bearer ${this.globalData.token}` }
  },

  newIdempotencyKey() {
    return `mp-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
  },

  loginCode(success, fail) {
    if (localWechatCode) return success(localWechatCode)
    if (typeof wx.login !== 'function') return fail()
    wx.login({
      timeout: 10000,
      success: ({ code }) => typeof code === 'string' && code.trim() ? success(code) : fail(),
      fail,
    })
  },

  // 忽略退出或切换工号之前发出的迟到响应，避免旧页面再显示个人信息。
  request(options) {
    const token = this.globalData.token
    return wx.request({
      ...options,
      header: { ...options.header, ...this.authHeader() },
      fail: (err) => { if (token === this.globalData.token) options.fail?.(err) },
      success: (res) => {
        if (token !== this.globalData.token) return
        const code = res.data?.error?.code
        if (code === 'AUTH_SESSION_EXPIRED' || code === 'AUTH_WECHAT_REQUIRED'
            || code === 'AUTH_PASSWORD_CHANGE_REQUIRED' || code === 'AUTH_ACCOUNT_DISABLED') {
          this.clearAuth()
          wx.reLaunch({ url: '/pages/login/login' })
          return
        }
        options.success?.(res)
      },
    })
  },

  accountStep() {
    const session = this.globalData.session
    if (session?.mustChangePassword) return 'forceChange'
    if (!session?.miniProgramBound) return 'forceBind'
    if (!session.wechatMatched) return 'forceUnbind'
    return ''
  },

  enter() {
    const step = this.accountStep()
    const target = this.globalData.pendingExam
    if (!step && target) {
      this.globalData.pendingExam = null
      return wx.reLaunch({ url: '/pages/exam-detail/exam-detail?id=' + encodeURIComponent(target) })
    }
    wx.reLaunch({ url: step ? '/pages/account/account' : '/pages/home/home' })
  },

  requireAccess(options) {
    if (!this.globalData.token) {
      wx.reLaunch({ url: '/pages/login/login' })
      return false
    }
    const step = this.accountStep()
    if (step && !options?.[step]) {
      this.enter()
      return false
    }
    return true
  },
})
