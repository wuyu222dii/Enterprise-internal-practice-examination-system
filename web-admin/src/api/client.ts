export const API_BASE =
  import.meta.env.VITE_API_BASE || (import.meta.env.DEV ? 'http://localhost:8088/api/v1' : '/api/v1')
const TOKEN_KEY = 'exam_admin_token'
const SESSION_KEY = 'exam_admin_session'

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

function clearAuth() {
  localStorage.removeItem(TOKEN_KEY)
  localStorage.removeItem(SESSION_KEY)
}

export function logout() {
  const token = getToken()
  clearAuth()
  if (!token) return
  // Local logout must also work if the network is down.
  void apiFetch('/auth/logout', {
    method: 'POST', auth: false, keepalive: true, headers: { Authorization: `Bearer ${token}` },
  }).catch(() => {})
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

  constructor(message: string, status: number) {
    super(message)
    this.status = status
  }
}

type ApiOptions = RequestInit & { auth?: boolean }

async function request(path: string, options: ApiOptions = {}): Promise<Response> {
  const { auth = true, ...fetchOptions } = options
  const token = getToken()
  const headers = new Headers(fetchOptions.headers)
  if (!headers.has('Content-Type') && fetchOptions.body && !(fetchOptions.body instanceof FormData)) {
    headers.set('Content-Type', 'application/json')
  }
  if (auth && token) {
    headers.set('Authorization', `Bearer ${token}`)
  }

  const response = await fetch(`${API_BASE}${path}`, { ...fetchOptions, headers })

  if (auth && token !== getToken()) throw new ApiError('登录账号已变更', 401)
  if (!response.ok) {
    let message = `请求失败 (${response.status})`
    try {
      const body = await response.json()
      message = body?.error?.message ?? body?.message ?? message
      if (auth && body?.error?.code === 'AUTH_SESSION_EXPIRED' && token === getToken()) {
        clearAuth()
        window.location.replace('/login?expired=1')
      }
    } catch {
      // ignore parse errors
    }
    throw new ApiError(message, response.status)
  }

  return response
}

export async function apiFetch<T>(path: string, options: ApiOptions = {}): Promise<ApiResponse<T>> {
  const token = getToken()
  const response = await request(path, options)
  if (response.status === 204) {
    return { data: undefined as T, meta: { serverNow: '', requestId: '' } }
  }

  const result = await response.json() as ApiResponse<T>
  if (options.auth !== false && token !== getToken()) throw new ApiError('登录账号已变更', 401)
  return result
}

export async function apiDownload(path: string, filename: string, signal?: AbortSignal): Promise<void> {
  const token = getToken()
  const response = await request(path, { signal })
  const blob = await response.blob()
  if (token !== getToken()) throw new ApiError('登录账号已变更', 401)
  const url = URL.createObjectURL(blob)
  const anchor = document.createElement('a')
  anchor.href = url
  anchor.download = filename
  anchor.click()
  URL.revokeObjectURL(url)
}
