import type { SelectionIntent } from '../composables/useSelection'

/**
 * Dedicated image-selection controls use Enter for explicit intent and
 * retain Space as their accessible checkbox/button toggle.
 */
export function handleSelectionControlKey(event: KeyboardEvent, apply: (intent: SelectionIntent) => void) {
  if (event.key !== 'Enter' && event.key !== ' ') { return }
  if (event.isComposing || event.ctrlKey || event.metaKey || event.altKey) { return }
  event.preventDefault()
  event.stopPropagation()
  if (event.repeat) { return }
  apply(event.key === ' ' ? 'toggle' : event.shiftKey ? 'deselect' : 'select')
}
