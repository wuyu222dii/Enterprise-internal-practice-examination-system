export interface ExamStatsData {
  examId: string
  attemptCount: number
  runStatus: string
  lifecycle: string
  resultLocked?: boolean
  statisticsNote?: string | null
  participation: {
    assignedCount: number
    joinedCount: number
    notStartedCount: number
    absentCount: number
    inProgressCount: number
    completedCount: number
    voidedCount: number
  }
  results: {
    passedCount: number
    failedCount: number
    officialValidCount: number
    noValidScoreCount: number
    passRate: number | null
    averageScore: number | null
    maxScore: number | null
    minScore: number | null
  }
}

function Stats({ values }: { values: Record<string, number | string | null> }) {
  return (
    <div className="stat-grid">
      {Object.entries(values).map(([label, value]) => (
        <div className="stat-card" key={label}>
          <div className="stat-label">{label}</div>
          <div className="stat-value">{value ?? '—'}</div>
        </div>
      ))}
    </div>
  )
}

export default function ExamStats({ data }: { data: ExamStatsData }) {
  const { participation, results, lifecycle, resultLocked, statisticsNote } = data
  const ended = lifecycle === 'ended'
  const cancelled = lifecycle === 'cancelled'
  const canJudge = participation.assignedCount === 0 || results.passRate != null
  return (
    <>
      {statisticsNote && <p className="locked-banner">{statisticsNote}</p>}
      {!statisticsNote && !ended && (
        <p className="page-desc">{cancelled ? '考试已取消，仅保留历史，不计入官方统计。' : '当前为过程统计，整场结束后结算。'}</p>
      )}
      <h3>参与情况</h3>
      <Stats values={{
        应考: participation.assignedCount,
        参加: participation.joinedCount,
        [ended ? '缺考' : '未参加']: ended ? participation.absentCount : participation.notStartedCount,
        考试中: participation.inProgressCount,
        已交卷: participation.completedCount,
        已参加无有效交卷: participation.voidedCount,
      }} />
      {!resultLocked && !cancelled && (
        <>
          <h3>成绩统计</h3>
          <Stats values={{
            有效成绩: results.officialValidCount,
            ...(ended ? { 无有效成绩: results.noValidScoreCount } : {}),
            通过: canJudge ? results.passedCount : null,
            未通过: canJudge ? results.failedCount : null,
            通过率: results.passRate == null ? null : `${results.passRate}%`,
            平均分: results.averageScore,
            最高分: results.maxScore,
            最低分: results.minScore,
          }} />
        </>
      )}
    </>
  )
}
