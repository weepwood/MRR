import type { FusionPreview } from '@/api/modules/archive-reconciliation'
import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { defineComponent, h, inject, provide, toRef } from 'vue'
import ArchiveReconciliationWorkbench from '../components/ArchiveReconciliationWorkbench.vue'

const api = vi.hoisted(() => ({
  getReconciliationRows: vi.fn(),
  getStatisticsSupport: vi.fn(),
  getFusionPreview: vi.fn(),
}))
vi.mock('@/api/modules/archive-reconciliation', () => api)
vi.mock('@/utils/session', () => ({ hasPermission: () => true }))
vi.mock('@/components/MrrCursorPagination/index.vue', () => ({ default: { template: '<div />' } }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => ({ token: 'synthetic-session' }) }))

// Exercise the actual workbench handlers while stubbing table layout only.
const tableRows = Symbol('table rows')
const Table = defineComponent({
  props: { data: { type: Array, default: () => [] } },
  setup(props, { slots }) {
    provide(tableRows, toRef(props, 'data'))
    return () => h('div', slots.default?.())
  },
})
const Column = defineComponent({
  setup(_, { slots }) {
    const rows = inject<Readonly<{ value: unknown[] }>>(tableRows)
    return () => h('div', rows?.value.map(row => h('div', slots.default?.({ row }))) ?? [])
  },
})

function preview(plan: string): FusionPreview {
  return {
    summary: {
      source_id: '1',
      candidate_archive_id: null,
      identity_state: 'COMPLETE',
      resolution_state: 'NO_MATCH',
      plan_state: plan,
      allocation_state: 'UNKNOWN',
      statistics_count_lower_bound: 1,
      box_count_lower_bound: 1,
      conflicting_count_lower_bound: 0,
      shelf_only_count_lower_bound: 0,
      rule_version: 1,
    },
    fields: ['patient_id', 'patient_name', 'inpatient_department', 'device_id', 'operator_no', 'archive_type', 'archive_date', 'discharge_date', 'page_count'].map(field_name => ({
      field_name,
      field_action: 'NO_SOURCE_VALUE',
      distinct_value_count_lower_bound: 0,
    })),
  }
}

function workbench() {
  return mount(ArchiveReconciliationWorkbench, {
    props: { active: true },
    global: {
      directives: { loading: {} },
      stubs: {
        'MrrSectionCard': { template: '<section><slot name="actions" /><slot /></section>' },
        'MrrCursorPagination': true,
        'MrrDialog': { props: ['modelValue'], template: '<aside v-if="modelValue"><slot /><slot name="footer" /></aside>' },
        'MrrStatusTag': { props: ['label'], template: '<span>{{ label }}</span>' },
        'AppEmpty': true,
        'el-segmented': {
          props: ['modelValue', 'options', 'disabled'],
          emits: ['update:modelValue'],
          template: '<select :value="modelValue" @change="$emit(\'update:modelValue\', $event.target.value)"><option v-for="option in options" :key="option.value" :value="option.value">{{ option.label }}</option></select>',
        },
        'el-button': { template: '<button><slot /></button>' },
        'el-alert': { props: ['title'], template: '<div>{{ title }}</div>' },
        'el-table': Table,
        'el-table-column': Column,
        'el-descriptions': { template: '<div><slot /></div>' },
        'el-descriptions-item': { template: '<div><slot /></div>' },
      },
    },
  })
}

describe('主数据融合预演的请求隔离', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    api.getReconciliationRows.mockResolvedValue({
      data: { rows: [{ id: '1', identity_state: 'COMPLETE', resolution_state: 'NO_MATCH', candidate_count_lower_bound: 0, rule_version: 1 }], upperId: '1', nextCursor: null },
    })
  })

  it('即使请求忽略取消信号，切换来源后同一ID的旧结果也不能覆盖新结果', async () => {
    let resolveOld!: (value: { data: FusionPreview }) => void
    api.getFusionPreview
      .mockImplementationOnce(() => new Promise((resolve) => { resolveOld = resolve }))
      .mockResolvedValueOnce({ data: preview('CREATE_EVIDENCE_REQUIRED') })
    const wrapper = workbench()
    await flushPromises()
    await wrapper.get('select').setValue('STATISTICS')
    await flushPromises()
    const fusionButton = () => wrapper.findAll('button').find(button => button.text() === '融合预演')!
    await fusionButton().trigger('click')
    const signal = api.getFusionPreview.mock.calls[0][2] as AbortSignal
    await wrapper.get('select').setValue('BOX')
    await flushPromises()
    expect(signal.aborted).toBe(true)
    expect(wrapper.find('aside').exists()).toBe(false)
    await fusionButton().trigger('click')
    await flushPromises()
    expect(api.getFusionPreview.mock.calls[1].slice(0, 2)).toEqual(['BOX', '1'])
    expect(wrapper.text()).toContain('建档候选，需要补充证据')
    resolveOld({ data: preview('EVIDENCE_CONFLICT') })
    await flushPromises()
    expect(wrapper.text()).toContain('建档候选，需要补充证据')
    expect(wrapper.text()).not.toContain('证据存在冲突')
    wrapper.unmount()
  })
})
