import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import { shallowRef } from 'vue'
import MrrChart from '../MrrChart.vue'
import MrrDualAxisChart from '../MrrDualAxisChart.vue'

vi.mock('@/composables/useMrrChart', () => ({
  useMrrChart: () => ({ chartRef: shallowRef(null) }),
}))

describe('mrrChart', () => {
  it('只标注指定峰值，保留相同值、零值及缺测原值', async () => {
    const wrapper = mount(MrrDualAxisChart, { props: {
      categories: ['a', 'b', 'c'],
      bars: [{ name: '页数', data: [0, 12, 12], highlightIndex: 1 }],
      lines: [],
    } })
    try {
      const bars = () => (wrapper.getComponent(MrrChart).props('option') as { series: { data: unknown[] }[] }).series[0].data
      expect(bars()).toEqual([0, expect.objectContaining({ value: 12, itemStyle: { opacity: 1 } }), 12])
      await wrapper.setProps({ bars: [{ name: '页数', data: [0, '-', 12] }] })
      expect(bars()).toEqual([0, '-', 12])
    }
    finally { wrapper.unmount() }
  })

  it('双轴图提示保留零值和单位，缺测不产生 NaN 或带单位的伪零值', () => {
    const wrapper = mount(MrrDualAxisChart, { props: {
      categories: ['a', 'b'],
      bars: [{ name: '页数', data: [0, '-'] }],
      lines: [{ name: '记录', data: ['-', 0] }],
      leftUnit: '页',
      rightUnit: '条',
    } })
    try {
      const option = wrapper.getComponent(MrrChart).props('option') as { series: { tooltip: { valueFormatter: (value: unknown) => string } }[] }
      const [pages, records] = option.series.map(series => series.tooltip.valueFormatter)
      expect(pages(0)).toBe('0 页')
      expect(records(1300)).toBe('1,300 条')
      for (const missing of ['-', null, undefined, Number.NaN]) {
        expect(pages(missing)).toBe('未知')
        expect(records(missing)).toBe('未知')
      }
    }
    finally { wrapper.unmount() }
  })
  it('加载优先于空态，保留渲染节点及状态可访问性', async () => {
    const wrapper = mount(MrrChart, { props: { option: {}, loading: true, empty: true } })
    const canvas = wrapper.get('.mrr-chart__canvas').element
    expect(wrapper.attributes('aria-busy')).toBe('true')
    expect(wrapper.find('.mrr-chart__empty').exists()).toBe(false)
    await wrapper.setProps({ loading: false })
    expect(wrapper.get('.mrr-chart__empty').text()).toBe('暂无图表数据')
    expect(wrapper.attributes('aria-busy')).toBe('false')
    await wrapper.setProps({ empty: false })
    expect(wrapper.find('.mrr-chart__empty').exists()).toBe(false)
    expect(wrapper.get('.mrr-chart__canvas').element).toBe(canvas)
    wrapper.unmount()
  })
})
