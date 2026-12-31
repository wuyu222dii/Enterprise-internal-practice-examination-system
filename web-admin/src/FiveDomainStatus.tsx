const LIFECYCLE_LABEL: Record<string, string> = {
  draft: '草稿',
  notStarted: '未开始',
  openForAttempt: '开放作答',
  closing: '收尾中',
  ended: '已结束',
  cancelled: '已取消',
}

const RESULT_LABEL: Record<string, string> = {
  available: '可披露',
  closing: '收尾观察',
  locked: '结果锁定',
  cancelled: '已取消',
}

interface DomainInput {
  lifecycle?: string | null
  runStatus?: string | null
  remainingAttempts?: number | null
  attemptCount?: number
  resultState?: string | null
  resultLocked?: boolean | null
  participationLabel?: string | null
}

function lifecycleLabel(value?: string | null) {
  if (!value) return '—'
  return LIFECYCLE_LABEL[value] ?? value
}

export function FiveDomainStatus(props: DomainInput) {
  const run = props.runStatus === 'paused' ? '暂停' : props.runStatus ? '正常' : '—'
  const result = props.resultLocked
    ? '结果锁定'
    : RESULT_LABEL[props.resultState ?? ''] ?? (props.resultState || '—')
  const attempt = props.remainingAttempts != null ? `剩余 ${props.remainingAttempts} 次` : '—'
  return (
    <dl className="domain-status">
      <div>
        <dt>考试状态</dt>
        <dd>{lifecycleLabel(props.lifecycle)}</dd>
      </div>
      <div>
        <dt>运行状态</dt>
        <dd className={run === '正常' ? 'badge ok' : 'badge warn'}>{run}</dd>
      </div>
      {props.participationLabel && <div>
        <dt>参与</dt>
        <dd>{props.participationLabel}</dd>
      </div>}
      {(props.remainingAttempts != null || props.attemptCount != null) && <div>
        <dt>{props.attemptCount == null ? '尝试' : '尝试总数'}</dt>
        <dd>{props.attemptCount ?? attempt}</dd>
      </div>}
      <div>
        <dt>结果</dt>
        <dd className={props.resultLocked ? 'danger' : undefined}>{result}</dd>
      </div>
    </dl>
  )
}
