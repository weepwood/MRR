import { afterEach, describe, expect, it, vi } from 'vitest'
import { isMotionEnabled, switchTiming } from '../motion-preference'

afterEach(() => {
  vi.unstubAllGlobals()
  document.documentElement.removeAttribute('data-motion')
})

describe('共享动效偏好', () => {
  it('正常偏好允许动效', () => {
    vi.stubGlobal('matchMedia', vi.fn(() => ({ matches: false })))
    expect(isMotionEnabled()).toBe(true)
  })

  it('系统减少动态效果优先于应用开关，且运行时变化立即生效', () => {
    document.documentElement.dataset.motion = 'on'
    const media = { matches: true }
    vi.stubGlobal('matchMedia', vi.fn(() => media))
    expect(isMotionEnabled()).toBe(false)
    media.matches = false
    expect(isMotionEnabled()).toBe(true)
  })

  it('应用关闭动效时始终关闭', () => {
    vi.stubGlobal('matchMedia', vi.fn(() => ({ matches: false })))
    document.documentElement.dataset.motion = 'off'
    expect(isMotionEnabled()).toBe(false)
  })
})

describe('切换动效读取实际元素的 CSS 令牌', () => {
  it('解析秒、毫秒与运行时禁用，缺失或无效时不播放', () => {
    vi.stubGlobal('matchMedia', vi.fn(() => ({ matches: false })))
    const control = document.createElement('div')
    document.body.append(control)
    try {
      control.style.setProperty('--mrr-ease-switch', 'ease-in-out')
      control.style.setProperty('--mrr-motion-move', '180ms')
      control.style.setProperty('--mrr-motion-overlay', '0.22s')
      expect(switchTiming(control, 'move')).toEqual({ duration: 180, easing: 'ease-in-out' })
      expect(switchTiming(control, 'overlay')).toEqual({ duration: 220, easing: 'ease-in-out' })
      for (const time of ['0ms', '1px', 'invalid', '']) {
        control.style.setProperty('--mrr-motion-overlay', time)
        expect(switchTiming(control, 'overlay')).toBeUndefined()
      }
      document.documentElement.dataset.motion = 'off'
      expect(switchTiming(control, 'move')).toBeUndefined()
    }
    finally {
      control.remove()
    }
  })
})
