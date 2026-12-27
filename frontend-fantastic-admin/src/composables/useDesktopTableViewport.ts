import type { TableInstance } from 'element-plus'
import type { Ref, WatchSource } from 'vue'
import { useEventListener, useResizeObserver } from '@vueuse/core'
import { computed, onActivated, onDeactivated, onScopeDispose, shallowRef, watch } from 'vue'

type ViewportTable = Pick<TableInstance, '$el' | 'setScrollTop'>

/** 只用于以一张结果表结尾的工作区。表头和分页可见，短表按内容自然收起。 */
export function useDesktopTableViewport(table: Readonly<Ref<ViewportTable | null | undefined>>, results: WatchSource<unknown>) {
  const element = computed<HTMLElement | undefined>(() => {
    const root = table.value?.$el
    return root instanceof HTMLElement ? root : undefined
  })
  const shell = computed(() => element.value?.closest<HTMLElement>('.mrr-page-shell'))
  // 标签栏可在外观抽屉内即时切换，表格和壳层可能只改变位置，尺寸保持不变。
  const topbar = computed(() => shell.value?.closest('.main-container')?.querySelector<HTMLElement>('.topbar-container'))
  // Element Plus 不会在 maxHeight 变成 undefined 时清掉旧的行内高度，用空串显式清除。
  const maxHeight = shallowRef<number | ''>('')
  const scrollable = shallowRef(false)
  let frame: number | undefined
  let active = true

  function measure() {
    frame = undefined
    const root = element.value
    const page = shell.value
    const main = page?.closest('main')
    if (!root?.isConnected || !page || !main || !root.offsetWidth) { return }

    // 从工作区总高度中减去表格自身，自动计入顶栏、换行筛选、摘要和实际页脚。
    // 还原到文档坐标，滚动页面不改变表格高度。
    const viewport = document.documentElement.clientHeight
    const occupied = page.getBoundingClientRect().bottom + window.scrollY - root.getBoundingClientRect().height
    const style = getComputedStyle(main)
    const room = Math.floor(viewport - occupied - Number.parseFloat(style.paddingBottom))
    // 至少保留表头和五行标准数据。紧凑主题的行高随设计令牌变化。
    const minHeight = Number.parseFloat(style.getPropertyValue('--mrr-table-header-height'))
      + 5 * Number.parseFloat(style.getPropertyValue('--mrr-table-row-height'))
    const height = page.clientWidth >= 1024 && viewport >= 680 && room >= minHeight ? room : ''
    if (height !== maxHeight.value) {
      maxHeight.value = height
      schedule()
    }
    const body = root.querySelector('.el-table__body-wrapper .el-scrollbar__wrap')
    scrollable.value = Boolean(height && body && body.scrollHeight > body.clientHeight + 1)
  }

  function schedule() {
    if (active && frame === undefined) { frame = requestAnimationFrame(measure) }
  }

  function pause() {
    active = false
    if (frame !== undefined) { cancelAnimationFrame(frame) }
    frame = undefined
  }

  useResizeObserver([element, shell, topbar], schedule, { box: 'border-box' })
  useEventListener('resize', schedule)
  onActivated(() => {
    active = true
    schedule()
  })
  onDeactivated(pause)
  onScopeDispose(pause)

  watch(results, () => {
    if (maxHeight.value) { table.value?.setScrollTop?.(0) }
    schedule()
  }, { flush: 'post' })

  return computed(() => ({
    maxHeight: maxHeight.value,
    scrollbarTabindex: scrollable.value ? 0 : undefined,
    scrollbarAlwaysOn: scrollable.value,
  }))
}
