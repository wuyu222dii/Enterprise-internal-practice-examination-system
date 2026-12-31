import { useEffect, useRef, useState } from 'react'

type ReadPage = (signal: AbortSignal) => Promise<void>

// A new query is loading until its own read completes. Refresh always uses the current query.
export function usePageLoad(read: ReadPage) {
  const [completed, setCompleted] = useState<{ read: ReadPage } | null>(null)
  const refresh = useRef<(() => Promise<void>) | null>(null)

  useEffect(() => {
    let current: AbortController
    function start() {
      current?.abort()
      current = new AbortController()
      const { signal } = current
      return read(signal).finally(() => {
        if (!signal.aborted) setCompleted({ read })
      })
    }
    refresh.current = start
    void start()
    return () => {
      current.abort()
      refresh.current = null
    }
  }, [read])

  function reload() {
    if (!refresh.current) return
    setCompleted(null)
    return refresh.current()
  }

  return { loading: completed?.read !== read, reload }
}
