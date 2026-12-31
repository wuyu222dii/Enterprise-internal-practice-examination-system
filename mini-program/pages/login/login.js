const app = getApp()
const { startCooldown } = require('../../utils/smsCooldown')
const { validatePasswordPolicy, PASSWORD_POLICY_HINT } = require('../../utils/passwordPolicy')

Page({
  data: {
    wait: 0,
    view: 'login',
    employeeNo: '',
    password: '',
    phone: '',
    code: '',
    resetToken: '',
    newPassword: '',
    passwordHint: PASSWORD_POLICY_HINT,
    forgotStep: 'idle',
    error: app.globalData.apiBase ? '' : '未配置小程序服务地址，请联系管理员',
    success: '',
    loading: false,
  },

  onUnload() { clearInterval(this.smsTimer) },

  onEmployeeNoInput(e) {
    this.setData({ employeeNo: e.detail.value.trim() })
  },

  onPasswordInput(e) {
    this.setData({ password: e.detail.value })
  },

  onPhoneInput(e) {
    this.setData({ phone: e.detail.value })
  },

  onCodeInput(e) {
    this.setData({ code: e.detail.value })
  },

  onNewPasswordInput(e) {
    this.setData({ newPassword: e.detail.value })
  },

  onShowForgot() {
    if (!app.globalData.apiBase || this.data.loading) return
    this.setData({ view: 'forgot', password: '', error: '', success: '', forgotStep: 'idle' })
  },

  onShowLogin() {
    if (this.data.loading) return
    this.setData({
      view: 'login',
      error: '',
      success: '',
      forgotStep: 'idle',
      code: '',
      resetToken: '',
      newPassword: '',
    })
  },

  onLogin() {
    if (this.data.loading || !app.globalData.apiBase) return
    const { employeeNo, password } = this.data
    if (!employeeNo || !password) {
      this.setData({ error: '请输入工号和密码' })
      return
    }
    app.logout(true)
    this.setData({ loading: true, error: '' })
    app.loginCode(code => this.loginWithCode(employeeNo, password, code), () => {
      this.setData({ loading: false, error: '微信登录失败，请重试' })
    })
  },

  loginWithCode(employeeNo, password, code) {
    wx.request({
      url: `${app.globalData.apiBase}/auth/login`,
      method: 'POST',
      data: { employeeNo, password, clientType: 'miniProgram', code },
      success: (res) => {
        if (res.statusCode === 200 && res.data && res.data.data) {
          const { token, session } = res.data.data
          app.setAuth(token, session)
          app.enter()
        } else if (res.statusCode === 502 && !res.data?.error) {
          this.setData({ error: '网关暂时无法连接后端，请稍后重试' })
        } else {
          const message = [422, 502, 503].includes(res.statusCode)
            ? '微信身份验证失败，请稍后重试或联系管理员' : '工号或密码错误'
          this.setData({ error: message })
        }
      },
      fail: () => {
        const local = /^http:\/\/(localhost|127\.0\.0\.1):8087\//.test(app.globalData.apiBase)
        this.setData({ error: local
          ? '无法连接本机 8087，请确认已用 ./scripts/start-backend.sh --mini 启动联调服务'
          : '网络错误，请检查后端服务与合法域名设置' })
      },
      complete: () => {
        this.setData({ loading: false })
      },
    })
  },

  onSendResetSms() {
    if (this.data.loading || this.data.wait) return
    if (!this.data.employeeNo) return this.setData({ error: '请输入工号' })
    const { phone } = this.data
    if (!phone) {
      this.setData({ error: '请输入预留手机号' })
      return
    }
    this.setData({ loading: true, error: '', success: '' })
    wx.request({
      url: `${app.globalData.apiBase}/auth/sms/send`,
      method: 'POST',
      header: { 'Content-Type': 'application/json' },
      data: { phone, purpose: 'resetPassword' },
      success: (res) => {
        if (res.statusCode === 200) {
          startCooldown(this)
          this.setData({ forgotStep: 'verify', code: '', success: '若号码已登记，请在 5 分钟内使用验证码' })
        } else {
          this.setData({ error: '发送失败，请检查号码或稍后重试' })
        }
      },
      fail: () => {
        this.setData({ error: '网络错误，请检查后端服务与合法域名设置' })
      },
      complete: () => {
        this.setData({ loading: false })
      },
    })
  },

  onVerifyResetSms() {
    if (this.data.loading) return
    const { phone, code } = this.data
    if (!code) {
      this.setData({ error: '请输入验证码' })
      return
    }
    this.setData({ loading: true, error: '', success: '' })
    wx.request({
      url: `${app.globalData.apiBase}/auth/sms/verify`,
      method: 'POST',
      header: { 'Content-Type': 'application/json' },
      data: { phone, code, purpose: 'resetPassword' },
      success: (res) => {
        if (res.statusCode === 200 && res.data?.data?.verificationToken) {
          this.setData({
            resetToken: res.data.data.verificationToken,
            forgotStep: 'reset',
            success: '验证成功，请设置新密码',
          })
        } else {
          this.setData({ error: '验证码无效，请重新输入' })
        }
      },
      fail: () => {
        this.setData({ error: '网络错误，请检查后端服务与合法域名设置' })
      },
      complete: () => {
        this.setData({ loading: false })
      },
    })
  },

  onResetPassword() {
    if (this.data.loading) return
    const { employeeNo, resetToken, newPassword } = this.data
    if (!employeeNo) {
      this.setData({ error: '请输入工号' })
      return
    }
    if (!newPassword) {
      this.setData({ error: '请输入新密码' })
      return
    }
    const policyError = validatePasswordPolicy(newPassword, employeeNo, this.data.phone)
    if (policyError) {
      this.setData({ error: policyError })
      return
    }
    this.setData({ loading: true, error: '', success: '' })
    wx.request({
      url: `${app.globalData.apiBase}/auth/password-reset`,
      method: 'POST',
      header: { 'Content-Type': 'application/json' },
      data: { employeeNo, verificationToken: resetToken, newPassword },
      success: (res) => {
        if (res.statusCode === 200) {
          this.setData({
            view: 'login',
            password: '',
            newPassword: '',
            code: '',
            resetToken: '',
            forgotStep: 'idle',
            success: '',
            error: '',
          })
          wx.showToast({ title: '密码已重置', icon: 'success' })
        } else {
          this.setData({ resetToken: '', forgotStep: 'idle', code: '', newPassword: '', error: '重置失败，请检查填写的信息并重新验证短信' })
        }
      },
      fail: () => {
        this.setData({ error: '网络错误，请检查后端服务与合法域名设置' })
      },
      complete: () => {
        this.setData({ loading: false })
      },
    })
  },
})
