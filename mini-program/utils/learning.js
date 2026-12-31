function request(path, method = 'GET', data, key) {
  const app = getApp()
  return new Promise((resolve, reject) => {
    app.request({
      url: app.globalData.apiBase + path,
      method,
      data,
      header: {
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
    if (counts.includes(availableCount)) {
      counts.pop()
      countLabels.pop()
    }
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

function practiceProgress(session) {
  if (!session?.id) return null
  const names = { sequential: '顺序练习', random: '随机练习', targeted: '专项练习', wrongBook: '错题练习', review: '间隔复习' }
  const { id, currentIndex, questionCount, mode } = session
  return {
    id, currentIndex, questionCount,
    label: names[mode] || '练习',
    percent: questionCount ? Math.round(currentIndex / questionCount * 100) : 0,
  }
}

function mockProgress(attempt) {
  if (!attempt?.id) return null
  const { id, questionCount, durationMinutes } = attempt
  return { id, questionCount, durationMinutes }
}

module.exports = { request, choices, endPractice, practiceProgress, mockProgress }
