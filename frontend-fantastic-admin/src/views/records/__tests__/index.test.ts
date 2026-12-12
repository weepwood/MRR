import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { clearListFilterCache } from '@/composables/useListFilterCache'
import RecordsPage from '../index.vue'

const { getScanCursor, tableClearSelection, tableToggleSelection } = vi.hoisted(() => ({ getScanCursor: vi.fn(), tableClearSelection: vi.fn(), tableToggleSelection: vi.fn() }))
vi.mock('@/store/modules/menu', () => ({ useMenuStore: () => ({ hasWorkspaceSwitch: () => false }) }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => ({ sessionEpoch: 0 }) }))

// el-table 桩：记录 row-key 等 props，提供可观测的 clearSelection，并可手动发 selection-change 模拟勾选。
const ElTableStub = {
  props: ['data', 'rowKey'],
  emits: ['select', 'select-all', 'selection-change'],
  template: '<div class="test-table"><slot /></div>',
  methods: { clearSelection() { tableClearSelection() }, toggleRowSelection(row: unknown, selected: boolean) { tableToggleSelection(row, selected) } },
}
const ElTableColumnStub = {
  // reserveSelection 声明为 Boolean，裸属性 reserve-selection 才会按真实组件的 prop 类型转成 true。
  props: { type: { type: String, default: '' }, reserveSelection: { type: Boolean, default: false } },
  template: '<div class="test-column" />',
}
vi.mock('element-plus/es/components/pagination/style/css', () => ({}))
vi.mock('@/api/modules/records', () => ({
  getScanCursor,
  batchDownloadRecords: vi.fn(),
}))

const row = { id: 1, bah: '00789508', brxh: '001', filename: 'scan1.jpg', btype: 1 }
const response = (list = [row], hasMore = false, nextCursorId = 0) => ({ data: { list, hasMore, nextCursorId } })

function mountPage() {
  return mount(RecordsPage, {
    global: {
      directives: { loading: () => {} },
      stubs: {
        'FaIcon': true,
        'el-card': { template: '<div><slot name="header" /><slot /></div>' },
        'ElPagination': {
          props: ['currentPage', 'pageCount', 'pageSize', 'pageSizes', 'disabled'],
          emits: ['update:currentPage', 'update:pageSize'],
          template: '<div class="el-pagination"><slot/><button :disabled="disabled || currentPage >= pageCount" @click="$emit(\'update:currentPage\', currentPage + 1)">下一页</button><div class="el-pagination__jump"><input :value="currentPage" @change="$emit(\'update:currentPage\', Number($event.target.value))"></div><div class="el-pagination__sizes"><select :value="pageSize" @change="$emit(\'update:pageSize\', Number($event.target.value))"><option v-for="size in pageSizes" :value="size">{{ size }}</option></select></div></div>',
        },
        'el-table': ElTableStub,
        'el-button': { emits: ['click'], template: '<button @click="$emit(\'click\', $event)"><slot /></button>' },
        'el-input': { props: ['modelValue'], inheritAttrs: false, template: '<div><slot name="prefix" /><input v-bind="$attrs" :value="modelValue" @input="$emit(\'update:modelValue\', $event.target.value)" @keyup.enter="$emit(\'keyup.enter\')"></div>' },
        'el-select': { props: ['modelValue'], template: '<select :value="modelValue" @change="$emit(\'update:modelValue\', Number($event.target.value)); $emit(\'change\', Number($event.target.value))"><slot /></select>' },
        'el-checkbox': { props: ['modelValue'], template: '<input type="checkbox" :checked="modelValue" @change="$emit(\'update:modelValue\', $event.target.checked)">' },
        'el-option': { props: ['value', 'label'], template: '<option :value="value">{{ label }}</option>' },
        'el-table-column': ElTableColumnStub,
        'MrrWorkspaceSwitch': true,
        'MrrDialog': true,
        'el-icon': true,
        'el-tag': true,
        'el-descriptions': true,
        'el-descriptions-item': true,
        'MrrMetricCard': true,
        'MrrTableActions': true,
        'MrrFilterActionButton': { emits: ['click'], template: '<button @click="$emit(\'click\')"><slot /></button>' },
        'AppLoading': { template: '<div class="app-loading" />' },
        'AppEmpty': { props: ['description', 'actionText'], template: '<div class="app-empty">{{ description }}<button @click="$emit(\'action\')">{{ actionText }}</button></div>' },
        'AppError': { props: ['message'], template: '<div class="app-error">{{ message }}<button @click="$emit(\'retry\')">重试</button></div>' },
      },
    },
  })
}

