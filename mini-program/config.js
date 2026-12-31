// 体验版与正式版只使用对应环境显式配置的 HTTPS 小程序入口。
const endpoints = {
  develop: 'http://127.0.0.1:8087/api/v1',
  trial: '',
  release: '',
}
const env = wx.getAccountInfoSync?.()?.miniProgram?.envVersion || 'develop'
const endpoint = endpoints[env] || ''
const apiBase = env === 'develop' || /^https:\/\/[^/]+\/api\/v1$/.test(endpoint) ? endpoint : ''

// 本机 --mini 使用同一模拟微信完成登录和绑定。调试真实微信时留空。
const localWechatCode = 'exam-devtools-local'
module.exports = {
  apiBase,
  localWechatCode: env === 'develop' && /^http:\/\/(localhost|127\.0\.0\.1):/.test(apiBase) ? localWechatCode : '',
}
