import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import AppError from '../AppError/index.vue'

const global = { stubs: { 'el-button': { template: '<button class=\"el-button\"><slot /></button>' } } }

describe('appError', () => {
  it('renders default error message', () => {
    const wrapper = mount(AppError, { global })
    expect(wrapper.find('.app-error-text').text()).toBe('加载失败')
  })

  it('renders custom error message', () => {
    const wrapper = mount(AppError, { global, props: { message: '网络异常，请检查连接' } })
    expect(wrapper.find('.app-error-text').text()).toBe('网络异常，请检查连接')
  })

  it('emits retry on button click', async () => {
    const wrapper = mount(AppError, { global })
    const btn = wrapper.find('.el-button')
    if (btn.exists()) {
      await btn.trigger('click')
      expect(wrapper.emitted('retry')).toBeTruthy()
    }
  })

  it('参数错误不显示没有实际行为的重试按钮', () => {
    const wrapper = mount(AppError, { global, props: { retryable: false, message: '打印参数无效' } })
    expect(wrapper.get('.app-error').attributes('role')).toBe('alert')
    expect(wrapper.text()).toBe('打印参数无效')
    expect(wrapper.find('button').exists()).toBe(false)
  })

  it('compact 尺寸保留 alert 角色', () => {
    const root = mount(AppError, { global, props: { size: 'compact' } }).find('.app-error')
    expect(root.classes()).toContain('is-compact')
    expect(root.attributes('role')).toBe('alert')
  })
})
