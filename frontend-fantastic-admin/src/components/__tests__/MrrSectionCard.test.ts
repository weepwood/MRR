import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import MrrSectionCard from '../MrrSectionCard/index.vue'

const stubs = {
  'FaIcon': true,
  'el-card': { template: '<section><header v-if="$slots.header"><slot name="header" /></header><slot /></section>' },
  'MrrInfoTip': { props: ['label', 'content'], template: '<button type="button" :aria-label="label" :aria-description="content" />' },
}

function mountCard(props: Record<string, unknown> = {}, slots: Record<string, string> = {}) {
  return mount(MrrSectionCard, {
    props: { title: '扫描趋势', ...props },
    slots: { default: '<div class="card-body">内容</div>', ...slots },
    global: { stubs },
  })
}

describe('mrrSectionCard 标题说明', () => {
  it('说明收进标题后的信息图标，不再占用表头下方一行', () => {
    const wrapper = mountCard({ description: '默认展示最近 90 个有数据的统计日' })
    expect(wrapper.get('h2').text()).toBe('扫描趋势')
    expect(wrapper.get('header').text()).toBe('扫描趋势')
    expect(wrapper.find('header p').exists()).toBe(false)
    const tip = wrapper.get('button[aria-label="查看扫描趋势说明"]')
    expect(tip.attributes('aria-description')).toBe('默认展示最近 90 个有数据的统计日')
  })

  it('无标题时说明入口使用通用名称，title-suffix 仍位于说明之后', () => {
    const wrapper = mountCard({ title: undefined, description: '只列出已授权的表' }, { 'title-suffix': '<span class="suffix">附加</span>' })
    const buttons = wrapper.findAll('header button')
    expect(buttons).toHaveLength(1)
    expect(buttons[0].attributes('aria-label')).toBe('查看说明')
    expect(wrapper.get('header .suffix').text()).toBe('附加')
  })

  it('没有说明时不渲染信息图标，保留标题与后缀', () => {
    const wrapper = mountCard({}, { 'title-suffix': '<span class="suffix">附加</span>' })
    expect(wrapper.find('header button').exists()).toBe(false)
    expect(wrapper.get('header .suffix').text()).toBe('附加')
  })

  it('标题与说明均为空且无操作时按无表头渲染', () => {
    const wrapper = mountCard({ title: undefined })
    expect(wrapper.find('header').exists()).toBe(false)
    expect(wrapper.find('.card-body').exists()).toBe(true)
  })
})
