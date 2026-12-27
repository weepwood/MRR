import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, ref } from 'vue'
import { useTableDetailFocus } from '../MrrTableActions/useTableDetailFocus'

function mountRow() {
  vi.useFakeTimers()
  const visible = ref(false)
  const allowed = ref(true)
  const host = document.createElement('div')
  document.body.appendChild(host)
  const RowActions = defineComponent({
    setup: () => useTableDetailFocus(visible, () => allowed.value),
    template: '<div><button class="other" /><div class="mrr-table-actions"><button class="mrr-table-actions__button" /></div></div>',
  })
  const wrapper = mount(RowActions, { attachTo: host })
  const original = wrapper.get<HTMLButtonElement>('.mrr-table-actions__button').element
  const other = wrapper.get<HTMLButtonElement>('.other').element
  const replacement = original.cloneNode() as HTMLButtonElement
  original.focus()
  visible.value = true
  original.replaceWith(replacement)
  visible.value = false
  wrapper.vm.restore()
  return { wrapper, allowed, visible, replacement, other, host }
}

type Row = ReturnType<typeof mountRow>

describe('详情入口跨断点还焦', () => {
  let row: Row
  afterEach(() => {
    row.wrapper.unmount()
    row.host.remove()
    vi.restoreAllMocks()
    vi.useRealTimers()
  })

  it('弹窗释放焦点后只定位到同一行替换出来的操作', () => {
    row = mountRow()
    expect(document.activeElement).toBe(document.body)
    vi.advanceTimersToNextFrame()
    expect(document.activeElement).toBe(row.replacement)
  })

  it('chrome 还未移除已隐藏弹窗里的焦点时仍回到原行', () => {
    row = mountRow()
    const dialog = document.createElement('div')
    dialog.className = 'mrr-dialog-shell'
    dialog.tabIndex = -1
    row.host.appendChild(dialog)
    dialog.focus()
    dialog.hidden = true
    expect(document.activeElement).toBe(dialog)
    vi.advanceTimersToNextFrame()
    expect(document.activeElement).toBe(row.replacement)
  })

  it('关闭期间已切到其他控件时保留用户焦点', () => {
    row = mountRow()
    row.other.focus()
    vi.advanceTimersToNextFrame()
    expect(document.activeElement).toBe(row.other)
  })

  it.each<[string, (row: Row) => void]>([
    ['撤权', ({ allowed }) => { allowed.value = false }],
    ['更换记录', ({ replacement }) => { replacement.parentElement!.remove() }],
    ['禁用', ({ replacement }) => { replacement.disabled = true }],
    ['多个操作', ({ replacement }) => { replacement.after(replacement.cloneNode()) }],
    ['重新打开', ({ visible }) => { visible.value = true }],
    ['清除会话', ({ wrapper }) => { wrapper.vm.clear() }],
  ])('%s时不尝试聚焦旧行', (_, invalidate) => {
    row = mountRow()
    const focus = vi.spyOn(row.replacement, 'focus')
    invalidate(row)
    vi.advanceTimersToNextFrame()
    expect(focus).not.toHaveBeenCalled()
  })
})
