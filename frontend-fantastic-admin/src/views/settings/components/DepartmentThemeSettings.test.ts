import { flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { reactive } from 'vue'
import { ARCHIVE_DEPARTMENT_THEME_SETTING_KEY as key, loadArchiveDepartmentThemesFromLocal } from '@/utils/archive-department-theme'
import Themes from './DepartmentThemeSettings.vue'

const settings = vi.hoisted(() => ({ getSystemSettings: vi.fn(), setSetting: vi.fn() }))
const departments = vi.hoisted(() => vi.fn())
const message = vi.hoisted(() => ({ warning: vi.fn(), success: vi.fn(), error: vi.fn() }))
const confirm = vi.hoisted(() => vi.fn())
const user = reactive({ sessionEpoch: 1 })
vi.mock('@/store/modules/user', () => ({ useUserStore: () => user }))
vi.mock('@/api/modules/settings', () => settings)
vi.mock('@/api/modules/statistics', () => ({ getDepartments: departments }))
vi.mock('@/ui/components/ActionDialog', () => ({ actionDialog: { confirm } }))
vi.mock('element-plus', () => ({ ElMessage: message }))

const theme = { department: 'A', folderColor: '#123456', stripColor: '#234567' }
const original = JSON.stringify([theme])
function receipt(value: string) { return { data: { [key]: value } } }
interface State {
  rows: (typeof theme & { id: number })[]
  addDepartmentTheme: () => void
  removeDepartmentTheme: (id: number) => void
  customizeTheme: (row: typeof theme) => void
  resetToAutomaticThemes: () => void
  handleImport: (event: Event) => Promise<void>
  saveThemes: () => Promise<boolean>
  loadThemes: () => Promise<void>
  isDirty: boolean
  canSave: boolean
  needsReload: boolean
  statusLabel: string
  saving: boolean
}
let wrapper: ReturnType<typeof shallowMount>
let state: State
async function render(readOnly = false) {
  wrapper = shallowMount(Themes, {
    props: { readOnly },
    global: {
      directives: { loading: () => {} },
      stubs: { ElButton: true, ElColorPicker: true, ElInput: true, ElOption: true, ElSelect: true },
    },
  })
  state = wrapper.vm as unknown as State
  await flushPromises()
}
beforeEach(() => {
  localStorage.clear()
  vi.resetAllMocks()
  settings.getSystemSettings.mockResolvedValue(receipt(original))
  settings.setSetting.mockResolvedValue({ code: 200 })
  departments.mockResolvedValue({ data: ['A', 'B', 'B'] })
  confirm.mockResolvedValue(true)
})
afterEach(() => {
  wrapper.unmount()
  localStorage.clear()
})

it('keeps the original serialized value for conditional writes and records a clean server snapshot', async () => {
  await render()
  expect(state.isDirty).toBe(false)
  state.customizeTheme(theme)
  expect(state.rows).toHaveLength(1)
  state.customizeTheme({ ...theme, department: 'B' })
  expect(state.statusLabel).toContain('修改待保存')
  expect(await state.saveThemes()).toBe(true)
  expect(settings.setSetting).toHaveBeenCalledWith(key, expect.any(String), original)
  expect(loadArchiveDepartmentThemesFromLocal().map(t => t.department)).toEqual(['A', 'B'])
  expect(state.isDirty).toBe(false)
  expect(await state.saveThemes()).toBe(false)
  expect(settings.setSetting).toHaveBeenCalledOnce()
})

it('refuses blank, duplicate and malformed edits and restores the baseline after removal', async () => {
  await render()
  state.addDepartmentTheme()
  const row = state.rows[1]
  expect(await state.saveThemes()).toBe(false)
  row.department = ' a '
  expect(await state.saveThemes()).toBe(false)
  row.department = 'B'
  row.stripColor = '#xyz'
  expect(await state.saveThemes()).toBe(false)
  expect(message.warning).toHaveBeenCalledTimes(3)
  expect(settings.setSetting).not.toHaveBeenCalled()
  state.removeDepartmentTheme(row.id)
  expect(state.isDirty).toBe(false)
})

it('requires an explicit successful reload after a version conflict and respects draft cancellation', async () => {
  await render()
  state.rows[0].department = 'B'
  settings.setSetting.mockRejectedValueOnce({ code: 409 })
  expect(await state.saveThemes()).toBe(false)
  expect(state.canSave).toBe(false)
  expect(wrapper.get('[role="status"]').text()).toContain('草稿')
  confirm.mockRejectedValueOnce(new Error('cancel'))
  await state.loadThemes()
  expect(state.rows[0].department).toBe('B')
  expect(settings.getSystemSettings).toHaveBeenCalledOnce()
  await state.loadThemes()
  expect(state.rows[0].department).toBe('A')
  expect(state.needsReload).toBe(false)
})

it.each(['confirmed', 'unchanged', 'changed', 'offline'])('reconciles lost acknowledgements without resending (%s)', async (result) => {
  await render()
  state.rows[0].department = 'B'
  settings.setSetting.mockRejectedValueOnce(new Error('offline'))
  settings.getSystemSettings.mockImplementationOnce(async () => {
    if (result === 'offline') { throw new Error('network') }
    if (result === 'confirmed') { return receipt(settings.setSetting.mock.calls[0][1]) }
    return receipt(result === 'changed' ? '[]' : original)
  })
  expect(await state.saveThemes()).toBe(result === 'confirmed')
  expect(settings.setSetting).toHaveBeenCalledOnce()
  expect(state.needsReload).toBe(['changed', 'offline'].includes(result))
  expect(state.canSave).toBe(result === 'unchanged')
  expect(loadArchiveDepartmentThemesFromLocal()[0].department).toBe(result === 'confirmed' ? 'B' : 'A')
  expect(state.saving).toBe(false)
})

it('does not apply a delayed write after the active account changes', async () => {
  await render()
  state.rows[0].department = 'B'
  const pending = state.saveThemes()
  user.sessionEpoch++
  expect(await pending).toBe(false)
  expect(loadArchiveDepartmentThemesFromLocal()[0].department).toBe('A')
  expect(message.success).not.toHaveBeenCalled()
})

it('preserves saved colors on malformed import and requires explicit save after import or reset', async () => {
  await render()
  const input = { value: 'upload', files: [{ text: async () => 'bad json' }] }
  const event = { target: input } as unknown as Event
  await state.handleImport(event)
  expect(input.value).toBe('')
  expect(message.error).toHaveBeenCalledOnce()
  expect(state.isDirty).toBe(false)
  input.files[0].text = async () => JSON.stringify([{ ...theme, department: 'B' }])
  await state.handleImport(event)
  expect(state.rows[0].department).toBe('B')
  state.resetToAutomaticThemes()
  await flushPromises()
  expect(state.rows).toEqual([])
  expect(settings.setSetting).not.toHaveBeenCalled()
})

it('shows local fallback and disables writes when startup requests fail', async () => {
  settings.getSystemSettings.mockRejectedValueOnce(new Error('offline'))
  departments.mockRejectedValueOnce(new Error('offline'))
  await render()
  expect(wrapper.text()).toContain('读取失败')
  expect(state.needsReload).toBe(true)
  expect(state.canSave).toBe(false)
})

it('prevents read-only changes', async () => {
  await render(true)
  state.addDepartmentTheme()
  state.removeDepartmentTheme(state.rows[0].id)
  state.resetToAutomaticThemes()
  expect(state.rows).toHaveLength(1)
  expect(confirm).not.toHaveBeenCalled()
  expect(await state.saveThemes()).toBe(false)
})
