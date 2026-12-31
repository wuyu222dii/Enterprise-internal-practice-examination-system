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
    return exam.attemptStatus === 'submitting' ? '交卷处理中' : '请在电脑端继续原卷，不会重复扣除次数'
  }
  if (exam?.lifecycle === 'closing') {
    return '考试正在收尾，正在确认平台运行状态'
  }
  if (exam?.canStartNewAttempt && exam.remainingAttempts > 0) {
    return `可在电脑端开卷，剩余 ${exam.remainingAttempts} 次`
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
      parts.push(`本次得分 ${data.totalScore}/${data.maxScore}`)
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
    && data.canStartNewAttempt === false && visibility.summaryVisible && visibility.perItemReviewAllowed
    && (visibility.showAnswers || visibility.showExplanation)
  return { notice, summary: parts.join(' · '), canReview: !!canReview }
}

module.exports = {
  lifecycleLabel,
  examDomain,
  examStatusLine,
  examStatusHint,
  examResultView,
}
