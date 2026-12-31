export const API_BASE =
  import.meta.env.VITE_API_BASE || (import.meta.env.PROD ? '/api/v1' : 'http://localhost:8088/api/v1')
const TOKEN_KEY = 'exam_token'
const SESSION_KEY = 'exam_session'

// Only resume a known route. Never interpret a return parameter as an arbitrary URL.
export function examDestination(search: string): string {
  const path = new URLSearchParams(search).get('next') ?? ''
  return /^\/(?:exams\/[\w-]+|attempts\/[\w-]+(?:\/result)?)$/.test(path) ? path : '/tasks'
}

export function authRoute(page: '/login' | '/change-password', path: string): string {
  return path === '/tasks' ? page : `${page}?next=${encodeURIComponent(path)}`
}

export interface ResponseMeta {
  serverNow: string
  requestId: string
  timezone?: string
}

export interface ApiResponse<T> {
  data: T
  meta: ResponseMeta
}

export function getToken(): string | null {
  return localStorage.getItem(TOKEN_KEY)
}

export function setAuth(token: string, session: unknown) {
  localStorage.setItem(TOKEN_KEY, token)
  localStorage.setItem(SESSION_KEY, JSON.stringify(session))
}

export function clearAuth() {
  localStorage.removeItem(TOKEN_KEY)
  localStorage.removeItem(SESSION_KEY)
}

export function getStoredSession<T>(): T | null {
  const raw = localStorage.getItem(SESSION_KEY)
  if (!raw) return null
  try {
    return JSON.parse(raw) as T
  } catch {
    return null
  }
}

export class ApiError extends Error {
  status: number
  code?: string

  constructor(message: string, status: number, code?: string) {
    super(message)
    this.status = status
    this.code = code
  }
}

export async function apiFetch<T>(
  path: string,
  options: RequestInit & { auth?: boolean } = {},
): Promise<ApiResponse<T>> {
  const { auth = true, ...fetchOptions } = options
  const token = getToken()
  const headers = new Headers(fetchOptions.headers)
  if (!headers.has('Content-Type') && fetchOptions.body) {
    headers.set('Content-Type', 'application/json')
  }
  if (auth && token) {
    headers.set('Authorization', `Bearer ${token}`)
  }

  const response = await fetch(`${API_BASE}${path}`, { cache: 'no-store', ...fetchOptions, headers })

  if (!response.ok) {
    let message = `请求失败 (${response.status})`
    let code: string | undefined
    try {
      const body = await response.json()
      message = body?.error?.message ?? body?.message ?? message
      code = body?.error?.code
    } catch {
      // ignore parse errors
    }
    if (auth && response.status === 401 && token === getToken() && code === 'AUTH_SESSION_EXPIRED') {
      clearAuth()
      const { pathname, search } = window.location
      const next = pathname === '/change-password' ? examDestination(search) : pathname
      const login = new URL(authRoute('/login', next), window.location.origin)
      login.searchParams.set('expired', '1')
      window.location.replace(login.href)
    }
    throw new ApiError(message, response.status, code)
  }

  if (response.status === 204) {
    return { data: undefined as T, meta: { serverNow: '', requestId: '' } }
  }

  return response.json() as Promise<ApiResponse<T>>
}

export function newIdempotencyKey(): string {
  return crypto.randomUUID()
}
