import { useEffect, useRef, type ReactNode } from 'react'

/** 네이티브 dialog를 모달로 연다. 초점 가두기와 Esc는 브라우저가 처리한다. */
export function Modal({ title, role, onClose, children }: { title: string; role?: 'alertdialog'; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null)
  useEffect(() => {
    const dialog = ref.current
    if (dialog && !dialog.open) dialog.showModal()
    return () => dialog?.close()
  }, [])
  return (
    <dialog
      ref={ref}
      role={role}
      aria-label={title}
      className="modal"
      onCancel={(e) => {
        e.preventDefault()
        onClose()
      }}
    >
      <h2>{title}</h2>
      {children}
    </dialog>
  )
}
