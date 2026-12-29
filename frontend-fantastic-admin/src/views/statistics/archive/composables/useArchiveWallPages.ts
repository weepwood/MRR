import type { Ref } from 'vue'
import type { GalleryImage } from '../types'
import { computed, ref, watch } from 'vue'

const INITIAL_VISIBLE_COUNT = 60
const LOAD_MORE_COUNT = 40

export function useArchiveWallPages(
  root: Ref<HTMLElement | null>,
  loadSentinel: Ref<HTMLElement | null>,
  props: { images: GalleryImage[], selectedIndex: number },
) {
  const visibleCount = ref(0)
  const displayedImages = computed(() => props.images.slice(0, visibleCount.value))

  function ensureVisible(index: number) {
    if (index >= visibleCount.value) {
      visibleCount.value = Math.min(props.images.length, index + LOAD_MORE_COUNT)
    }
  }
  watch(() => props.images, () => {
    visibleCount.value = Math.max(INITIAL_VISIBLE_COUNT, props.selectedIndex + 1)
  }, { immediate: true })

  // 每一批只允许当前容器的哨兵推进一次。断开观察后，已排队的通知仍可能到达。
  // 虚拟网格没有哨兵，远距定位时无需为它切出整段图片数组。
  const observedBatch = computed(() => loadSentinel.value && displayedImages.value)
  watch([root, loadSentinel, observedBatch], ([container, sentinel, batch], _, onCleanup) => {
    if (!container || !sentinel || !batch || typeof IntersectionObserver === 'undefined') { return }
    let active = true
    const observer = new IntersectionObserver((entries) => {
      if (!active || batch !== displayedImages.value || !entries.some(entry => entry.isIntersecting)) { return }
      active = false
      ensureVisible(batch.length)
    }, { root: container, rootMargin: '320px 0px' })
    observer.observe(sentinel)
    onCleanup(() => {
      active = false
      observer.disconnect()
    })
  }, { flush: 'post' })

  return { displayedImages, ensureVisible }
}
