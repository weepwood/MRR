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
    emits: ['command', 'visible-change'],
    template: `
      <div class="dropdown-stub" :data-disabled="disabled">
        <slot />
        <slot name="dropdown" />
        <button class="simulate-open" @click="$emit('visible-change', true)" />
        <button class="simulate-close" @click="$emit('visible-change', false)" />
        <button class="simulate-command" @click="$emit('command', 'reset')" />
      </div>
    `,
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

  it('更多操作只在禁用时显示原因，恢复后显示操作名', async () => {
    const action = { ...actions[1], disabledReason: '正在处理，请稍候' }
    const wrapper = mountActions({ maxInline: 0, actions: [{ ...action, disabled: true }] })
    const item = () => wrapper.get('[data-command="reset"]')
    expect(item().attributes('title')).toBe('正在处理，请稍候')
    await wrapper.setProps({ actions: [{ ...action, disabled: false }] })
    expect(item().attributes('disabled')).toBeUndefined()
    expect(item().attributes('title')).toBe('重置密码')
  })

  it('没有可用操作时不渲染空操作组', () => {
    const wrapper = mountActions({
      actions: [{ key: 'hidden', label: '隐藏', icon: 'i-lucide:eye-off', visible: false }],
    })
    expect(wrapper.find('.mrr-table-actions').exists()).toBe(false)
  })

  it('菜单命令交给页面前先聚焦原行入口，禁用或已移除的命令不抢焦点', async () => {
    const active: Array<Element | null> = []
    const wrapper = mountActions({ onSelect: () => active.push(document.activeElement) })
    const root = wrapper.element.parentElement!
    document.body.appendChild(root)
    try {
      await wrapper.get('.simulate-open').trigger('click')
      const command = wrapper.get('.simulate-command')
      const more = wrapper.get('[aria-label="更多操作"]')
      const invoke = async () => {
        (command.element as HTMLButtonElement).focus()
        await command.trigger('click')
      }
      await invoke()
      expect(active).toHaveLength(1)
      expect(active[0]).toBe(more.element)
      await wrapper.setProps({ actions: actions.map(item => ({ ...item, disabled: true })) })
      await invoke()
      expect(document.activeElement).toBe(command.element)
      await wrapper.setProps({ actions: actions.filter(item => item.key !== 'reset') })
      await invoke()
      expect(document.activeElement).toBe(command.element)
      expect(wrapper.emitted('select')).toEqual([['reset']])
    }
    finally {
      wrapper.unmount()
      root.remove()
    }
  })

  it('关闭动画中的旧菜单不能继续执行命令，重新打开后才允许选择', async () => {
    const wrapper = mountActions()
    await wrapper.get('.simulate-open').trigger('click')
    await wrapper.get('.simulate-close').trigger('click')
    expect(wrapper.emitted('menuClosed')).toHaveLength(1)
    await wrapper.get('.simulate-command').trigger('click')
    expect(wrapper.emitted('select')).toBeUndefined()
    await wrapper.get('.simulate-open').trigger('click')
    await wrapper.get('.simulate-command').trigger('click')
    expect(wrapper.emitted('select')).toEqual([['reset']])
  })

  it('父面板刷新时禁用行内和传送菜单操作，并阻止菜单命令', async () => {
    const panelLoading = ref(false)
    const wrapper = mountActions({}, panelLoading)
    await wrapper.get('.simulate-open').trigger('click')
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
