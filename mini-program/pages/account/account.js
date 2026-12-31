const app = getApp()
const { startCooldown } = require('../../utils/smsCooldown')
const { validatePasswordPolicy, PASSWORD_POLICY_HINT } = require('../../utils/passwordPolicy')

Page({
  data: {
    view: 'menu', wait: 0,
    panelTitle: '',
    avatarInitial: '员',
    displayName: '',
    employeeNo: '',
    miniProgramBound: false,
    phoneMasked: '',
    forceChange: false,
    forceBind: false,
    forceUnbind: false,
    currentPassword: '',
    newPassword: '',
    confirmPassword: '',
    passwordHint: PASSWORD_POLICY_HINT,
    bindPhone: '',
    bindCode: '',
    bindToken: '',
    bindStep: 'idle',
    unbindPhone: '',
    unbindCode: '',
    unbindToken: '',
    unbindStep: 'idle',
    loading: false,
    bindLoading: false,
    error: '',
    success: '',
  },

  onUnload() { clearInterval(this.smsTimer) },

  onLoad() {
    const step = app.accountStep()
    if (!step) return
    this.setData({
      [step]: true,
      view: step === 'forceChange' ? 'password' : step === 'forceBind' ? 'bind' : 'unbind',
      panelTitle: step === 'forceChange' ? '修改密码' : step === 'forceBind' ? '绑定微信' : '验证后解绑原微信',
    })
    wx.hideTabBar({ animation: false })
  },

  onShow() {
    if (app.requireAccess(this.data)) this.refreshSession()
  },

  refreshSession() {
    const previousStep = app.accountStep()
    const refresh = this.refresh = {}
    this.setData({ sessionError: false })
    const failed = () => {
      if (refresh === this.refresh) this.setData({ sessionError: true })
    }
    app.request({
      url: `${app.globalData.apiBase}/auth/session`,
      success: (res) => {
        if (refresh !== this.refresh) return
        if (res.statusCode === 200 && res.data?.data?.session) {
          const session = res.data.data.session
          app.setAuth(app.globalData.token, session)
          const displayName = session.displayName || session.employeeNo || ''
          this.setData({
            displayName,
            employeeNo: session.employeeNo || '',
            miniProgramBound: !!session.miniProgramBound,
            phoneMasked: session.phoneMasked || '',
            avatarInitial: displayName ? displayName.slice(0, 1) : '员',
          })
          if (previousStep !== app.accountStep()) {
            wx.showTabBar({ animation: false })
            app.enter()
          }
        } else {
          failed()
        }
      },
      fail: failed,
    })
  },

  onOpenView(e) {
    const titles = {
      password: '修改密码',
      bind: '绑定微信',
      unbind: '解绑小程序',
      about: '关于',
    }
    const view = e.currentTarget.dataset.view
    this.setData({ view, panelTitle: titles[view] || '', error: '', success: '' })
  },

  onBackMenu() {
    if (app.accountStep() || this.data.loading || this.data.bindLoading) return
    this.setData({
      view: 'menu', error: '', success: '', currentPassword: '', newPassword: '', confirmPassword: '',
      bindStep: 'idle', bindPhone: '', bindCode: '', bindToken: '',
      unbindStep: 'idle', unbindPhone: '', unbindCode: '', unbindToken: '',
    })
  },

  onOpenRecords(e) {
    const tab = e.currentTarget.dataset.tab || 'practice'
    wx.navigateTo({ url: '/pages/records/records?tab=' + tab })
  },

  onOpenWrongBook() {
    wx.navigateTo({ url: '/pages/wrong-book/wrong-book' })
  },

  onLogout() {
    app.logout()
    wx.showTabBar({ animation: false })
    wx.reLaunch({ url: '/pages/login/login' })
  },

  onCurrentPasswordInput(e) {
    this.setData({ currentPassword: e.detail.value })
  },

  onNewPasswordInput(e) {
    this.setData({ newPassword: e.detail.value })
  },

  onConfirmPasswordInput(e) {
    this.setData({ confirmPassword: e.detail.value })
  },

  onBindPhoneInput(e) {
    this.setData({ bindPhone: e.detail.value })
  },

  onBindCodeInput(e) {
    this.setData({ bindCode: e.detail.value })
  },

  onChangePassword() {
    if (this.data.loading) return
    const { currentPassword, newPassword, confirmPassword } = this.data
    if (!currentPassword || !newPassword) {
      this.setData({ error: '请填写当前密码和新密码' })
      return
    }
    if (newPassword !== confirmPassword) {
      this.setData({ error: '两次输入的新密码不一致' })
      return
    }
    const policyError = validatePasswordPolicy(newPassword, this.data.employeeNo)
    if (policyError) {
      this.setData({ error: policyError })
      return
    }
    this.setData({ loading: true, error: '', success: '' })
    app.request({
      url: `${app.globalData.apiBase}/auth/change-password`,
      method: 'POST',
      header: {
        'Content-Type': 'application/json',
      },
      data: { currentPassword, newPassword },
      success: (res) => {
        if (res.statusCode === 200) {
          this.setData({ success: '密码修改成功', currentPassword: '', newPassword: '', confirmPassword: '' })
          if (!this.data.forceChange) {
            this.setData({ view: 'menu' })
            wx.showToast({ title: '密码已修改', icon: 'success' })
          }
          this.refreshSession()
        } else {
          this.setData({ error: res.data?.error?.message || '修改失败' })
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

  onSendBindSms() {
    if (this.data.bindLoading || this.data.wait) return
    const { bindPhone, phoneMasked } = this.data
    if (!phoneMasked) {
      this.setData({ error: '档案未登记手机号，请联系管理员在管理后台「员工 → 账号设置」填写后再绑定' })
      return
    }
    if (!bindPhone) {
      this.setData({ error: '请输入与档案一致的完整手机号' })
      return
    }
    this.setData({ bindLoading: true, error: '', success: '' })
    app.request({
      url: `${app.globalData.apiBase}/auth/sms/send`,
      method: 'POST',
      header: {
        'Content-Type': 'application/json',
      },
      data: { phone: bindPhone, purpose: 'bindMiniProgram' },
      success: (res) => {
        if (res.statusCode === 200) {
          startCooldown(this)
          this.setData({ bindStep: 'verify', bindCode: '', success: '验证码已发送' })
        } else {
          this.setData({ error: res.data?.error?.message || '发送失败' })
        }
      },
      fail: () => {
        this.setData({ error: '网络错误' })
      },
      complete: () => {
        this.setData({ bindLoading: false })
      },
    })
  },

  onVerifyBindSms() {
    if (this.data.bindLoading) return
    const { bindPhone, bindCode } = this.data
    if (!bindCode) {
      this.setData({ error: '请输入验证码' })
      return
    }
    this.setData({ bindLoading: true, error: '' })
    app.request({
      url: `${app.globalData.apiBase}/auth/sms/verify`,
      method: 'POST',
      header: { 'Content-Type': 'application/json' },
      data: { phone: bindPhone, code: bindCode, purpose: 'bindMiniProgram' },
      success: (res) => {
        if (res.statusCode === 200 && res.data?.data?.verificationToken) {
          this.setData({
            bindToken: res.data.data.verificationToken,
            bindStep: 'ready',
            success: '验证成功，请点击完成绑定',
          })
        } else {
          this.setData({ error: res.data?.error?.message || '验证失败', success: '' })
        }
      },
      fail: () => {
        this.setData({ error: '网络错误' })
      },
      complete: () => {
        this.setData({ bindLoading: false })
      },
    })
  },

  onBindMiniProgram() {
    const { bindToken, bindLoading } = this.data
    if (bindLoading) return
    if (!bindToken) {
      this.setData({ error: '请先完成短信验证' })
      return
    }
    this.setData({ bindLoading: true, error: '', success: '' })
    const loginFailed = () => {
      this.setData({ bindLoading: false, error: '微信登录失败，请重新点击完成绑定' })
    }
    app.loginCode(code => this.bindWithCode(bindToken, code), loginFailed)
  },

  bindWithCode(verificationToken, code) {
    // Once the request reaches the server, the SMS token may already be consumed.
    const bindFailed = (message) => {
      this.setData({
        bindStep: 'idle',
        bindCode: '',
        bindToken: '',
        bindLoading: false,
        error: message + '。请重新验证短信后再绑定',
      })
    }
    app.request({
      url: `${app.globalData.apiBase}/auth/mini-program/bind`,
      method: 'POST',
      timeout: 15000,
      header: {
        'Content-Type': 'application/json',
      },
      data: { verificationToken, code },
      success: (res) => {
        if (res.statusCode !== 200 || !res.data?.data) {
          bindFailed(res.data?.error?.message || '绑定失败')
          return
        }
        this.setData({
          success: '微信绑定成功',
          bindStep: 'idle',
          bindPhone: '',
          bindCode: '',
          bindToken: '',
          bindLoading: false,
        })
        this.refreshSession()
      },
      fail: () => bindFailed('网络错误，未能确认绑定结果'),
    })
  },

  onUnbindPhoneInput(e) {
    this.setData({ unbindPhone: e.detail.value })
  },

  onUnbindCodeInput(e) {
    this.setData({ unbindCode: e.detail.value })
  },

  onSendUnbindSms() {
    if (this.data.bindLoading || this.data.wait) return
    const { unbindPhone, phoneMasked } = this.data
    if (!phoneMasked) {
      this.setData({ error: '档案未登记手机号，请联系管理员维护后再解绑' })
      return
    }
    if (!unbindPhone) {
      this.setData({ error: '请输入与档案一致的完整手机号' })
      return
    }
    this.setData({ bindLoading: true, error: '', success: '' })
    app.request({
      url: `${app.globalData.apiBase}/auth/sms/send`,
      method: 'POST',
      header: {
        'Content-Type': 'application/json',
      },
      data: { phone: unbindPhone, purpose: 'unbindMiniProgram' },
      success: (res) => {
        if (res.statusCode === 200) {
          startCooldown(this)
          this.setData({ unbindStep: 'verify', unbindCode: '', success: '验证码已发送' })
        } else {
          this.setData({ error: res.data?.error?.message || '发送失败' })
        }
      },
      fail: () => {
        this.setData({ error: '网络错误' })
      },
      complete: () => {
        this.setData({ bindLoading: false })
      },
    })
  },

  onVerifyUnbindSms() {
    if (this.data.bindLoading) return
    const { unbindPhone, unbindCode } = this.data
    if (!unbindCode) {
      this.setData({ error: '请输入验证码' })
      return
    }
    this.setData({ bindLoading: true, error: '' })
    app.request({
      url: `${app.globalData.apiBase}/auth/sms/verify`,
      method: 'POST',
      header: { 'Content-Type': 'application/json' },
      data: { phone: unbindPhone, code: unbindCode, purpose: 'unbindMiniProgram' },
      success: (res) => {
        if (res.statusCode === 200 && res.data?.data?.verificationToken) {
          this.setData({
            unbindToken: res.data.data.verificationToken,
            unbindStep: 'ready',
            success: '验证成功，请点击确认解绑',
          })
        } else {
          this.setData({ error: res.data?.error?.message || '验证失败' })
        }
      },
      fail: () => {
        this.setData({ error: '网络错误' })
      },
      complete: () => {
        this.setData({ bindLoading: false })
      },
    })
  },

  onUnbindMiniProgram() {
    if (this.data.bindLoading) return
    wx.showModal({
      title: '确认解绑微信',
      content: '解绑后所有设备将退出登录。换绑时需重新登录并绑定新微信。',
      confirmText: '确认解绑',
      confirmColor: '#A62E09',
      success: ({ confirm }) => { if (confirm) this.unbind() },
    })
  },

  unbind() {
    if (this.data.bindLoading) return
    const { unbindToken } = this.data
    if (!unbindToken) {
      this.setData({ error: '请先完成短信验证' })
      return
    }
    this.setData({ bindLoading: true, error: '' })
    app.request({
      url: `${app.globalData.apiBase}/auth/mini-program/unbind`,
      method: 'POST',
      header: {
        'Content-Type': 'application/json',
      },
      data: { verificationToken: unbindToken },
      success: (res) => {
        if (res.statusCode === 200) {
          app.clearAuth()
          wx.showTabBar({ animation: false })
          wx.reLaunch({ url: '/pages/login/login' })
        } else {
          this.setData({ unbindStep: 'idle', unbindToken: '', unbindCode: '', error: res.data?.error?.message || '解绑失败，请重新验证' })
        }
      },
      fail: () => {
        this.setData({ unbindStep: 'idle', unbindToken: '', unbindCode: '', error: '网络错误，请重新登录确认绑定状态' })
      },
      complete: () => {
        this.setData({ bindLoading: false })
      },
    })
  },
})
