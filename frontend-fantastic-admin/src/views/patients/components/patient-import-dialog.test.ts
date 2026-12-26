import { flushPromises, shallowMount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import { importPatients } from '@/api/modules/patients'
import MrrDialog from '@/components/MrrDialog/index.vue'
import PatientImportDialog from './PatientImportDialog.vue'

const session = vi.hoisted(() => ({ current: { allowed: true, sessionEpoch: 1 } }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => session.current }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => session.current.allowed }) }))
beforeEach(() => {
  vi.clearAllMocks()
  session.current = reactive({ allowed: true, sessionEpoch: 1 })
})

vi.mock('@/api/modules/patients', () => ({ importPatients: vi.fn() }))
vi.mock('element-plus', () => ({ ElMessage: { success: vi.fn(), warning: vi.fn() }, genFileId: vi.fn() }))

interface Vm {
  canCommit: boolean
  selectedFile: File
  validateFile: () => Promise<void>
  commitImport: () => Promise<void>
}

const result = { fileName: 'synthetic.csv', encoding: 'UTF-8', dryRun: true, canImport: true, errorRows: 0, totalRows: 1, validRows: 1, insertedRows: 0, duplicateRows: 0, errorsTruncated: false, errors: [] }
function setup() {
  const wrapper = shallowMount(PatientImportDialog, {
    props: { modelValue: true },
    global: { stubs: ['el-alert', 'el-upload', 'el-icon', 'el-button', 'el-table', 'el-table-column', 'el-tag'] },
  })
  const vm = wrapper.vm as unknown as Vm
  vm.selectedFile = new File(['bah,name\n123,synthetic'], 'synthetic.csv', { type: 'text/csv' })
  return { wrapper, vm }
}

it.each(['denied', 'reopen', 'session', 'dry-run', 'invalid', 'disconnect'])('正式导入失败或失效时不误报且不能复用预检 %s', async (scenario) => {
  const { wrapper, vm } = setup()
  try {
    const response = (data: typeof result) => ({ data }) as Awaited<ReturnType<typeof importPatients>>
    vi.mocked(importPatients).mockResolvedValueOnce(response(result))
    await vm.validateFile()
    expect(vm.canCommit).toBe(true)
    if (scenario === 'denied') {
      session.current.allowed = false
      await vm.commitImport()
      expect(importPatients).toHaveBeenCalledTimes(1)
    }
    else {
      vi.mocked(importPatients).mockImplementationOnce(async () => {
        if (scenario === 'disconnect') { throw new Error('offline') }
        if (scenario === 'session') { session.current.sessionEpoch++ }
        if (scenario === 'reopen') {
          await wrapper.setProps({ modelValue: false })
          await wrapper.setProps({ modelValue: true })
        }
        return response({
          ...result,
          dryRun: scenario === 'dry-run',
          canImport: scenario !== 'invalid',
          errorRows: scenario === 'invalid' ? 1 : 0,
          insertedRows: ['invalid', 'dry-run'].includes(scenario) ? 0 : 1,
        })
      })
      if (scenario === 'disconnect') { await expect(vm.commitImport()).rejects.toThrow('offline') }
      else { await vm.commitImport() }
    }
    expect(wrapper.emitted('imported')).toBeUndefined()
    expect(wrapper.emitted('update:modelValue')).toBeUndefined()
    expect(vm.canCommit).toBe(false)
  }
  finally { wrapper.unmount() }
})

describe('患者导入共享弹窗关闭契约', () => {
  it('校验及正式导入期间禁止所有普通关闭入口和重复请求', async () => {
    const { wrapper, vm } = setup()
    const dialog = wrapper.findComponent(MrrDialog)
    const assertLocked = (locked: boolean) => {
      for (const key of ['closable', 'closeOnClickOverlay', 'closeOnPressEscape'] as const) {
        expect(dialog.props(key)).toBe(!locked)
      }
    }
    let release!: () => void
    vi.mocked(importPatients).mockImplementationOnce(async () => {
      await new Promise<void>((resolve) => { release = resolve })
      return { data: result } as Awaited<ReturnType<typeof importPatients>>
    })
    const validating = vm.validateFile()
    await flushPromises()
    assertLocked(true)
    await vm.validateFile()
    await vm.commitImport()
    expect(importPatients).toHaveBeenCalledTimes(1)
    release()
    await validating
    await flushPromises()
    assertLocked(false)
    vi.mocked(importPatients).mockImplementationOnce(async () => {
      await new Promise<void>((resolve) => { release = resolve })
      return { data: { ...result, dryRun: false, insertedRows: 1 } } as Awaited<ReturnType<typeof importPatients>>
    })
    const importing = vm.commitImport()
    await flushPromises()
    assertLocked(true)
    await vm.commitImport()
    await vm.validateFile()
    expect(importPatients).toHaveBeenCalledTimes(2)
    release()
    await importing
    await flushPromises()
    expect(wrapper.emitted('imported')).toHaveLength(1)
    expect(wrapper.emitted('update:modelValue')).toEqual([[false]])
    assertLocked(false)
    wrapper.unmount()
  })
})
