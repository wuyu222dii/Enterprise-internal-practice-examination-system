import { useLayoutEffect, useRef, type ReactNode } from 'react'

export default function ConfirmDialog({ title, onCancel, children }: {
  title: string
  onCancel: () => void
  children: ReactNode
}) {
  const ref = useRef<HTMLDialogElement>(null)
  useLayoutEffect(() => {
    const dialog = ref.current!
    dialog.showModal()
    return () => dialog.close()
  }, [])

  return (
    <dialog ref={ref} aria-labelledby="confirm-title" onCancel={(event) => {
      event.preventDefault()
      onCancel()
    }}>
      <h2 id="confirm-title">{title}</h2>
      {children}
    </dialog>
  )
}
