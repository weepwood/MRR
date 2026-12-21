import type { Ref } from 'vue'
import { ref, watch } from 'vue'
import { useAdjacentImagePreload } from './useAdjacentImagePreload'

/** 单页阅读器按 URL 重建。返回旧页时，同一个 URL 的上次成功不能代表新实例已就绪。 */
export function usePreviewPreload(
  urls: () => string[],
  index: () => number,
  current: () => string | undefined,
  single: () => boolean,
  fullscreen: Ref<boolean>,
) {
  const readyUrl = ref('')
  function clearReady() {
    readyUrl.value = ''
  }
  function markReady(url: string) {
    if (single() && url === current()) { readyUrl.value = url }
  }
  watch([current, single], clearReady, { flush: 'sync' })
  useAdjacentImagePreload(urls, index, () =>
    single() && !fullscreen.value && !!readyUrl.value && readyUrl.value === current() && readyUrl.value === urls()[index()])
  return { clearReady, markReady }
}
