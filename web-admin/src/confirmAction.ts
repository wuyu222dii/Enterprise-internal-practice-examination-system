// A native dialog traps focus and restores it to the trigger. Cancel is always first.
export function confirmAction(message: string, label: string) {
  return new Promise<boolean>(resolve => {
    const dialog = document.createElement('dialog')
    dialog.className = 'modal-card'
    dialog.setAttribute('aria-label', label)
    const title = document.createElement('h2')
    title.textContent = label
    const description = document.createElement('p')
    description.textContent = message
    const actions = document.createElement('div')
    actions.className = 'modal-actions'
    const cancel = document.createElement('button')
    cancel.textContent = '返回'
    cancel.onclick = () => dialog.close()
    const confirm = document.createElement('button')
    confirm.className = 'btn-danger'
    confirm.textContent = label
    confirm.onclick = () => dialog.close('confirmed')
    actions.append(cancel, confirm)
    dialog.append(title, description, actions)
    document.body.append(dialog)
    const dismiss = () => dialog.close()
    window.addEventListener('popstate', dismiss)
    dialog.onclose = () => {
      window.removeEventListener('popstate', dismiss)
      dialog.remove()
      resolve(dialog.returnValue === 'confirmed')
    }
    dialog.showModal()
  })
}
