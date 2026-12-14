import { afterEach, expect, it, vi } from 'vitest'
import { effectScope, nextTick, ref } from 'vue'
import { useInitialTableLayout } from '../useInitialTableLayout'
import { useLayoutWidth } from '../useLayoutWidth'

const measured = ref(0)
vi.mock('@vueuse/core', () => ({ useElementSize: () => ({ width: measured }) }))

afterEach(() => { vi.unstubAllGlobals() })

it('连续宽度通知只在下一帧发布最新值，离页取消未执行的帧', async () => {
  const schedule = vi.fn((_callback: FrameRequestCallback) => 42)
  const cancel = vi.fn()
  vi.stubGlobal('requestAnimationFrame', schedule)
  vi.stubGlobal('cancelAnimationFrame', cancel)
  const scope = effectScope()
  const width = scope.run(() => useLayoutWidth(ref<HTMLElement>()))!
  measured.value = 820
  await nextTick()
  measured.value = 320
  await nextTick()
  expect(schedule).toHaveBeenCalledOnce()
  expect(width.value).toBe(0)
  schedule.mock.calls[0][0](0)
  expect(width.value).toBe(320)
  measured.value = 900
  await nextTick()
  expect(schedule).toHaveBeenCalledTimes(2)
  scope.stop()
  expect(cancel).toHaveBeenCalledWith(42)
  expect(width.value).toBe(320)
})

it('表格替换后只对仍挂载的实例执行初始排版', async () => {
  const scope = effectScope()
  const table = ref<{ doLayout: () => void } | null>(null)
  scope.run(() => useInitialTableLayout(table))
  const oldLayout = vi.fn()
  const currentLayout = vi.fn()
  table.value = { doLayout: oldLayout }
  await nextTick()
  table.value = { doLayout: currentLayout }
  await nextTick()
  await nextTick()
  await nextTick()
  expect(oldLayout).not.toHaveBeenCalled()
  expect(currentLayout).toHaveBeenCalledOnce()
  scope.stop()
})
