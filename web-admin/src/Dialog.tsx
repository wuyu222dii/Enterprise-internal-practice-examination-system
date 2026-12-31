import { useLayoutEffect, useRef, type ReactNode } from 'react'

export default function Dialog({ label, children, onDismiss, busy, error }: {
  label: string, children: ReactNode, onDismiss: () => void, busy: boolean, error?: string
}) {
  const ref = useRef<HTMLDialogElement>(null)
  useLayoutEffect(() => {
    const modal = ref.current!
    modal.showModal()
    return () => modal.close()
  }, [])
  return (
    <dialog ref={ref} aria-label={label} className="modal-card" onCancel={e => {
      e.preventDefault()
      if (!busy) onDismiss()
    }}>
      {children}
      {error && <p role="alert" className="form-error">{error}</p>}
    </dialog>
  )
}
