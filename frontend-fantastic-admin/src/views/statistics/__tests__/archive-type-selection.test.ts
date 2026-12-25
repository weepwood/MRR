import type { GalleryImage } from '../archive/types'
import { enableAutoUnmount, flushPromises, shallowMount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import Archive from '../archive.vue'
import TypeFilterBar from '../archive/components/TypeFilterBar.vue'

const updateType = vi.hoisted(() => vi.fn())
vi.mock('element-plus/es/components/image-viewer/style/css', () => ({}))
vi.mock('element-plus', async importOriginal => ({ ...await importOriginal<typeof import('element-plus')>(), ElMessage: { error: vi.fn() } }))
vi.mock('@/api/modules/image', () => ({ updateImageType: updateType }))
vi.mock('@/store/modules/user', () => ({ useUserStore: () => ({ sessionEpoch: 1, isSessionVerified: true, permissions: ['record:edit'] }) }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => true }) }))
vi.mock('vue-router', () => ({ useRoute: () => ({ path: '/archive', query: {} }), useRouter: () => ({ replace: vi.fn() }) }))
vi.mock('@/utils/system-settings', async (importOriginal) => {
  const settings = await importOriginal<typeof import('@/utils/system-settings')>()
  return { ...settings, loadEffectiveSystemSettings: async () => ({ settings: settings.createDefaultSystemSettings(), source: 'default', serverReachable: true }) }
})

enableAutoUnmount(afterEach)
afterEach(() => { localStorage.clear(); updateType.mockReset() })

interface ArchiveState {
  images: GalleryImage[]
  loadedImageQuery: { bah: string, sjh: string }
  selectedIds: Set<string>
  undoSelection: () => boolean
  saveImageType: (image: GalleryImage, type: number) => Promise<void>
}

async function openArchive(images: GalleryImage[]) {
  const page = shallowMount(Archive, {
    global: {
      stubs: {
        'el-alert': true,
        'el-button': true,
        'el-option': true,
        'el-select': true,
        'FaIcon': true,
        'ThumbStrip': {
          props: ['images'],
          template: '<div />',
          methods: { resetVisible() {}, scrollToIndex() {} },
        },
      },
    },
  })
  await flushPromises()
  const vm = page.vm as unknown as ArchiveState
  vm.loadedImageQuery = { bah: 'SYNTHETIC-A', sjh: '' }
  vm.images = images
  await flushPromises()
  const bar = page.getComponent(TypeFilterBar)
  function states() {
    // 读取真实页面传给分类条的两个回调，包含没有影像的禁用项。
    const { typeStats, isTypeSelected, isTypeIndeterminate } = bar.props()
    return typeStats.map(({ value }) => [isTypeSelected(value), isTypeIndeterminate(value)])
  }
  return { page, vm, bar, states }
}

describe('档案袋分类选择状态', () => {
  it.each([[600, 4], [1500, 15]])('%i 张、%i 类：整栏读取至多遍历一次已选行，重复读取不再扫描', async (size, types) => {
    let reads = 0
    const images = Array.from({ length: size }, (_, index) => ({
      id: index + 1,
      get btype() { reads++; return index % types + 1 },
    }))
    const { vm, bar, states } = await openArchive(images)
    // 初次统计分类总数不计入选择态的增量成本。
    const sample = () => {
      reads = 0
      const flags = states()
      return { reads, full: flags.filter(([full]) => full).length, partial: flags.filter(([, partial]) => partial).length }
    }
    const none = sample()
    vm.selectedIds = new Set(['1'])
    const one = sample()
    vm.selectedIds = new Set(Array.from({ length: types }, (_, i) => String(i + 1)))
    const some = sample()
    bar.vm.$emit('toggleAllSelection')
    const all = sample()
    const repeat = sample()
    expect(none).toEqual({ reads: 0, full: 0, partial: 0 })
    expect(one.partial).toBe(1)
    expect(one.reads).toBeLessThanOrEqual(1)
    expect(some.partial).toBe(types)
    expect(some.reads).toBeLessThanOrEqual(types)
    expect(all.full).toBe(types)
    expect(all.partial).toBe(0)
    expect(all.reads).toBeLessThanOrEqual(size)
    expect(repeat).toEqual({ reads: 0, full: types, partial: 0 })
  })

  it('同一选择键对应多行按行计数；类型批选不改当前筛选和其他类别，撤销还原', async () => {
    const { page, vm, bar, states } = await openArchive([
      { id: 1, btype: 1 },
      { id: 1, btype: 1 },
      { id: 2, btype: 1 },
      { filename: 'test.png', btype: 2 },
      { id: 3, btype: 0 },
      { id: 4, btype: null },
      { id: 5, btype: 99 },
    ])
    vm.selectedIds = new Set(['1', 'test.png', '3', '4', '5'])
    bar.vm.$emit('selectType', 2)
    await nextTick()
    expect(page.getComponent({ name: 'PreviewPanel' }).props('total')).toBe(1)
    expect(bar.props('totalCount')).toBe(7)
    expect(bar.props('allIndeterminate')).toBe(true)
    expect(bar.props('typeStats').slice(0, 3).map(item => item.count)).toEqual([3, 1, 0])
    expect(states().slice(0, 3)).toEqual([[false, true], [true, false], [false, false]])
    bar.vm.$emit('toggleTypeSelection', 1)
    await nextTick()
    expect(bar.props('selectedType')).toBe(2)
    expect(bar.props('allSelected')).toBe(true)
    expect(states().slice(0, 2)).toEqual([[true, false], [true, false]])
    bar.vm.$emit('toggleTypeSelection', 1)
    expect(vm.selectedIds).toEqual(new Set(['test.png', '3', '4', '5']))
    expect(states().slice(0, 2)).toEqual([[false, false], [true, false]])
    expect(vm.undoSelection()).toBe(true)
    expect(states().slice(0, 2)).toEqual([[true, false], [true, false]])
  })

  it('改类确认前与失败后保持原分类，换案复用编号时不沿用旧分类选择', async () => {
    const { vm, states } = await openArchive([{ id: 1, btype: 1 }, { id: 2, btype: 2 }])
    vm.selectedIds = new Set(['1'])
    await nextTick()
    expect(states().slice(0, 2)).toEqual([[true, false], [false, false]])
    let reject!: (error: Error) => void
    updateType.mockReturnValueOnce(new Promise((_, fail) => { reject = fail }))
    const save = vm.saveImageType(vm.images[0]!, 2)
    await flushPromises()
    expect(updateType).toHaveBeenCalledTimes(1)
    expect(states().slice(0, 2)).toEqual([[true, false], [false, false]])
    reject(new Error('合成回滚'))
    await save
    await flushPromises()
    expect(states().slice(0, 2)).toEqual([[true, false], [false, false]])
    vm.loadedImageQuery = { bah: 'SYNTHETIC-B', sjh: '' }
    vm.images = [{ id: 1, btype: 2 }]
    await flushPromises()
    expect(states().slice(0, 2)).toEqual([[false, false], [false, false]])
  })
})
