import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import ResponseTrendChart from '../components/ResponseTrendChart.vue'

describe('response trend chart', () => {
  it('日均耗时与图表区分无样本和实测零毫秒', () => {
    const data = [
      { bucket: '2026-07-01', requestCount: 0, errorCount: 0, frontendSampleCount: 1, serverDurationSampleCount: 0, avgClientDurationMs: 80, avgServerDurationMs: 0 },
      { bucket: '2026-07-02', requestCount: 1, errorCount: 0, frontendSampleCount: 0, serverDurationSampleCount: 1, avgClientDurationMs: 0, avgServerDurationMs: 0 },
      { bucket: '2026-07-03', requestCount: 1, errorCount: 0, frontendSampleCount: 1, serverDurationSampleCount: 0, avgClientDurationMs: 0, avgServerDurationMs: 0 },
    ]
    const wrapper = mount(ResponseTrendChart, {
      props: { data, clientSamples: 2 },
      global: { stubs: { MrrLineChart: true, MrrRequestHeatmap: true } },
    })
    expect(wrapper.get('.client-overview strong').text()).toBe('40 ms')
    expect(wrapper.get('.server-overview strong').text()).toBe('0 ms')
    expect(wrapper.getComponent({ name: 'MrrLineChart' }).props('series')).toMatchObject([
      { data: [80, '-', 0] },
      { data: ['-', 0, '-'] },
    ])
    const heatmap = wrapper.getComponent({ name: 'MrrRequestHeatmap' }).props('data')
    expect(heatmap[1].avgClientDurationMs).toBeUndefined()
    expect(heatmap[2].avgServerDurationMs).toBeUndefined()
    expect(heatmap[2].avgClientDurationMs).toBe(0)
  })

  it('omits the extra heatmap heading while keeping its accessible name', () => {
    const wrapper = mount(ResponseTrendChart, {
      props: { data: [] },
      global: {
        stubs: {
          MrrLineChart: true,
          MrrRequestHeatmap: true,
        },
      },
    })

    const heatmapSection = wrapper.find('.trend-section')

    expect(heatmapSection.attributes('aria-label')).toBe('每日请求热力图')
    expect(heatmapSection.find('.section-heading').exists()).toBe(false)
    expect(heatmapSection.text()).not.toContain('每日请求热力图')
    expect(heatmapSection.text()).not.toContain('一个方块代表一天，颜色越深表示当天请求数量越多')
    expect(heatmapSection.text()).not.toContain('最近 365 天')
  })
})
