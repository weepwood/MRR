import { mount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import { computed, defineComponent, h, inject } from 'vue'
import { mrrDataTablePanelLoadingKey } from '../MrrDataTablePanel/context'
import MrrDataTablePanel from '../MrrDataTablePanel/index.vue'

const stubs = {
  'FaIcon': true,
  'el-tag': { template: '<span class="tag-stub"><slot /></span>' },
  'el-card': { template: '<section><slot name="header" /><slot /></section>' },
}

function mountPanel(props: Record<string, unknown> = {}, defaultSlot = '<div class="table-stub" />') {
  return mount(MrrDataTablePanel, {
    props: { title: '扫描记录', ...props },
    slots: { default: defaultSlot },
    global: { stubs },
  })
}

const content = (wrapper: ReturnType<typeof mountPanel>) => wrapper.get('.mrr-data-table-panel__content')

const LoadingProbe = defineComponent({
  setup() {
    const loading = inject(mrrDataTablePanelLoadingKey, computed(() => false))
    return { loading }
  },
  template: '<button class="loading-probe" :disabled="loading">行操作</button>',
})

describe('mrrDataTablePanel 刷新反馈', () => {
  it.each(['识别批次', ''])('异步显示和移除操作时同步更新表头，标题为「%s」', async (title) => {
    const host = defineComponent({
      components: { MrrDataTablePanel },
      props: { ready: Boolean },
      setup() { return { title } },
      template: `
        <MrrDataTablePanel :title="title">
          <template v-if="ready" #actions><button>下一页</button></template>
          <p>结果</p>
        </MrrDataTablePanel>`,
    })
    const wrapper = mount(host, { global: { stubs } })
    try {
      const body = wrapper.get('p').element
      expect(wrapper.find('button').exists()).toBe(false)
      expect(wrapper.classes().includes('mrr-data-table-panel--headerless')).toBe(!title)
      await wrapper.setProps({ ready: true })
      expect(wrapper.get('button').text()).toBe('下一页')
      expect(wrapper.classes()).not.toContain('mrr-data-table-panel--headerless')
      await wrapper.setProps({ ready: false })
      expect(wrapper.find('button').exists()).toBe(false)
      expect(wrapper.find('.mrr-section-card__header').exists()).toBe(Boolean(title))
      expect(wrapper.classes().includes('mrr-data-table-panel--headerless')).toBe(!title)
      expect(wrapper.get('p').element).toBe(body)
    }
    finally { wrapper.unmount() }
  })

  it('无可见标题的面板保留区域名称，并标记独立留白合同', () => {
    const wrapper = mount(MrrDataTablePanel, {
      props: { appearance: 'quiet' },
      attrs: { 'role': 'region', 'aria-label': '用户列表' },
      slots: { default: '<div class="table-stub" />', filters: '<input aria-label="关键词" />' },
      global: { stubs },
    })
    expect(wrapper.classes()).toContain('mrr-data-table-panel--headerless')
    expect(wrapper.attributes('aria-label')).toBe('用户列表')
    expect(wrapper.find('h2').exists()).toBe(false)
    expect(wrapper.get('input').attributes('aria-label')).toBe('关键词')
    expect(mountPanel().classes()).not.toContain('mrr-data-table-panel--headerless')
  })

  it('默认不显示进度条，也不标记忙碌', () => {
    const wrapper = mountPanel()
    expect(wrapper.find('.mrr-data-table-panel__progress').exists()).toBe(false)
    expect(content(wrapper).attributes('aria-busy')).toBeUndefined()
    expect(content(wrapper).classes()).not.toContain('is-refreshing')
  })

  it('loading 时保留结果，显示进度条并标记 aria-busy', async () => {
    const wrapper = mountPanel()
    await wrapper.setProps({ loading: true })
    expect(wrapper.find('.table-stub').exists()).toBe(true)
    expect(wrapper.find('.mrr-data-table-panel__progress').attributes('aria-hidden')).toBe('true')
    expect(content(wrapper).attributes('aria-busy')).toBe('true')
    expect(content(wrapper).classes()).toContain('is-refreshing')

    await wrapper.setProps({ loading: false })
    expect(wrapper.find('.mrr-data-table-panel__progress').exists()).toBe(false)
    expect(content(wrapper).attributes('aria-busy')).toBeUndefined()
  })

  it('loading 时阻止旧行操作被键盘或合成点击触发', () => {
    const wrapper = mountPanel({ loading: true }, '<button class="row-action" @click="" />')
    const clickHandler = vi.fn()
    wrapper.get('.row-action').element.addEventListener('click', clickHandler)

    const keydown = new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true })
    wrapper.get('.row-action').element.dispatchEvent(keydown)
    const click = new MouseEvent('click', { bubbles: true, cancelable: true })
    wrapper.get('.row-action').element.dispatchEvent(click)

    expect(keydown.defaultPrevented).toBe(true)
    expect(click.defaultPrevented).toBe(true)
    expect(clickHandler).not.toHaveBeenCalled()
    expect(content(wrapper).attributes('aria-disabled')).toBe('true')
  })

  it('把 loading 状态提供给表格插槽内的行操作组件', async () => {
    const wrapper = mount(MrrDataTablePanel, {
      props: { title: '扫描记录', loading: false },
      slots: { default: () => h(LoadingProbe) },
      global: { stubs },
    })

    expect(wrapper.get('.loading-probe').attributes('disabled')).toBeUndefined()
    await wrapper.setProps({ loading: true })
    expect(wrapper.get('.loading-probe').attributes('disabled')).toBeDefined()
  })

  it('resultKey 每次变化轮换结果批次，值不变时不重播', async () => {
    const wrapper = mountPanel({ resultKey: 0 })
    expect(content(wrapper).attributes('data-result-pass')).toBeUndefined()

    await wrapper.setProps({ resultKey: 1 })
    expect(content(wrapper).attributes('data-result-pass')).toBe('a')

    await wrapper.setProps({ resultKey: 2 })
    expect(content(wrapper).attributes('data-result-pass')).toBe('b')

    await wrapper.setProps({ resultKey: 2, loading: true })
    expect(content(wrapper).attributes('data-result-pass')).toBe('b')
  })
})
