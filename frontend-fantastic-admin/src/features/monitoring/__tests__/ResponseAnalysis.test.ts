import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, KeepAlive, nextTick, ref } from 'vue'
import ResponseAnalysisSection from '../ResponseAnalysis.vue'

const { getResponseMetricAnalysis } = vi.hoisted(() => ({
  getResponseMetricAnalysis: vi.fn(),
}))

vi.mock('@/api/modules/response-metrics', () => ({
  getResponseMetricAnalysis,
}))

const analysisData = {
  overview: {
    totalRequests: 120,
    successRate: 98.5,
    p95ClientDurationMs: 320.4,
    avgServerDurationMs: 88.2,
  },
  trend: [
    { bucket: '2026-07-12', requestCount: 50, errorCount: 1, avgClientDurationMs: 180, avgServerDurationMs: 70 },
    { bucket: '2026-07-13', requestCount: 70, errorCount: 1, avgClientDurationMs: 220, avgServerDurationMs: 92 },
  ],
  slowEndpoints: [
    {
      routePattern: '/api/v1/statistics/summary',
      method: 'GET',
      requestCount: 20,
      errorCount: 1,
      avgClientDurationMs: 250,
      p95ClientDurationMs: 420,
      avgServerDurationMs: 80,
    },
  ],
}

// 布尔 stub 仍会调用异步组件的加载器，可能在用例结束后才导入图表依赖。
const trendStub = { props: ['data'], template: '<div class="response-trend-chart">{{ data.length }}</div>' }

function mountPage(chartErrorHandler?: (error: unknown) => void) {
  return mount(ResponseAnalysisSection, {
    global: {
      config: chartErrorHandler ? { errorHandler: chartErrorHandler } : {},
      directives: {
        loading: {},
      },
      stubs: {
        'FaIcon': true,
        'MrrTooltip': true,
        'el-alert': true,
        'el-button': { emits: ['click'], template: '<button @click="$emit(\'click\')"><slot /></button>' },
        'el-card': { template: '<section class="el-card"><slot name="header" /><slot /></section>' },
        'el-empty': { props: ['description'], template: '<div class="el-empty">{{ description }}</div>' },
        'el-icon': { template: '<i><slot /></i>' },
        'el-option': true,
        'el-table': { props: ['data'], template: '<div class="el-table"><div v-for="row in data" :key="row.routePattern" class="slow-row">{{ row.method }} {{ row.routePattern }}</div><slot /></div>' },
        'el-table-column': true,
        'ResponseTrendChart': chartErrorHandler ? false : trendStub,
      },
    },
  })
}

