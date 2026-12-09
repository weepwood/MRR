import type { MrrTableAction } from '../MrrTableActions/types'
import { mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { computed, ref } from 'vue'
import { mrrDataTablePanelLoadingKey } from '../MrrDataTablePanel/context'
import MrrTableActions from '../MrrTableActions/index.vue'

const mockPermissionChecker = vi.fn((permission: string | string[]) => permission !== 'denied')

const stubs = {
  'FaIcon': {
    props: ['name'],
    template: '<i :data-icon="name" />',
  },
  'MrrTooltip': {
    props: ['content'],
    template: '<span class="tooltip-stub" :data-content="content"><slot /></span>',
  },
  'el-button': {
    props: ['disabled', 'loading'],
    emits: ['click'],
    template: '<button class="button-stub" :disabled="disabled" @click="$emit(\'click\')"><slot /></button>',
  },
  'el-dropdown': {
    props: ['disabled'],
    emits: ['command'],
    template: '<div class="dropdown-stub" :data-disabled="disabled"><slot /><slot name="dropdown" /><button class="simulate-command" @click="$emit(\'command\', \'reset\')" /></div>',
  },
  'el-dropdown-menu': {
    template: '<div class="dropdown-menu-stub"><slot /></div>',
  },
  'el-dropdown-item': {
    props: ['command', 'disabled'],
    template: '<button class="dropdown-item-stub" :data-command="command" :disabled="disabled"><slot /></button>',
  },
}

const actions: MrrTableAction[] = [
  { key: 'edit', label: '编辑', icon: 'i-lucide:pencil', tone: 'primary', placement: 'inline' },
  { key: 'reset', label: '重置密码', icon: 'i-lucide:key-round', placement: 'overflow' },
  { key: 'disable', label: '禁用', icon: 'i-lucide:ban', tone: 'danger' },
]

function mountActions(overrides: Partial<InstanceType<typeof MrrTableActions>['$props']> = {}, panelLoading = ref(false)) {
  return mount(MrrTableActions, {
    props: {
      actions,
      maxInline: 1,
      permissionChecker: mockPermissionChecker,
      ...overrides,
    },
    global: {
      stubs,
      provide: { [mrrDataTablePanelLoadingKey as symbol]: computed(() => panelLoading.value) },
    },
  })
}

describe('mrrTableActions', () => {
  beforeEach(() => {
    mockPermissionChecker.mockClear()
    mockPermissionChecker.mockImplementation((permission: string | string[]) => permission !== 'denied')
  })

  it('按照最大直显数量拆分图标与更多操作', () => {
    const wrapper = mountActions()
    const exposed = wrapper.vm as unknown as {
      inlineActions: MrrTableAction[]
      overflowActions: MrrTableAction[]
    }

    expect(exposed.inlineActions.map(item => item.key)).toEqual(['edit'])
    expect(exposed.overflowActions.map(item => item.key)).toEqual(['disable', 'reset'])
    expect(wrapper.find('[aria-label="更多操作"]').exists()).toBe(true)
    expect(wrapper.find('[aria-label="更多操作"] [data-icon="i-lucide:ellipsis"]').exists()).toBe(true)
    expect(wrapper.text()).not.toContain('更多操作')
  })

  it('默认使用统一的紧凑行操作外观，仍允许明确指定旧外观', () => {
    expect(mountActions().find('.mrr-table-actions--quiet').exists()).toBe(true)
    expect(mountActions({ appearance: 'default' }).find('.mrr-table-actions--quiet').exists()).toBe(false)
  })

  it('空间足够时低优先级操作也直接显示', () => {
    const wrapper = mountActions({ maxInline: 3 })
    const exposed = wrapper.vm as unknown as {
      inlineActions: MrrTableAction[]
      overflowActions: MrrTableAction[]
    }

    expect(exposed.inlineActions.map(item => item.key)).toEqual(['edit', 'disable', 'reset'])
    expect(exposed.overflowActions).toEqual([])
    expect(wrapper.find('[aria-label="更多操作"]').exists()).toBe(false)
  })

  it('点击直显操作时发出 select 事件', async () => {
    const wrapper = mountActions()
    await wrapper.find('[aria-label="编辑"]').trigger('click')
    expect(wrapper.emitted('select')).toEqual([['edit']])
  })

  it('加载中的操作向读屏声明 busy', () => {
    const wrapper = mountActions({
      actions: [{
        key: 'export',
        label: '导出',
        icon: 'i-lucide:download',
        loading: true,
        placement: 'inline',
      }],
    })

    expect(wrapper.find('[aria-label="导出"]').attributes('aria-busy')).toBe('true')
  })

  it('通过显式检查器过滤不可见和无权限操作', () => {
    const wrapper = mountActions({
      actions: [
        { key: 'hidden', label: '隐藏', icon: 'i-lucide:eye-off', visible: false },
        { key: 'denied', label: '拒绝', icon: 'i-lucide:x', permission: 'denied' },
        { key: 'view', label: '查看', icon: 'i-lucide:eye', permission: 'record:read' },
      ],
    })
    const exposed = wrapper.vm as unknown as { availableActions: MrrTableAction[] }

    expect(exposed.availableActions.map(item => item.key)).toEqual(['view'])
    expect(mockPermissionChecker).toHaveBeenCalledWith('denied')
    expect(mockPermissionChecker).toHaveBeenCalledWith('record:read')
  })

  it('未提供权限检查器时默认隐藏声明权限的操作', () => {
    const wrapper = mountActions({
      permissionChecker: undefined,
      actions: [{ key: 'edit', label: '编辑', icon: 'i-lucide:pencil', permission: 'record:edit' }],
    })

    expect(wrapper.find('.mrr-table-actions').exists()).toBe(false)
  })

  it('禁用操作不会触发事件并保留可访问名称', async () => {
    const wrapper = mountActions({
      actions: [{
        key: 'delete',
        label: '删除',
        icon: 'i-lucide:trash-2',
        tone: 'danger',
        disabled: true,
        disabledReason: '当前记录不能删除',
      }],
    })

    const button = wrapper.find('[aria-label="删除"]')
    expect(button.attributes('disabled')).toBeDefined()
    const reason = wrapper.get('.mrr-table-actions__button-wrap')
    expect(reason.attributes('tabindex')).toBe('0')
    expect(reason.attributes('aria-label')).toBe('删除：当前记录不能删除')
    expect(wrapper.get('.tooltip-stub').attributes('data-content')).toBe('当前记录不能删除')
    await button.trigger('click')
    expect(wrapper.emitted('select')).toBeUndefined()
  })

  it('没有可用操作时不渲染空操作组', () => {
    const wrapper = mountActions({
      actions: [{ key: 'hidden', label: '隐藏', icon: 'i-lucide:eye-off', visible: false }],
    })
    expect(wrapper.find('.mrr-table-actions').exists()).toBe(false)
  })

  it('父面板刷新时禁用行内和传送菜单操作，并阻止菜单命令', async () => {
    const panelLoading = ref(false)
    const wrapper = mountActions({}, panelLoading)
    panelLoading.value = true
    await wrapper.vm.$nextTick()

    expect(wrapper.find('[aria-label="编辑"]').attributes('disabled')).toBeDefined()
    expect(wrapper.find('[aria-label="更多操作"]').attributes('disabled')).toBeDefined()
    expect(wrapper.find('.dropdown-stub').attributes('data-disabled')).toBe('true')
    expect(wrapper.find('.dropdown-item-stub[data-command="reset"]').attributes('disabled')).toBeDefined()
    await wrapper.find('.simulate-command').trigger('click')
    expect(wrapper.emitted('select')).toBeUndefined()
  })
})
