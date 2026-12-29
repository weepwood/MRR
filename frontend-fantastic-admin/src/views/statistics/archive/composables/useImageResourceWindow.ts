import type { Ref } from 'vue'
import { onBeforeUnmount, shallowReactive, shallowRef, watch } from 'vue'

/** 保留有序的页面和卡片外壳，仅挂载接近视口的原图。小档案使用浏览器原生懒加载。 */
export function useImageResourceWindow(root: Ref<HTMLElement | null>, enabled: () => boolean, selector: string, margin = '400px') {
  // 按元素追踪可见性，每个观察器独占一个集合。仅清空旧集合时，Vue 的依赖键仍可能保留离屏卡片。
  const viewport = shallowRef<Set<Element>>()
  const supported = typeof IntersectionObserver !== 'undefined' && typeof MutationObserver !== 'undefined'

  const stop = watch([root, enabled], ([container, active], _, onCleanup) => {
    if (!container || !active || !supported) { return }
    const visible = shallowReactive(new Set<Element>())
    viewport.value = visible
    let current = true
    const observed = new Set<Element>()
    const observer = new IntersectionObserver((entries) => {
      if (!current) { return }
      for (const entry of entries) {
        if (!observed.has(entry.target)) { continue }
        if (entry.isIntersecting) { visible.add(entry.target) }
        else { visible.delete(entry.target) }
      }
    }, { root: container, rootMargin: margin })

    function observe(element: Element) {
      if (observed.has(element)) { return }
      observed.add(element)
      observer.observe(element)
    }
    container.querySelectorAll(selector).forEach(observe)

    // 只处理新增和移除的子树。同一批内移动的卡片按最终归属判断，避免先卸载再加载。
    const mutations = new MutationObserver((records) => {
      if (!current) { return }
      const changed = new Set<Element>()
      function collect(node: Node) {
        if (!(node instanceof Element)) { return }
        if (node.matches(selector)) { changed.add(node) }
        else if (node.childElementCount) { node.querySelectorAll(selector).forEach(el => changed.add(el)) }
      }
      for (const record of records) {
        record.addedNodes.forEach(collect)
        record.removedNodes.forEach(collect)
      }
      for (const element of changed) {
        if (container.contains(element)) { observe(element) }
        else if (observed.delete(element)) {
          observer.unobserve(element)
          visible.delete(element)
        }
      }
    })
    mutations.observe(container, { childList: true, subtree: true })
    onCleanup(() => {
      current = false
      mutations.disconnect()
      observer.disconnect()
      observed.clear()
      viewport.value = undefined
    })
  }, { flush: 'post', immediate: true })
  onBeforeUnmount(stop)
  return (element: HTMLElement | null | undefined) => !enabled() || !supported || (!!element && viewport.value?.has(element) === true)
}