describe('responseAnalysisSection', () => {
  beforeEach(() => {
    getResponseMetricAnalysis.mockReset()
  })

  it('loads the default 365-day range and renders overview, trend, and slow endpoints', async () => {
    getResponseMetricAnalysis.mockResolvedValue({ code: 200, data: analysisData })
    const wrapper = mountPage()
    await flushPromises()

    expect(getResponseMetricAnalysis).toHaveBeenCalledWith(365, expect.any(AbortSignal))
    expect(wrapper.text()).toContain('120')
    expect(wrapper.text()).toContain('98.5%')
    expect(wrapper.text()).toContain('320.4 ms')
    expect(wrapper.text()).toContain('88.2 ms')
    expect(wrapper.find('.response-trend-chart').text()).toBe('2')
    expect(wrapper.text()).toContain('GET /api/v1/statistics/summary')
  })

  it('趋势组件慢加载或失败时保留摘要和排名，重试只加载图表', async () => {
    const pending = Promise.withResolvers<void>()
    const error = vi.fn()
    getResponseMetricAnalysis.mockResolvedValue({ data: analysisData })
    vi.doMock('../components/ResponseTrendChart.vue', async () => {
      await pending.promise
      throw new Error('synthetic chunk failure')
    })
    const wrapper = mountPage(error)
    try {
      await flushPromises()
      expect(wrapper.findAll('.response-summary dd')).toHaveLength(4)
      expect(wrapper.get('[role="status"][aria-label="响应趋势图加载中"]').attributes('aria-busy')).toBe('true')
      expect(wrapper.get('.slow-row').text()).toContain('GET /api/v1/statistics/summary')
      pending.resolve()
      await vi.dynamicImportSettled()
      expect(error).toHaveBeenCalledTimes(1)
      expect(wrapper.get('[role="alert"]').text()).toContain('趋势图加载失败')
      expect(wrapper.text()).not.toContain('synthetic chunk failure')
      expect(wrapper.get('.slow-row').text()).toContain('GET /api/v1/statistics/summary')
      vi.doMock('../components/ResponseTrendChart.vue', () => ({
        __esModule: true,
        default: { props: ['data'], template: '<p class="loaded-chart">{{ data[0].bucket }}</p>' },
      }))
      await wrapper.get('[role="alert"] button').trigger('click')
      await vi.dynamicImportSettled()
      expect(error).toHaveBeenCalledTimes(1)
      expect(wrapper.get('.loaded-chart').text()).toBe('2026-07-12')
      expect(wrapper.find('[role="alert"]').exists()).toBe(false)
      expect(wrapper.find('[aria-label="响应趋势图加载中"]').exists()).toBe(false)
      expect(getResponseMetricAnalysis).toHaveBeenCalledTimes(1)
    }
    finally {
      pending.resolve()
      wrapper.unmount()
      vi.doUnmock('../components/ResponseTrendChart.vue')
    }
  })

  it('does not start a second annual request while the first is pending', async () => {
    const pending = Promise.withResolvers<{ data: typeof analysisData }>()
    getResponseMetricAnalysis.mockReturnValue(pending.promise)
    const wrapper = mountPage()
    await wrapper.get('button').trigger('click')
    expect(getResponseMetricAnalysis).toHaveBeenCalledTimes(1)
    pending.resolve({ data: analysisData })
    await flushPromises()
    expect(wrapper.findAll('.response-summary dd')).toHaveLength(4)
    expect(wrapper.find('h1').exists()).toBe(false)
  })

  it('shows an empty state when no response metrics exist', async () => {
    getResponseMetricAnalysis.mockResolvedValue({
      code: 200,
      data: { overview: { totalRequests: 0 }, trend: [], slowEndpoints: [] },
    })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('暂无响应指标数据')
  })

  it('keeps frontend-only metrics visible while server logs are still flushing', async () => {
    getResponseMetricAnalysis.mockResolvedValue({
      code: 200,
      data: {
        overview: { totalRequests: 0, frontendSampleCount: 1 },
        trend: [],
        slowEndpoints: [{ ...analysisData.slowEndpoints[0], requestCount: 1 }],
      },
    })
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).not.toContain('暂无响应指标数据')
    expect(wrapper.text()).toContain('GET /api/v1/statistics/summary')
  })

  it('does not invent server success or duration without server logs', async () => {
    getResponseMetricAnalysis.mockResolvedValue({ data: {
      ...analysisData,
      overview: { totalRequests: 0, frontendSampleCount: 2, successRate: 0, avgServerDurationMs: 0, p95ClientDurationMs: 120 },
    } })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.findAll('.response-summary dd').map(node => node.text())).toEqual(['0', '—', '120 ms', '—'])
  })

  it('保留 HTTP 统计并隐藏缺少耗时的服务端均值', async () => {
    getResponseMetricAnalysis.mockResolvedValueOnce({ data: {
      ...analysisData,
      overview: { totalRequests: 1, frontendSampleCount: 0, serverDurationSampleCount: 0, successRate: 100, avgServerDurationMs: 0 },
    } })
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.findAll('.response-summary dd').map(node => node.text())).toEqual(['1', '100%', '—', '—'])
  })

  it('distinguishes a missing client sample from a recorded zero and keeps the last good snapshot', async () => {
    getResponseMetricAnalysis.mockResolvedValueOnce({ data: {
      ...analysisData,
      overview: { totalRequests: 1, frontendSampleCount: 0, successRate: 0, avgServerDurationMs: 0, p95ClientDurationMs: 0 },
    } }).mockResolvedValueOnce({ data: null })
    const wrapper = mountPage()
    await flushPromises()
    const values = () => wrapper.findAll('.response-summary dd').map(node => node.text())
    expect(values()).toEqual(['1', '0%', '—', '0 ms'])
    await wrapper.findAll('button').find(btn => btn.text().includes('刷新分析'))!.trigger('click')
    await flushPromises()
    expect(values()).toEqual(['1', '0%', '—', '0 ms'])
    expect(wrapper.find('el-alert-stub').exists()).toBe(true)
  })

  it('shows an error state when loading fails', async () => {
    getResponseMetricAnalysis.mockRejectedValue(new Error('request failed'))
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('响应分析数据加载失败')
  })
})

it('响应分析停用时取消读取，激活只恢复一次，迟到结果不覆盖新数据', async () => {
  let resolve!: (value: unknown) => void
  getResponseMetricAnalysis.mockReset()
    .mockReturnValueOnce(new Promise((done) => { resolve = done }))
    .mockResolvedValueOnce({ data: analysisData })
  const visible = ref(true)
  const wrapper = mount(defineComponent({
    setup: () => () => h(KeepAlive, () => visible.value ? h(ResponseAnalysisSection) : null),
  }), { global: { stubs: { 'ResponseTrendChart': trendStub, 'el-table': true, 'el-table-column': true, 'el-button': true }, directives: { loading: () => {} } } })
  try {
    expect(getResponseMetricAnalysis).toHaveBeenCalledTimes(1)
    const signal = getResponseMetricAnalysis.mock.calls[0][1]
    visible.value = false
    await nextTick()
    expect(signal?.aborted).toBe(true)
    visible.value = true
    await flushPromises()
    expect(getResponseMetricAnalysis).toHaveBeenCalledTimes(2)
    resolve({ data: { ...analysisData, overview: { totalRequests: 999 } } })
    await flushPromises()
    expect(wrapper.text()).toContain('120')
    expect(wrapper.text()).not.toContain('999')
  }
  finally { wrapper.unmount() }
})
