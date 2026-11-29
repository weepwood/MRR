import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import TypeFilterBar from '../TypeFilterBar.vue'

const typeStats = [
  { value: 1, label: '01-病案首页', count: 3 },
  { value: 3, label: '03-手术记录', count: 1 },
  { value: 99, label: '99-罕见类型', count: 0 },
  { value: 100, label: '100-测试类型', count: 0 },
]

function mountBar(props: Record<string, unknown> = {}) {
  return mount(TypeFilterBar, {
    props: {
      typeStats,
      totalCount: 4,
      allSelected: false,
      allIndeterminate: false,
      isTypeSelected: () => false,
      isTypeIndeterminate: () => false,
      ...props,
    },
    global: {
      stubs: {
        'el-checkbox': {
          props: ['modelValue', 'indeterminate', 'disabled', 'ariaLabel'],
          template: '<input type="checkbox" :aria-label="ariaLabel" :checked="modelValue" :disabled="disabled">',
        },
      },
    },
  })
}

describe('type filter bar', () => {
  it('默认按原顺序显示全部类型，不渲染统计摘要和展开开关', () => {
    const wrapper = mountBar()
    expect(wrapper.findAll('.type-tab-label').map(label => label.text())).toEqual([
      '全部',
      ...typeStats.map(item => item.label),
    ])
    expect(wrapper.find('.type-bar-head').exists()).toBe(false)
    expect(wrapper.find('.type-bar-summary').exists()).toBe(false)
    expect(wrapper.find('.type-bar-toggle').exists()).toBe(false)
  })

  it('没有影像的分类保持可见，筛选按钮和复选框均禁用', () => {
    const wrapper = mountBar()
    const empty = wrapper.findAll('.type-tab-entry.disabled')
    expect(empty).toHaveLength(2)
    for (const entry of empty) {
      expect(entry.get('button').attributes('disabled')).toBeDefined()
      expect(entry.get('input').attributes('disabled')).toBeDefined()
    }
    expect(wrapper.findAll('.type-tab-entry:not(.disabled)')).toHaveLength(3)
  })

  it('切换病案或刷新类型计数后仍显示全部类型', async () => {
    const wrapper = mountBar()
    const nextPatientStats = typeStats.map(item => ({ ...item, count: item.value === 99 ? 2 : 0 }))
    await wrapper.setProps({ typeStats: nextPatientStats, totalCount: 2 })
    expect(wrapper.findAll('.type-tab-label').map(label => label.text())).toEqual([
      '全部',
      ...typeStats.map(item => item.label),
    ])
    expect(wrapper.findAll('.type-tab-entry.disabled')).toHaveLength(3)
    expect(wrapper.find('.type-bar-head').exists()).toBe(false)
  })

  it('保留单列布局与选中类型状态', () => {
    const wrapper = mountBar({ displayMode: 'single-column', selectedType: 3 })
    expect(wrapper.get('.type-tabs').classes()).toContain('type-tabs--single-column')
    expect(wrapper.get('.type-tab-entry.active .type-tab-label').text()).toBe('03-手术记录')
  })

  it('点击类型仍发出 selectType，勾选仍发出类型批量选择', async () => {
    const wrapper = mountBar()

    await wrapper.findAll('.type-tab').at(1).trigger('click') // 01-病案首页
    expect(wrapper.emitted('selectType')?.[0]).toEqual([1])

    expect(wrapper.findAll('button.type-tab input')).toHaveLength(0)
    await wrapper.findAll('.type-tab-entry input[type="checkbox"]').at(1).setValue(true)
    expect(wrapper.emitted('toggleTypeSelection')?.[0]).toEqual([1])
    expect(wrapper.emitted('selectType')).toHaveLength(1)
  })
})
