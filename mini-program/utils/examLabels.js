const LIFECYCLE_LABEL = {
  draft: '草稿',
  notStarted: '未开始',
  openForAttempt: '开放开卷',
  closing: '收尾中',
  ended: '已结束',
  cancelled: '已取消',
}

const RESULT_LABEL = {
  available: '按规则公开',
  closing: '收尾观察',
  locked: '结果锁定',
  cancelled: '已取消',
}

function lifecycleLabel(lifecycle) {
  return LIFECYCLE_LABEL[lifecycle] || lifecycle || '—'
}

function examDomain(exam) {
  const run = exam?.runStatus === 'paused' ? '暂停' : '正常'
  const participation = exam?.participationLabel || exam?.participationStatus || '—'
  const attempt = exam?.remainingAttempts != null ? `剩余 ${exam.remainingAttempts} 次` : '—'
  const result = exam?.resultLocked && exam?.lifecycle !== 'cancelled'
    ? '结果锁定'
    : (RESULT_LABEL[exam?.resultState] || exam?.resultState || '—')
  return {
    lifecycle: lifecycleLabel(exam?.lifecycle),
    run,
    participation,
    attempt,
    result,
  }
}

function examStatusLine(exam) {
  const domain = examDomain(exam)
  return [domain.lifecycle, domain.run, domain.participation, domain.attempt, domain.result].join(' · ')
}

function examStatusHint(exam) {
  if (exam?.lifecycle === 'cancelled') {
    return exam.employeeVisibleReason || '本场考试已取消'
  }
  if (exam?.resultLocked) {
    return '结果锁定，异常处理中，请等待企业通知'
  }
  if (exam?.runStatus === 'paused') {
    return '考试已暂停，请等待管理员确认后再作答'
  }
  if (exam?.activeAttemptId) {
    return exam.attemptStatus === 'submitting' ? '交卷处理中' : '请在企业内网电脑上继续原卷，不会重复扣除次数'
  }
  if (exam?.lifecycle === 'closing') {
    return '考试正在收尾，正在确认平台运行状态'
  }
  if (exam?.canStartNewAttempt && exam.remainingAttempts > 0) {
    return `可在企业内网电脑上开卷，剩余 ${exam.remainingAttempts} 次`
  }
  if (exam?.lifecycle === 'ended' || exam?.lifecycle === 'openForAttempt') {
    return '本场已无后续参加机会'
  }
  return ''
}

function examResultView(data) {
  const visibility = data.visibility || {}
  const voided = data.voided || data.attemptStatus === 'voided'
  const parts = []
  let notice = ''
  if (data.resultState === 'cancelled' || data.lifecycle === 'cancelled') {
    notice = data.cancelNotice || data.employeeVisibleReason || '本场考试已取消'
  } else if (data.resultLocked || data.resultState === 'locked') {
    notice = '结果锁定，异常处理中，请等待企业通知'
  } else if (voided) {
    notice = data.employeeVisibleReason || '本次作答已作废'
  } else if (data.resultState === 'closing' || data.lifecycle === 'closing') {
    notice = '考试正在收尾，成绩暂不披露'
  } else if (data.resultState === 'available' && data.attemptStatus === 'completed' && visibility.summaryVisible) {
    if (visibility.showScore && data.totalScore != null) {
      parts.push(`${data.isOfficialAttempt ? '官方成绩' : '本次得分'} ${data.totalScore}/${data.maxScore}`)
    }
    if (visibility.passConclusionVisible && data.passed != null) {
      parts.push(data.passed ? '通过' : '未通过')
      if (visibility.passingScoreVisible && data.passingScore != null) parts.push(`及格分 ${data.passingScore}`)
    }
    if (visibility.showCorrectCount && data.correctCount != null) parts.push(`正确 ${data.correctCount} 题`)
    if (visibility.showWrongCount && data.wrongCount != null) parts.push(`错误 ${data.wrongCount} 题`)
  } else if (data.submitted) {
    notice = '成绩尚未公开'
  }
  const canReview = !notice && data.attemptStatus === 'completed' && data.resultState === 'available' && data.lifecycle === 'ended'
    && data.runStatus === 'normal' && !data.activeAttemptId && data.canStartNewAttempt === false && visibility.summaryVisible && visibility.perItemReviewAllowed
    && (visibility.showAnswers || visibility.showExplanation)
  return { notice, summary: parts.join(' · '), canReview: !!canReview }
}

function taskReminder(exam, now = Date.now()) {
  if (exam.lifecycle === 'cancelled') return '考试已取消，请查看说明'
  if (exam.runStatus === 'paused' || exam.resultLocked || exam.activeAttemptId) return ''
  const notices = exam.isMakeup && !exam.latestAttemptId && (exam.lifecycle === 'notStarted' || exam.canStartNewAttempt) ? ['补考安排'] : []
  if (exam.reviewAvailable) notices.push('已开放考试结果')
  if (exam.lifecycle === 'notStarted') {
    notices.push(Date.parse(exam.openStartAt) - now <= 1800000 ? '即将开考' : '新考试安排')
  } else if (exam.canStartNewAttempt && !exam.latestAttemptId) {
    notices.push(Date.parse(exam.stopAttemptAt) - now <= 1800000 ? '即将停止新开卷' : '请在内网电脑参加')
  }
  return notices.join(' · ')
}

function taskSummary(exam) {
  const { formatEnterpriseTime } = require('./formatTime')
  const upcoming = exam.lifecycle === 'notStarted'
  const cancelled = exam.lifecycle === 'cancelled'
  const status = cancelled ? '已取消'
    : exam.resultLocked ? '结果锁定'
    : exam.runStatus === 'paused' ? '已暂停'
    : exam.attemptStatus === 'submitting' ? '交卷处理中'
    : exam.activeAttemptId ? '作答中'
    : exam.canStartNewAttempt && exam.remainingAttempts > 0 ? (exam.latestAttemptId ? '可重考' : '可开卷')
    : exam.lifecycle === 'openForAttempt' ? '不可新开卷'
    : lifecycleLabel(exam.lifecycle)
  const time = formatEnterpriseTime(upcoming ? exam.openStartAt : exam.stopAttemptAt, false)
  return {
    id: exam.id || exam.examId, title: exam.title, status, cancelled,
    examCode: !cancelled && exam.examCode || '',
    reminder: taskReminder(exam),
    domain: examDomain(exam),
    statusHint: examStatusHint(exam),
    timeLabel: time && !cancelled ? (upcoming ? '开始 ' : '停止开卷 ') + time : '',
    tone: ['可开卷', '可重考', '作答中'].includes(status) ? 'good'
      : ['已暂停', '结果锁定', '已取消'].includes(status) ? 'warn' : '',
  }
}

function copyExam(value, label) {
  if (!value) return
  wx.setClipboardData({
    data: String(value),
    success: () => wx.showToast({ title: label + '已复制', icon: 'none' }),
    fail: () => wx.showToast({ title: '复制失败，请重试或长按文本复制', icon: 'none' }),
  })
}

module.exports = {
  taskSummary,
  copyExam,
  lifecycleLabel,
  examDomain,
  examStatusLine,
  examStatusHint,
  examResultView,
}
