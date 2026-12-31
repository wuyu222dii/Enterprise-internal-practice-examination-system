// 体验版与正式版只使用对应环境显式配置的 HTTPS 小程序入口。
const endpoints = {
  develop: 'http://localhost:8087/api/v1',
  trial: '',
  release: '',
}
const env = wx.getAccountInfoSync?.()?.miniProgram?.envVersion || 'develop'
const endpoint = endpoints[env] || ''
const apiBase = env === 'develop' || /^https:\/\/[^/]+\/api\/v1$/.test(endpoint) ? endpoint : ''

// 隔离开发库启用模拟微信时，可为当前开发工具填写固定测试标识。
const localWechatCode = ''
module.exports = {
  apiBase,
  localWechatCode: env === 'develop' && /^http:\/\/(localhost|127\.0\.0\.1):/.test(apiBase) ? localWechatCode : '',
}
