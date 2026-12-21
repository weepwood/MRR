import { afterEach, expect, it, vi } from 'vitest'
import { effectScope, nextTick, ref } from 'vue'
import { useViewerImageShape } from '../useViewerImageShape'

afterEach(() => vi.unstubAllGlobals())

it('全屏探测切页或关闭时释放原图，缓存命中只登记一次', async () => {
  const probes: HTMLImageElement[] = []
  vi.stubGlobal('Image', class {
    constructor() {
      const image = document.createElement('img')
      Object.defineProperties(image, {
        complete: { value: probes.length === 1 },
        naturalWidth: { value: 400 },
        naturalHeight: { value: 1400 },
      })
      probes.push(image)
      return image
    }
  })
  const url = ref<string>()
  const record = vi.fn()
  const scope = effectScope()
  try {
    scope.run(() => useViewerImageShape(() => url.value, () => false, record))
    url.value = 'a'
    await nextTick()
    url.value = 'b'
    await nextTick()
    expect(probes[0].hasAttribute('src')).toBe(false)
    probes[0].dispatchEvent(new Event('load'))
    probes[1].dispatchEvent(new Event('load'))
    expect(record).toHaveBeenCalledExactlyOnceWith('b', 'tall')
    expect(probes[1].onload).toBeNull()
    url.value = 'c'
    await nextTick()
  }
  finally { scope.stop() }
  expect(probes[2].hasAttribute('src')).toBe(false)
})