function button(wrapper: ReturnType<typeof mountPage>, text: string) {
  return wrapper.findAll('button').find(item => item.text().trim() === text)!
}

describe('扫描记录查询', () => {
  beforeEach(() => {
    // 筛选缓存是模块级状态，逐个用例清掉，避免上一个用例保存的筛选被下一个挂载恢复。
    clearListFilterCache()
    tableClearSelection.mockReset()
    tableToggleSelection.mockReset()
    getScanCursor.mockReset().mockResolvedValue(response([row], true, 42))
  })

  async function selectRow(wrapper: ReturnType<typeof mountPage>, rows = [row]) {
    await wrapper.findComponent(ElTableStub).vm.$emit('select', rows)
    await flushPromises()
  }

  it('显示关联的字段标签，并保留已提交条件和前导零', async () => {
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.text()).toContain('扫描记录')
    expect(wrapper.find('.mrr-page-header').exists()).toBe(true)
    expect(wrapper.get('label[for="records-bah"]').text()).toBe('病案号')
    expect(wrapper.get('label[for="records-brxh"]').text()).toBe('病人序号')
    expect(wrapper.get('label[for="records-sjh"]').text()).toBe('上架号')
    expect(wrapper.get('label[for="records-opener"]').text()).toBe('扫描人员')
    expect(wrapper.get('#records-btype').attributes('aria-label')).toBe('类型')
    await wrapper.get('#records-bah').setValue('00789508')
    // 没有已提交条件时不写「全部记录」占位，工具条只提示「条件已修改」。
    expect(wrapper.find('.records-query-context__applied').exists()).toBe(false)
    expect(wrapper.text()).toContain('筛选条件已修改')
    await button(wrapper, '查询').trigger('click')
    await flushPromises()
    expect(getScanCursor).toHaveBeenLastCalledWith(expect.objectContaining({ bah: '00789508' }), 0, 20)
    expect(wrapper.text()).toContain('病案号 00789508')
    expect(wrapper.text()).not.toContain('筛选条件已修改')
  })

  it('翻批和更改每批条数时不提交未应用的条件', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.get('#records-bah').setValue('00123')
    await button(wrapper, '下一页').trigger('click')
    await flushPromises()
    expect(getScanCursor).toHaveBeenLastCalledWith(expect.objectContaining({ bah: undefined }), 42, 20)
    expect(wrapper.text()).toContain('筛选条件已修改')
    await wrapper.get('.el-pagination__sizes select').setValue('50')
    await flushPromises()
    expect(getScanCursor).toHaveBeenLastCalledWith(expect.objectContaining({ bah: undefined }), 0, 50)
    expect(wrapper.find('.records-query-context__applied').exists()).toBe(false)
  })

  it('前往仅使用已知游标，越界不触发请求，切换条数重置历史', async () => {
    const wrapper = mountPage()
    await flushPromises()
    const jump = wrapper.get('.el-pagination__jump input')
    const count = getScanCursor.mock.calls.length
    await jump.setValue('9999')
    expect(getScanCursor).toHaveBeenCalledTimes(count)
    expect(wrapper.get('.mrr-pagination-range-error').text()).toContain('1–2')
    await jump.setValue('2')
    await flushPromises()
    expect(getScanCursor).toHaveBeenLastCalledWith(expect.anything(), 42, 20)
    await jump.setValue('1')
    await flushPromises()
    expect(getScanCursor).toHaveBeenLastCalledWith(expect.anything(), 0, 20)
  })

  it('新查询加载期间不把旧表格显示为新结果，空态可重置', async () => {
    const wrapper = mountPage()
    await flushPromises()
    let resolve!: (value: ReturnType<typeof response>) => void
    getScanCursor.mockReturnValueOnce(new Promise((r) => { resolve = r }))
    await wrapper.get('#records-bah').setValue('00123')
    await button(wrapper, '查询').trigger('click')
    expect(wrapper.find('.test-table').exists()).toBe(false)
    expect(wrapper.find('.app-loading').exists()).toBe(true)
    resolve(response([]))
    await flushPromises()
    expect(wrapper.get('.app-empty').text()).toContain('当前条件未找到扫描记录')
    await button(wrapper, '重置条件').trigger('click')
    await flushPromises()
    // 条件清空后连工具条一起消失，筛选栏与表头之间不留空行和分隔线。
    expect(wrapper.find('.records-query-context').exists()).toBe(false)
    expect(wrapper.find('.mrr-data-table-panel__toolbar').exists()).toBe(false)
    expect(getScanCursor).toHaveBeenLastCalledWith(expect.objectContaining({ bah: undefined }), 0, 20)
  })

  it('较早请求的响应不会覆盖较新的查询结果', async () => {
    const wrapper = mountPage()
    await flushPromises()
    let resolve!: (value: ReturnType<typeof response>) => void
    getScanCursor.mockReturnValueOnce(new Promise((r) => { resolve = r }))
    await wrapper.get('#records-bah').setValue('00123')
    await button(wrapper, '查询').trigger('click')
    await wrapper.get('#records-bah').setValue('00456')
    await wrapper.get('#records-bah').trigger('keyup.enter')
    await flushPromises()
    expect(wrapper.text()).toContain('病案号 00456')
    resolve(response([]))
    await flushPromises()
    expect(wrapper.find('.test-table').exists()).toBe(true)
    expect(wrapper.find('.app-empty').exists()).toBe(false)
  })

  it('显式兼容模式在提交时重置游标，翻批和重试保持已提交模式', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await wrapper.get('#records-legacy-contains').setValue(true)
    await button(wrapper, '下一页').trigger('click')
    await flushPromises()
    expect(getScanCursor).toHaveBeenLastCalledWith(expect.anything(), 42, 20)
    await wrapper.get('#records-bah').setValue('00123')
    await button(wrapper, '查询').trigger('click')
    await flushPromises()
    expect(getScanCursor).toHaveBeenLastCalledWith(expect.objectContaining({ bah: '00123' }), 0, 20, true)
    expect(wrapper.text()).toContain('兼容包含')
    getScanCursor.mockRejectedValueOnce(new Error('查询超时'))
    await button(wrapper, '下一页').trigger('click')
    await flushPromises()
    expect(wrapper.get('.app-error').text()).toContain('查询超时')
    await button(wrapper, '重试').trigger('click')
    await flushPromises()
    expect(getScanCursor).toHaveBeenLastCalledWith(expect.objectContaining({ bah: '00123' }), 42, 20, true)
    expect(wrapper.find('.test-table').exists()).toBe(true)
  })

  it('请求失败展示错误而不是空结果，并支持重试', async () => {
    getScanCursor.mockRejectedValueOnce(new Error('读取失败'))
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.get('.app-error').text()).toContain('读取失败')
    expect(wrapper.find('.app-empty').exists()).toBe(false)
    await button(wrapper, '重试').trigger('click')
    await flushPromises()
    expect(wrapper.find('.test-table').exists()).toBe(true)
  })

  it('表格以 id 为 row-key，跨批选择由页面管理', async () => {
    const wrapper = mountPage()
    await flushPromises()
    expect(wrapper.findComponent(ElTableStub).props('rowKey')).toBe('id')
    const selectionColumn = wrapper.findAllComponents(ElTableColumnStub).find(column => column.props('type') === 'selection')
    expect(selectionColumn?.props('reserveSelection')).toBe(false)
  })

  it('翻批后选择保留且重新挂载的表格恢复可见勾选', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await selectRow(wrapper)
    expect(wrapper.text()).toContain('已选 1 条')
    await button(wrapper, '下一页').trigger('click')
    await flushPromises()
    expect(getScanCursor).toHaveBeenLastCalledWith(expect.anything(), 42, 20)
    expect(wrapper.text()).toContain('已选 1 条')
    expect(tableToggleSelection).toHaveBeenCalledWith(expect.objectContaining({ id: 1 }), true)
  })

  it('新查询（查询/重置）清空已选，翻批不清', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await selectRow(wrapper)
    await wrapper.get('#records-bah').setValue('00123')
    await button(wrapper, '查询').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('已选 0 条')
    await selectRow(wrapper)
    await button(wrapper, '重置').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('已选 0 条')
  })

  it('「清空已选」按钮清状态并调用表格 clearSelection', async () => {
    const wrapper = mountPage()
    await flushPromises()
    await selectRow(wrapper)
    expect(tableClearSelection).not.toHaveBeenCalled()
    await button(wrapper, '清空已选').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('已选 0 条')
    expect(tableClearSelection).toHaveBeenCalledTimes(1)
  })

  it('重挂载后恢复上次筛选与每批条数，并按恢复条件从第一批加载', async () => {
    const first = mountPage()
    await flushPromises()
    await first.get('#records-bah').setValue('00789508')
    await button(first, '查询').trigger('click')
    await flushPromises()
    await first.get('.el-pagination__sizes select').setValue('50')
    await flushPromises()
    first.unmount()

    const second = mountPage()
    await flushPromises()
    expect(getScanCursor).toHaveBeenLastCalledWith(expect.objectContaining({ bah: '00789508' }), 0, 50)
    expect(second.text()).toContain('病案号 00789508')
    expect((second.get('#records-bah').element as HTMLInputElement).value).toBe('00789508')
    second.unmount()
  })
})
