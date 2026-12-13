import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import MrrRequestHeatmap from '../MrrRequestHeatmap.vue'

describe('mrr request heatmap month labels', () => {
  afterEach(() => {
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  it('keeps every month label on the month header row', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date(2026, 9, 25, 12))

    const wrapper = mount(MrrRequestHeatmap, { props: { data: [] } })
    const labels = wrapper.findAll('.month-labels span')

    expect(labels).toHaveLength(12)
    expect(labels.every(label => label.element.style.gridRowStart === '1')).toBe(true)

    wrapper.unmount()
  })

  it('hides a partial first month when it shares a week column with the next month', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date(2026, 9, 25, 12))

    const wrapper = mount(MrrRequestHeatmap, { props: { data: [] } })
    const labels = wrapper.findAll('.month-labels span')

    expect(labels).toHaveLength(12)
    expect(labels[0].text()).toBe('11月')
    expect(labels[0].element.style.gridColumnStart).toBe('1')

    wrapper.unmount()
  })

  it('avoids overlapping adjacent month labels for a short first month', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date(2026, 10, 26, 12))
    const wrapper = mount(MrrRequestHeatmap, { props: { data: [] } })
    const columns = wrapper.findAll('.month-labels span').map(label => Number(label.element.style.gridColumnStart))
    expect(columns.every((column, index) => index === 0 || (column - columns[index - 1]) * 14 >= 36)).toBe(true)
    wrapper.unmount()
  })

  it('shows the recent day range after the request total in the summary', () => {
    const wrapper = mount(MrrRequestHeatmap, { props: { data: [] } })
    const summary = wrapper.find('.heatmap-summary')

    expect(summary.find('strong').text()).toBe('0 次请求')
    expect(summary.find('span').text()).toBe('最近 365 天 · 0 天有请求记录')
    expect(summary.element.firstElementChild?.tagName).toBe('STRONG')

    wrapper.unmount()
  })

  it('keeps a partial last week aligned and refreshes memoized labels on data changes', async () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date(2026, 10, 1, 12))
    const wrapper = mount(MrrRequestHeatmap, { props: { data: [], fitWidth: true } })
    const labels = wrapper.findAll('.month-labels span')
    const last = labels[labels.length - 1]
    expect(last.text()).toBe('11月')
    expect(last.element.style.gridColumnStart).toBe('53')
    expect(last.element.style.justifySelf).toBe('end')
    expect(wrapper.findAll('.is-outside')).toHaveLength(6)
    expect(wrapper.findAll('button.heatmap-cell')).toHaveLength(365)

    await wrapper.setProps({ data: [{ date: '2026-11-01', total: 42, error: 2 }] })
    const today = wrapper.findAll('button.heatmap-cell')[364]
    expect(today.attributes('aria-label')).toContain('请求 42 次，错误 2 次')
    expect(today.classes()).toContain('level-4')
    wrapper.unmount()
  })

  it('coalesces rapid hover updates to the last day in one animation frame', async () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date(2026, 9, 25, 12))
    const frames: FrameRequestCallback[] = []
    vi.stubGlobal('requestAnimationFrame', vi.fn((callback: FrameRequestCallback) => {
      frames.push(callback)
      return frames.length
    }))
    vi.stubGlobal('cancelAnimationFrame', vi.fn())

    const wrapper = mount(MrrRequestHeatmap, { props: { data: [] } })
    const cells = wrapper.findAll('button.heatmap-cell')
    const firstCellRect = vi.spyOn(cells[0].element, 'getBoundingClientRect')
    const lastCellRect = vi.spyOn(cells[1].element, 'getBoundingClientRect')

    await cells[0].trigger('pointerenter')
    await cells[1].trigger('pointerenter')

    expect(frames).toHaveLength(1)
    expect(firstCellRect).not.toHaveBeenCalled()
    expect(lastCellRect).not.toHaveBeenCalled()
    expect(document.body.querySelector('.heatmap-tooltip')).toBeNull()

    const dateSpy = vi.spyOn(Date.prototype, 'toLocaleDateString')
    frames[0](0)
    await nextTick()

    const formatCalls = dateSpy.mock.calls.length
    dateSpy.mockRestore()
    expect(formatCalls).toBe(1)
    expect(firstCellRect).not.toHaveBeenCalled()
    expect(lastCellRect).toHaveBeenCalledTimes(1)
    expect(document.body.querySelector('.heatmap-tooltip')?.textContent).toContain('2025年10月27日')
    expect(document.body.querySelector('.heatmap-tooltip')?.getAttribute('style')).toContain('translate3d')

    wrapper.unmount()
  })
})
