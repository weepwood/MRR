import type { GalleryImage } from '../../types'
import { expect, it } from 'vitest'
import { computed, reactive, ref, shallowRef } from 'vue'
import { useArchiveLookupState } from '../useArchiveLookupState'

function setup() {
  const context = reactive({ internal: true, external: false, id: '', bah: '00000123' })
  interface Pair { bah: string, sjh: string }
  const lookup = {
    images: shallowRef<GalleryImage[]>([]),
    searchBah: ref(context.bah),
    searchSjh: ref(''),
    searchIdCard: ref(''),
    submittedImageQuery: shallowRef<Pair | null>({ bah: context.bah, sjh: '' }),
    loadedImageQuery: shallowRef<Pair | null>(null),
    loading: ref(true),
    idCardLoading: ref(false),
  }
  const current = computed(() => lookup.images.value[0] ?? null)
  return { context, lookup, ...useArchiveLookupState(lookup, current, () => context) }
}

it('补零或修改被忽略的上架号不打断在途请求，空值和高位缺上架号也不行', () => {
  const { lookup, searchPending, outputBlocked } = setup()
  lookup.searchBah.value = '123'
  lookup.searchSjh.value = '456'
  expect(searchPending.value).toBe(true)
  lookup.searchBah.value = '124'
  expect(searchPending.value).toBe(false)
  expect(outputBlocked.value).toBe(true)
  lookup.searchSjh.value = ''
  for (const value of ['', '10000000']) {
    lookup.searchBah.value = value
    expect(searchPending.value).toBe(true)
  }
  lookup.searchSjh.value = '789'
  expect(searchPending.value).toBe(false)
  lookup.searchIdCard.value = '0'
  expect(searchPending.value).toBe(true)
})

it('高位病案在途仍比较病案号和上架号，身份证列表不走普通改查', () => {
  const { lookup, searchPending, context } = setup()
  context.bah = '10000000'
  lookup.searchBah.value = context.bah
  lookup.searchSjh.value = '456'
  lookup.submittedImageQuery.value = { bah: '', sjh: '00000456' }
  expect(searchPending.value).toBe(true)
  lookup.searchBah.value = '10000001'
  expect(searchPending.value).toBe(false)
  context.id = 'sample'
  expect(searchPending.value).toBe(true)
  context.id = ''
  lookup.idCardLoading.value = true
  expect(searchPending.value).toBe(true)
})

it('切换到外调仅回显已核对的编号对，勾选与条件恢复不开放', () => {
  const { lookup, context, canSelect, draftChanged, restoreLoaded, resultSjh, resultBah, searchPending } = setup()
  context.internal = false
  context.external = true
  lookup.searchBah.value = '999'
  expect(searchPending.value).toBe(true)
  lookup.loading.value = false
  lookup.images.value = [{ bah: context.bah }]
  lookup.submittedImageQuery.value = null
  lookup.loadedImageQuery.value = { bah: context.bah, sjh: '00000321' }
  expect(canSelect.value).toBe(false)
  expect(resultBah.value).toBe(context.bah)
  expect(resultSjh.value).toBe('00000321')
  expect(draftChanged.value).toBe(false)
  restoreLoaded()
  expect(lookup.searchBah.value).toBe('999')
})

it('只有已接受结果可以开始新输出，提交失败后允许继续检索', () => {
  const { lookup, resultSjh, outputBlocked, searchPending } = setup()
  lookup.loading.value = false
  expect(searchPending.value).toBe(false)
  expect(outputBlocked.value).toBe(true)
  lookup.searchSjh.value = '456'
  lookup.loadedImageQuery.value = { bah: lookup.searchBah.value, sjh: '456' }
  expect(resultSjh.value).toBe('')
  lookup.images.value = [{ sjh: '00888' }]
  expect(resultSjh.value).toBe('00888')
  expect(outputBlocked.value).toBe(false)
  lookup.searchIdCard.value = '1'
  expect(outputBlocked.value).toBe(true)
  lookup.loadedImageQuery.value = null
  expect(resultSjh.value).toBe('')
})
