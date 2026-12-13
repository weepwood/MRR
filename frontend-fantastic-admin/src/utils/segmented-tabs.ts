/**
 * Shared Home/End navigation for content tablists, regardless of appearance.
 * Native arrow navigation remains owned by Element Plus.
 */
export function handleContentTabKey(event: KeyboardEvent) {
  if (event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey || (event.key !== 'Home' && event.key !== 'End')) { return }
  if (!(event.target instanceof HTMLElement) || event.target.getAttribute('role') !== 'tab') { return }
  const tablist = event.target.closest('[role="tablist"]')
  if (!tablist) { return }
  const tabs = Array.from(tablist.querySelectorAll<HTMLElement>('[role="tab"]:not(.is-disabled):not([aria-disabled="true"])'))
  const ownedTabs = tabs.filter(tab => tab.closest('[role="tablist"]') === tablist)
  const target = event.key === 'Home' ? ownedTabs[0] : ownedTabs[ownedTabs.length - 1]
  if (!target) { return }
  event.preventDefault()
  event.stopPropagation()
  target.focus({ preventScroll: true })
  target.click()
}
