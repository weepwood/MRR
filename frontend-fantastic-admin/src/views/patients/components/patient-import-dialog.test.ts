import { flushPromises, shallowMount } from '@vue/test-utils'
import { describe, expect, it, vi } from 'vitest'
import { importPatients } from '@/api/modules/patients'
import MrrDialog from '@/components/MrrDialog/index.vue'
import PatientImportDialog from './PatientImportDialog.vue'

vi.mock('@/api/modules/patients', () => ({ importPatients: vi.fn() }))
vi.mock('element-plus', () => ({ ElMessage: { success: vi.fn(), warning: vi.fn() }, genFileId: vi.fn() }))

interface Vm {
  selectedFile: File
  validateFile: () => Promise<void>
  commitImport: () => Promise<void>
}

describe('患者导入共享弹窗关闭契约', () => {
  it('校验及正式导入期间禁止所有普通关闭入口和重复请求', async () => {
    const wrapper = shallowMount(PatientImportDialog, {
      props: { modelValue: true },
      global: { stubs: ['el-alert', 'el-upload', 'el-icon', 'el-button', 'el-table', 'el-table-column', 'el-tag'] },
    })
    const vm = wrapper.vm as unknown as Vm
    const dialog = wrapper.findComponent(MrrDialog)
    const assertLocked = (locked: boolean) => {
      for (const key of ['closable', 'closeOnClickOverlay', 'closeOnPressEscape'] as const) {
        expect(dialog.props(key)).toBe(!locked)
      }
    }
    vm.selectedFile = new File(['bah,name\n123,synthetic'], 'synthetic.csv', { type: 'text/csv' })
    const result = { fileName: 'synthetic.csv', encoding: 'UTF-8', dryRun: true, canImport: true, errorRows: 0, totalRows: 1, validRows: 1, insertedRows: 0, duplicateRows: 0, errorsTruncated: false, errors: [] }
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
