function request(path, method = 'GET', data, key) {
  const app = getApp()
  return new Promise((resolve, reject) => {
    wx.request({
      url: app.globalData.apiBase + path,
      method,
      data,
      header: {
        ...app.authHeader(),
        'Content-Type': 'application/json',
        ...(key ? { 'Idempotency-Key': key } : {}),
      },
      success(res) {
        if (res.statusCode >= 200 && res.statusCode < 300) {
          resolve(res.data?.data || {})
        } else {
          const error = new Error(res.data?.error?.message || '请求失败，请稍后重试')
          error.status = res.statusCode
          error.code = res.data?.error?.code
          reject(error)
        }
      },
      fail: () => reject(new Error('网络错误，请重试')),
    })
  })
}

function choices(availableCount, includeAll = false) {
  const counts = [10, 20, 50].filter((count) => count <= availableCount)
  const countLabels = counts.map((count) => count + ' 题')
  if (includeAll && availableCount > 0 && availableCount <= 50) {
    counts.unshift(availableCount)
    countLabels.unshift('全部 ' + availableCount + ' 题')
  }
  return { counts, countLabels, availableCount, questionCount: counts[0] || 0, countIndex: 0 }
}

function endPractice(id, done) {
  wx.showModal({
    title: '确认结束原练习',
    content: '已提交的答案和进度将保留，未提交的题目不计入记录。',
    confirmText: '确认结束',
    success: async ({ confirm }) => {
      if (!confirm) return
      try {
        await request('/practice/sessions/' + id + '/abandon', 'POST')
        done()
      } catch (error) {
        wx.showToast({ title: error.message, icon: 'none' })
      }
    },
  })
}

module.exports = { request, choices, endPractice }
