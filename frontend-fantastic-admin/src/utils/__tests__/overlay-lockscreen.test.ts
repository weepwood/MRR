// Regression of the installed version-scoped Element Plus patch, not a mock
// reimplementation of the ownership algorithm.
import { useLockscreen } from 'element-plus'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope, nextTick, ref } from 'vue'

const hidden = 'el-popup-parent--hidden'
const scopes: ReturnType<typeof effectScope>[] = []

function holder(initial = false) {
  const scope = effectScope()
  scopes.push(scope)
  const visible = ref(initial)
  scope.run(() => useLockscreen(visible))
  return { scope, visible }
}

async function change(visible: ReturnType<typeof ref<boolean>>, value: boolean) {
  visible.value = value
  await nextTick()
}

describe('element Plus shared overlay lock ownership', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    document.body.classList.remove(hidden)
    document.body.style.cssText = 'width: 73%; overflow-y: scroll'
    // Simulate a classic 15px scrollbar, including on overlay-scrollbar hosts.
    vi.spyOn(HTMLElement.prototype, 'offsetWidth', 'get').mockImplementation(function (this: HTMLElement) {
      return this.style.width === '100px' ? 100 : this.style.width === '100%' ? 85 : 0
    })
  })

  afterEach(() => {
    for (const scope of scopes.splice(0)) { scope.stop() }
    vi.runOnlyPendingTimers()
    vi.useRealTimers()
    vi.restoreAllMocks()
    document.body.classList.remove(hidden)
    document.body.removeAttribute('style')
  })

  it('cancels the pending release on reopen and restores the original width', async () => {
    const { visible } = holder()
    await change(visible, true)
    expect(document.body.classList.contains(hidden)).toBe(true)
    expect(document.body.style.width).toBe('calc(100% - 15px)')
    await change(visible, false)
    await vi.advanceTimersByTimeAsync(35)
    await change(visible, true)
    await vi.advanceTimersByTimeAsync(400)
    expect(document.body.classList.contains(hidden)).toBe(true)
    await change(visible, false)
    await vi.advanceTimersByTimeAsync(200)
    expect(document.body.classList.contains(hidden)).toBe(false)
    expect(document.body.style.width).toBe('73%')
  })

  it.each([true, false])('keeps a shared lock until the final owner releases (first owner closes first: %s)', async (firstClosesFirst) => {
    const first = holder(true)
    const second = holder(true)
    const [closing, remaining] = firstClosesFirst ? [first, second] : [second, first]
    await change(closing.visible, false)
    await vi.advanceTimersByTimeAsync(250)
    expect(document.body.classList.contains(hidden)).toBe(true)
    expect(document.body.style.width).toBe('calc(100% - 15px)')
    await change(remaining.visible, false)
    await vi.advanceTimersByTimeAsync(200)
    expect(document.body.classList.contains(hidden)).toBe(false)
    expect(document.body.style.width).toBe('73%')
  })

  it('disposes a pending owner once and does not release a newer lock', async () => {
    const first = holder(true)
    await change(first.visible, false)
    const second = holder(true)
    first.scope.stop()
    await vi.advanceTimersByTimeAsync(400)
    expect(document.body.classList.contains(hidden)).toBe(true)
    second.scope.stop()
    expect(document.body.classList.contains(hidden)).toBe(false)
    expect(document.body.style.width).toBe('73%')
  })

  it('does not touch a pre-existing lock or width that the hook does not own', () => {
    document.body.classList.add(hidden)
    const { scope } = holder(true)
    expect(document.body.style.width).toBe('73%')
    scope.stop()
    expect(document.body.classList.contains(hidden)).toBe(true)
    expect(document.body.style.width).toBe('73%')
  })

  it('restores an empty inline width when the last scope is disposed', () => {
    document.body.style.removeProperty('width')
    const { scope } = holder(true)
    expect(document.body.style.width).toBe('calc(100% - 15px)')
    scope.stop()
    expect(document.body.style.width).toBe('')
    expect(document.body.classList.contains(hidden)).toBe(false)
  })
})
