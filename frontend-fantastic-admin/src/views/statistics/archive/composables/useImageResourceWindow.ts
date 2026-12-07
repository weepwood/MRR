import type { Ref } from 'vue'
import { onBeforeUnmount, shallowRef, watch } from 'vue'

/**
 * Window the expensive image nodes, not the ordered card/page shells.
 * The latter retain keyboard targets, selection, geometry and scroll anchors.
 * Small dossiers keep native lazy loading to avoid needless observer churn.
 */
export function useImageResourceWindow(root: Ref<HTMLElement | null>, enabled: () => boolean, selector: string, margin = '400px') {
  const visible = shallowRef<Set<Element>>(new Set())
  let observer: IntersectionObserver | undefined
  let mutations: MutationObserver | undefined
  let observed = new Set<Element>()
  let generation = 0
  const supported = typeof IntersectionObserver !== 'undefined' && typeof MutationObserver !== 'undefined'
  function disconnect() {
    generation++
    observer?.disconnect()
    mutations?.disconnect()
    observer = undefined
    mutations = undefined
    observed = new Set()
    visible.value = new Set()
  }
  function sync() {
    if (!root.value || !observer) { return }
    const next = new Set(root.value.querySelectorAll(selector))
    const active = new Set(visible.value)
    let changed = false
    for (const el of observed) {
      if (!next.has(el)) {
        observer.unobserve(el)
        if (active.delete(el)) { changed = true }
      }
    }
    for (const el of next) {
      if (!observed.has(el)) { observer.observe(el) }
    }
    observed = next
    if (changed) { visible.value = active }
  }
  watch([root, enabled], ([container, active]) => {
    disconnect()
    if (!container || !active || !supported) { return }
    const epoch = generation
    observer = new IntersectionObserver((entries) => {
      if (epoch !== generation) { return }
      const next = new Set(visible.value)
      let changed = false
      for (const entry of entries) {
        if (!observed.has(entry.target)) { continue }
        if (entry.isIntersecting) {
          if (!next.has(entry.target)) { next.add(entry.target); changed = true }
        }
        else if (next.delete(entry.target)) { changed = true }
      }
      if (changed) { visible.value = next }
    }, { root: container, rootMargin: margin })
    sync()
    // Watch only shell additions/removals, not mounting the image within one.
    mutations = new MutationObserver((records) => {
      if (epoch !== generation) { return }
      if (records.some(record => [...record.addedNodes, ...record.removedNodes].some(node => node instanceof Element && (node.matches(selector) || node.querySelector(selector))))) { sync() }
    })
    mutations.observe(container, { childList: true, subtree: true })
  }, { flush: 'post', immediate: true })
  onBeforeUnmount(disconnect)
  return (element: HTMLElement | null | undefined) => !enabled() || !supported || (!!element && visible.value.has(element))
}
