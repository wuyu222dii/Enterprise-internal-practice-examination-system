import { lifecycleLabel } from './examLabels'

interface DomainInput {
  lifecycle?: string | null
  runStatus?: string | null
  remainingAttempts?: number | null
  usedAttempts?: number | null
  resultState?: string | null
  resultLocked?: boolean | null
  participationLabel?: string | null
}

const RESULT_LABEL: Record<string, string> = {
  available: '按规则公开',
  closing: '收尾观察',
  locked: '结果锁定',
  cancelled: '已取消',
}

export function FiveDomainStatus(props: DomainInput) {
  const run = props.runStatus === 'paused' ? '暂停' : '正常'
  const result = props.resultLocked && props.lifecycle !== 'cancelled'
    ? '结果锁定'
    : RESULT_LABEL[props.resultState ?? ''] ?? (props.resultState || '—')
  const attempt =
    props.remainingAttempts != null
      ? `剩余 ${props.remainingAttempts} 次`
      : props.usedAttempts != null
        ? `已用 ${props.usedAttempts} 次`
        : '—'
  return (
    <dl className="domain-status">
      <div>
        <dt>考试状态</dt>
        <dd>{lifecycleLabel(props.lifecycle)}</dd>
      </div>
      <div>
        <dt>运行状态</dt>
        <dd>{run}</dd>
      </div>
      <div>
        <dt>参与情况</dt>
        <dd>{props.participationLabel || '—'}</dd>
      </div>
      <div>
        <dt>作答次数</dt>
        <dd>{attempt}</dd>
      </div>
      <div>
        <dt>成绩公开</dt>
        <dd>{result}</dd>
      </div>
    </dl>
  )
}
