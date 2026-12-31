export const ENTERPRISE_TIMEZONE = 'Asia/Shanghai'

export function formatEnterpriseTime(value?: string | null, timeZone = ENTERPRISE_TIMEZONE): string {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return String(value)
  const text = date.toLocaleString('zh-CN', { timeZone })
  return `${text}（企业时区 ${timeZone}）`
}

export function enterpriseDateTime(value: string | null | undefined, timeZone: string): string {
  if (!value) return ''
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone, year: 'numeric', month: '2-digit', day: '2-digit',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
  }).formatToParts(new Date(value))
  const { year, month, day, hour, minute, second } = Object.fromEntries(parts.map(p => [p.type, p.value]))
  return `${year}-${month}-${day}T${hour}:${minute}${second === '00' ? '' : ':' + second}`
}

export function enterpriseInstant(local: string, timeZone: string, original?: string | null): string | null {
  if (!local) return null
  if (original && enterpriseDateTime(original, timeZone) === local) return original
  // datetime-local has no offset. Match its wall clock in the company zone, including DST changes.
  const wall = Date.parse(local + 'Z')
  let instant = wall
  for (let n = 0; n < 3; n++) {
    const iso = new Date(instant).toISOString()
    const delta = wall - Date.parse(enterpriseDateTime(iso, timeZone) + 'Z')
    if (delta === 0) return iso
    instant += delta
  }
  throw new Error(`该时间在企业时区 ${timeZone} 不存在，请重新选择`)
}
