import { mount } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { defineComponent, h, nextTick, onMounted, ref } from 'vue'
import { keepToolbarOpen, useToolbarAutoHide } from './useToolbarAutoHide'

const dragging = ref(false)
const held = ref(false)
const collapsed = ref(false)
const show = vi.fn()
const Child = defineComponent({
  setup() {
    keepToolbarOpen(() => held.value)
    return () => h('button', '选择分类')
  },
})
function render() {
  return mount(defineComponent({
    setup() {
      const bar = ref<HTMLElement>()
      const { bindAutoHide } = useToolbarAutoHide(ref(true), collapsed, dragging, (visible) => {
        show(visible)
        collapsed.value = !visible
      })
      onMounted(() => bindAutoHide(bar.value!))
      return () => h('nav', { ref: bar }, [h(Child)])
    },
  }), { attachTo: document.body })
}
let wrapper: ReturnType<typeof render>
function pointer(target: Element, event: string, pointerType = 'mouse') {
  target.dispatchEvent(Object.assign(new Event(event, { bubbles: true }), { pointerType, buttons: 0 }))
}
beforeEach(() => {
  vi.useFakeTimers()
  dragging.value = held.value = collapsed.value = false
  show.mockClear()
  wrapper = render()
})
afterEach(() => {
  wrapper.unmount()
  vi.useRealTimers()
})

it('does not expand on a pass through and cancels hover timers on unmount', () => {
  collapsed.value = true
  pointer(wrapper.element, 'pointerenter')
  vi.advanceTimersByTime(99)
  pointer(wrapper.element, 'pointerleave')
  vi.advanceTimersByTime(250)
  expect(show).not.toHaveBeenCalled()
  pointer(wrapper.element, 'pointerenter')
  vi.advanceTimersByTime(100)
  expect(show).toHaveBeenCalledWith(true)
  pointer(wrapper.element, 'pointerleave')
  wrapper.unmount()
  vi.advanceTimersByTime(220)
  expect(show).toHaveBeenCalledOnce()
})

it('holds open for a detached panel or drag and rechecks both before hiding', async () => {
  held.value = true
  await nextTick()
  pointer(wrapper.element, 'pointerleave')
  vi.advanceTimersByTime(250)
  held.value = false
  dragging.value = true
  await nextTick()
  vi.advanceTimersByTime(250)
  expect(show).not.toHaveBeenCalled()
  dragging.value = false
  await nextTick()
  vi.advanceTimersByTime(219)
  expect(show).not.toHaveBeenCalled()
  vi.advanceTimersByTime(1)
  expect(show).toHaveBeenCalledWith(false)
})

it('keeps touch controls visible until the next outside tap', () => {
  pointer(wrapper.get('button').element, 'pointerdown', 'touch')
  pointer(wrapper.element, 'pointerleave', 'touch')
  vi.advanceTimersByTime(250)
  expect(show).not.toHaveBeenCalled()
  pointer(document.body, 'pointerdown', 'touch')
  vi.advanceTimersByTime(220)
  expect(show).toHaveBeenCalledWith(false)
})

it('keeps keyboard focus inside the toolbar until focus leaves', () => {
  const button = wrapper.get('button').element as HTMLButtonElement
  button.focus()
  button.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', bubbles: true }))
  pointer(wrapper.element, 'pointerleave')
  vi.advanceTimersByTime(220)
  expect(show).not.toHaveBeenCalled()
  button.blur()
  vi.advanceTimersByTime(220)
  expect(show).toHaveBeenCalledWith(false)
})
