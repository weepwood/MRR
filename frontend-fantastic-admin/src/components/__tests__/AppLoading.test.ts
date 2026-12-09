import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import AppLoading from '../AppLoading/index.vue'

describe('appLoading', () => {
  it('以 polite status 播报加载状态，骨架装饰不进入读屏树', () => {
    const root = mount(AppLoading).get('.app-loading')
    expect(root.attributes('role')).toBe('status')
    expect(root.attributes('aria-live')).toBe('polite')
    expect(root.attributes('aria-busy')).toBe('true')
    expect(root.attributes('aria-label')).toBe('内容加载中')
    expect(root.find('[aria-hidden="true"]').exists()).toBe(true)
  })

  it('renders table skeleton with default 5 rows', () => {
    const wrapper = mount(AppLoading, { props: { type: 'table' } })
    expect(wrapper.findAll('.skeleton-row')).toHaveLength(5)
  })

  it('renders card skeleton with specified cols', () => {
    const wrapper = mount(AppLoading, { props: { type: 'card', cols: 3 } })
    expect(wrapper.findAll('.skeleton-card')).toHaveLength(3)
  })

  it('renders stats skeleton', () => {
    const wrapper = mount(AppLoading, { props: { type: 'stats', cols: 4 } })
    expect(wrapper.findAll('.skeleton-stat')).toHaveLength(4)
  })

  it('文本骨架保留引导行及指定段落数，隐藏装饰', () => {
    const wrapper = mount(AppLoading, { props: { type: 'text', rows: 3 } })
    expect(wrapper.get('.skeleton-text').attributes('aria-hidden')).toBe('true')
    expect(wrapper.findAll('.skeleton-text-line')).toHaveLength(4)
    expect(wrapper.get('.app-loading').attributes('aria-busy')).toBe('true')
  })

  it('respects custom row count', () => {
    const wrapper = mount(AppLoading, { props: { type: 'table', rows: 3 } })
    expect(wrapper.findAll('.skeleton-row')).toHaveLength(3)
  })
})
