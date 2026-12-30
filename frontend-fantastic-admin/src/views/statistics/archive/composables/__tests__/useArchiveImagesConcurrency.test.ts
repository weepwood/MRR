import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { effectScope, ref } from 'vue'
import { setArchiveAccessMode } from '@/utils/archive-access-mode'
import { useArchiveImages } from '../useArchiveImages'

const { restore, query, patient, exactPatient, historyByShelf, idCard, update, externalQuery } = vi.hoisted(() => ({
  restore: vi.fn(),
  query: vi.fn(),
  patient: vi.fn(async () => ({ data: [] })),
  exactPatient: vi.fn(),
  historyByShelf: vi.fn(),
  idCard: vi.fn(),
  update: vi.fn(),
  externalQuery: vi.fn(),
}))
vi.mock('@/api/modules/archive-export', () => ({ downloadArchiveZip: vi.fn(), getArchiveZipExportPlan: vi.fn() }))
vi.mock('@/api/modules/external-archive', () => ({ downloadExternalArchive: vi.fn(), externalArchiveSession: { value: null }, getExternalArchiveImages: externalQuery }))
vi.mock('@/api/modules/image', () => ({ getImgByCode: query, updateImageType: update }))
const access = vi.hoisted(() => ({ edit: true, dismiss: vi.fn(), history: vi.fn(), clear: vi.fn() }))
vi.mock('@/utils/session', () => ({ hasPermission: (key: string) => key !== 'record:edit' || access.edit }))
vi.mock('@/utils/composables/useAuth', () => ({ default: () => ({ auth: () => true }) }))
vi.mock('@/api/modules/search', () => ({ getPatientByBah: patient, getPatientByArchive: exactPatient, getArchiveHistory: historyByShelf, getArchiveCasesByIdCard: idCard, getArchiveCasesByToken: restore }))
vi.mock('@/features/archive/lookup/useArchiveSearchHistory', () => ({ addArchiveSearchHistory: access.history, clearArchiveSearchHistory: access.clear, captureArchiveSearchHistorySession: vi.fn(() => null) }))
vi.mock('../useArchiveExportJob', () => ({ useArchiveExportJob: () => ({ job: {}, cancelling: false, downloading: false, discard: vi.fn(), dismiss: access.dismiss }) }))

describe('archive query results', () => {
  it.each(['000000000000000', 'external-ticket', 'prefix-000000000000000', 'a/b'])('拒绝不安全的签发响应 %s', async (token) => {
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      idCard.mockResolvedValueOnce({ data: { token, cases: [{ bah: '123' }] } })
      expect(await archive.loadArchiveCasesByIdCard('000000000000000')).toBeNull()
      expect(archive.idCardToken.value).toBe('')
      expect(archive.archiveCases.value).toEqual([])
      expect(archive.errorMsg.value).toContain('重新查询')
    }
    finally { scope.stop() }
  })

  it('切换链接立即清空旧档案，拒绝错配令牌并提示重新查询', async () => {
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      const data = { token: 'old', maskedIdCard: 'masked', cases: [{ bah: '123' }] }
      restore.mockResolvedValue({ data })
      await archive.loadArchiveCasesByToken('old')
      expect(archive.archiveCases.value).toHaveLength(1)
      const pending = archive.loadArchiveCasesByToken('new')
      expect(archive.archiveCases.value).toEqual([])
      expect(archive.idCardToken.value).toBe('')
      expect(await pending).toBeNull()
      expect(archive.errorMsg.value).toContain('重新查询')
      expect(archive.maskedIdCard.value).toBe('')
    }
    finally { scope.stop() }
  })

  beforeEach(() => {
    setArchiveAccessMode('internal')
    access.edit = true
    access.history.mockClear()
    access.clear.mockClear()
    access.dismiss.mockClear()
    query.mockReset()
    update.mockReset().mockResolvedValue({ data: null })
    externalQuery.mockReset()
    idCard.mockReset()
    exactPatient.mockReset()
    historyByShelf.mockReset().mockResolvedValue({ data: [] })
    patient.mockReset()
    patient.mockResolvedValue({ data: [] })
  })
  afterEach(() => setArchiveAccessMode('internal'))
  it.each([
    { outcome: 'hit', bah: '321', sjh: '902', sent: ['321', undefined], returned: undefined, expected: '' },
    { outcome: 'hit', bah: '321', sjh: '902', sent: ['321', undefined], returned: '00000321', expected: '00000321' },
    { outcome: 'empty', bah: '321', sjh: '902', sent: ['321', undefined], expected: '' },
    { outcome: 'error', bah: '321', sjh: '902', sent: ['321', undefined], expected: '' },
    { outcome: 'empty', bah: '10000000', sjh: '00000241', sent: [undefined, '00000241'], expected: '00000241' },
    { outcome: 'error', bah: '', sjh: '00000241', sent: [undefined, '00000241'], expected: '00000241' },
  ])('历史只记影像返回或实际提交的上架号：$outcome / $bah / $expected', async ({ outcome, bah, sjh, sent, returned, expected }) => {
    if (outcome === 'error') {
      query.mockRejectedValueOnce(new Error('synthetic'))
    }
    else {
      query.mockResolvedValueOnce({ data: outcome === 'hit' ? [{ id: 9, bah: '321', sjh: returned }] : [] })
    }
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchBah.value = bah
      archive.searchSjh.value = sjh
      await archive.loadImages()
      expect(query.mock.calls[0].slice(0, 2)).toEqual(sent)
      if (outcome === 'empty') { expect(archive.lookupReason.value).toBe('NO_MATCHING_IMAGES') }
      if (outcome === 'error') { expect(archive.lookupReason.value).toBe('QUERY_FAILED') }
      expect(access.history).toHaveBeenCalledExactlyOnceWith(outcome === 'hit'
        ? { bah, sjh: expected, imageCount: 1 }
        : { bah, sjh: expected, status: 'failure', failureReason: outcome === 'error' ? '查询失败' : '未查询到影像' }, null)
    }
    finally { scope.stop() }
  })

  it('病案号达到一千万时缺少上架号不发请求也不记历史，补全后保留前导零', async () => {
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchBah.value = '10000000'
      await archive.loadImages()
      expect(archive.lookupReason.value).toBe('NEEDS_SJH')
      expect(query).not.toHaveBeenCalled()
      expect(access.history).not.toHaveBeenCalled()

      archive.searchSjh.value = '00000241'
      query.mockResolvedValueOnce({ data: [{ id: 10, bah: '10000000', sjh: '00000241' }] })
      await archive.loadImages()
      expect(query.mock.calls[0].slice(0, 2)).toEqual([undefined, '00000241'])
      expect(access.history).toHaveBeenCalledExactlyOnceWith({ bah: '10000000', sjh: '00000241', imageCount: 1 }, null)
    }
    finally { scope.stop() }
  })

  it('拒绝无编辑权和相同类型的写入，服务端拒绝时清空当前病案', async () => {
    query.mockResolvedValueOnce({ data: [{ id: 1, bah: '123', btype: 1 }] })
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchBah.value = '123'
      await archive.loadImages()
      const image = archive.images.value[0]
      await archive.saveImageType(image, 1)
      access.edit = false
      await archive.saveImageType(image, 2)
      expect(update).not.toHaveBeenCalled()
      access.edit = true
      update.mockRejectedValueOnce({ response: { status: 403 } })
      await archive.saveImageType(image, 2)
      expect(archive.images.value).toEqual([])
      expect(archive.searchBah.value).toBe('')
      expect(archive.savingType.value).toBe(false)
    }
    finally { scope.stop() }
  })
  it.each([false, true])('患者读取被拒时撤下已加载影像和历史，精确关联 %s', async (exact) => {
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      query.mockResolvedValueOnce({ data: [{ id: 1, bah: '123' }], meta: exact ? { linkedArchiveId: '42' } : {} })
      const read = exact ? exactPatient : patient
      read.mockRejectedValueOnce({ response: { status: 403 } })
      archive.searchBah.value = '123'
      await archive.loadImages()
      expect(read).toHaveBeenCalledOnce()
      expect(archive.images.value).toEqual([])
      expect(archive.searchBah.value).toBe('')
      expect(archive.patientLoading.value).toBe(false)
      expect(access.history).not.toHaveBeenCalled()
      expect(access.clear).toHaveBeenCalledOnce()
      expect(access.dismiss).toHaveBeenCalledOnce()
    }
    finally { scope.stop() }
  })

  it.each([false, true])('切换查询后迟到的拒绝仅作用于原会话，换号 %s', async (changed) => {
    const scope = effectScope()
    try {
      let epoch = 1
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null), sessionEpoch: () => epoch }))!
      let reject!: (reason: unknown) => void
      query.mockReturnValueOnce(new Promise((_, fail) => { reject = fail }))
        .mockResolvedValueOnce({ data: [{ id: 2, bah: '456' }] })
      archive.searchBah.value = '123'
      const old = archive.loadImages()
      if (changed) { epoch++ }
      archive.searchBah.value = '456'
      await archive.loadImages()
      expect(archive.images.value).toHaveLength(1)
      reject({ code: 401 })
      await old
      expect(archive.images.value).toHaveLength(changed ? 1 : 0)
      expect(access.clear).toHaveBeenCalledTimes(changed ? 0 : 1)
    }
    finally { scope.stop() }
  })

  it('拒绝访问时不追加失败历史', async () => {
    query.mockRejectedValueOnce({ code: 401 })
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchBah.value = '123'
      await archive.loadImages()
      expect(access.history).not.toHaveBeenCalled()
      expect(access.clear).toHaveBeenCalled()
      expect(archive.searchBah.value).toBe('')
    }
    finally { scope.stop() }
  })
  it('does not roll back the next archive when a previous classification fails', async () => {
    let reject!: (reason: Error) => void
    update.mockReturnValueOnce(new Promise((_, fail) => { reject = fail }))
    query.mockResolvedValueOnce({ data: [{ id: 1, bah: '123', btype: 1 }] })
      .mockResolvedValueOnce({ data: [{ id: 2, bah: '456', btype: 3 }] })
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchBah.value = '123'
      await archive.loadImages()
      const task = archive.saveImageType(archive.images.value[0], 2)
      archive.searchBah.value = '456'
      await archive.loadImages()
      reject(new Error('synthetic old write failure'))
      await task
      expect(archive.images.value).toMatchObject([{ id: 2, btype: 3 }])
    }
    finally { scope.stop() }
  })
  it.each(['failure', 'session'])('改类未获当前会话确认时保留原类型并允许重试 %s', async (scenario) => {
    let epoch = 1
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null), sessionEpoch: () => epoch }))!
      query.mockResolvedValueOnce({ data: [{ id: 1, bah: '123', btype: 1 }] })
      archive.searchBah.value = '123'
      await archive.loadImages()
      update.mockResolvedValueOnce({ code: scenario === 'failure' ? 409 : 200 })
      const task = archive.saveImageType(archive.images.value[0], 2)
      if (scenario === 'session') { epoch++ }
      await task
      expect(archive.images.value[0].btype).toBe(1)
      expect(archive.savingType.value).toBe(false)
      update.mockResolvedValueOnce({ code: 200 })
      await archive.saveImageType(archive.images.value[0], 2)
      expect(archive.images.value[0].btype).toBe(2)
      expect(update).toHaveBeenCalledTimes(2)
    }
    finally { scope.stop() }
  })
  it('blocks duplicate classification until current write settles and rolls back current failure', async () => {
    let reject!: (reason: Error) => void
    update.mockReturnValue(new Promise((_, fail) => { reject = fail }))
    query.mockResolvedValue({ data: [{ id: 1, bah: '123', btype: 1 }] })
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchBah.value = '123'
      await archive.loadImages()
      const first = archive.saveImageType(archive.images.value[0], 2)
      const second = archive.saveImageType(archive.images.value[0], 3)
      reject(new Error('synthetic failure'))
      await Promise.all([first, second])
      expect(update).toHaveBeenCalledTimes(1)
      expect(archive.images.value).toMatchObject([{ id: 1, btype: 1 }])
      expect(archive.savingType.value).toBe(false)
    }
    finally { scope.stop() }
  })
  it('rejects a late image response after scope disposal', async () => {
    let resolve!: (value: unknown) => void
    query.mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    archive.searchBah.value = '123'
    const task = archive.loadImages()
    scope.stop()
    expect(query.mock.calls[0][4]?.aborted).toBe(true)
    resolve({ data: [{ id: 1, bah: '123' }] })
    await task
    expect(archive.images.value).toEqual([])
    expect(archive.patientList.value).toEqual([])
    expect(archive.loading.value).toBe(false)
  })
  it('invalidates in-flight external image results immediately on session loss', async () => {
    setArchiveAccessMode('external-ticket')
    let resolve!: (value: unknown) => void
    externalQuery.mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    const session = ref<import('@/api/modules/external-archive').ExternalArchiveSession | null>({
      clientId: 'synthetic-client',
      externalUserId: 'synthetic-user',
      allowDownload: false,
      expiresIn: 60,
      cases: [{ bah: '123', sjh: '456' }],
    })
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: session }))!
      archive.searchBah.value = '123'
      archive.searchSjh.value = '456'
      const task = archive.loadImages()
      session.value = null
      resolve({ data: [{ id: 1, bah: '123', sjh: '456' }] })
      await task
      expect(archive.images.value).toEqual([])
      expect(archive.patientList.value).toEqual([])
      expect(archive.archiveCases.value).toEqual([])
      expect(archive.errorMsg.value).toContain('会话已失效')
    }
    finally { scope.stop() }
  })
  it('keeps current successful classification and its original image identity', async () => {
    update.mockResolvedValueOnce({ code: 200 })
    query.mockResolvedValue({ data: [{ id: 1, bah: '123', btype: 1 }, { id: 2, bah: '123', btype: 3 }] })
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchBah.value = '123'
      await archive.loadImages()
      await archive.saveImageType(archive.images.value[0], 2)
      expect(update).toHaveBeenCalledExactlyOnceWith(1, { btype: 2 })
      expect(archive.images.value).toMatchObject([{ id: 1, btype: 2 }, { id: 2, btype: 3 }])
      expect(archive.savingType.value).toBe(false)
    }
    finally { scope.stop() }
  })
  it('clears previous external results on replacement and loads only the new session archive', async () => {
    setArchiveAccessMode('external-ticket')
    const session = ref<import('@/api/modules/external-archive').ExternalArchiveSession | null>({
      clientId: 'synthetic-client',
      externalUserId: 'synthetic-first',
      allowDownload: false,
      expiresIn: 60,
      cases: [{ bah: '123', sjh: '456' }],
    })
    externalQuery.mockResolvedValueOnce({ data: [{ id: 1, bah: '123', sjh: '456' }] })
      .mockResolvedValueOnce({ data: [{ id: 2, bah: '789', sjh: '987' }] })
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: session }))!
      archive.searchBah.value = '123'
      archive.searchSjh.value = '456'
      await archive.loadImages()
      expect(archive.images.value).toMatchObject([{ id: 1 }])
      session.value = { ...session.value!, externalUserId: 'synthetic-second', cases: [{ bah: '789', sjh: '987' }] }
      expect(archive.images.value).toEqual([])
      expect(archive.patientList.value).toEqual([])
      expect(archive.archiveCases.value).toMatchObject([{ bah: '789' }])
      archive.searchBah.value = '789'
      archive.searchSjh.value = '987'
      await archive.loadImages()
      expect(archive.images.value).toMatchObject([{ id: 2 }])
      expect(access.history).not.toHaveBeenCalled()
    }
    finally { scope.stop() }
  })
  it('clears old patient loading when the next search only uses an SJH', async () => {
    let finish: (value: { data: never[] }) => void = () => {}
    patient.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve }))
    query.mockResolvedValueOnce({ data: [{ id: 1, bah: '123' }] }).mockResolvedValueOnce({ data: [{ id: 2, bah: '10000001', sjh: '456' }] })
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    archive.searchBah.value = '123'
    const old = archive.loadImages()
    await Promise.resolve(); await Promise.resolve()
    expect(archive.patientLoading.value).toBe(true)
    archive.searchBah.value = '10000001'; archive.searchSjh.value = '456'
    await archive.loadImages()
    expect(archive.patientLoading.value).toBe(false)
    expect(patient.mock.calls[0][1]?.aborted).toBe(true)
    finish({ data: [] }); await old
    expect(archive.images.value.map(image => image.id)).toEqual([2])
    scope.stop()
  })
  it('ignores a slower previous response after a new query finishes', async () => {
    let resolveOld: (value: unknown) => void = () => {}
    query.mockImplementationOnce(() => new Promise((resolve) => { resolveOld = resolve }))
      .mockResolvedValueOnce({ data: [{ id: 2, bah: '456' }], meta: { requestId: 'new-request' } })
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    archive.searchBah.value = '123'
    const previous = archive.loadImages()
    archive.searchBah.value = '456'
    await archive.loadImages()
    expect(query.mock.calls[0][4]?.aborted).toBe(true)
    expect(query.mock.calls[1][4]?.aborted).toBe(false)
    resolveOld({ data: [{ id: 1, bah: '123' }], meta: { requestId: 'old-request' } })
    await previous
    expect(archive.images.value.map(image => image.id)).toEqual([2])
    expect(archive.requestId.value).toBe('new-request')
    scope.stop()
  })
  it('does not restore old diagnostics after local validation invalidates a pending request', async () => {
    let resolveOld: (value: unknown) => void = () => {}
    query.mockImplementationOnce(() => new Promise((resolve) => { resolveOld = resolve }))
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    archive.searchBah.value = '123'
    const previous = archive.loadImages()

    archive.resetImageLookup('NEEDS_SJH')
    resolveOld({ data: [], meta: { requestId: '0123456789abcdef', reasonCode: 'NO_MATCHING_IMAGES' } })
    await previous

    expect(archive.requestId.value).toBe('')
    expect(archive.lookupReason.value).toBe('NEEDS_SJH')
    expect(archive.submittedImageQuery.value).toBeNull()
    scope.stop()
  })
  it('keeps the image failure context when an old identity lookup fails late', async () => {
    let failOld: (reason: unknown) => void = () => {}
    idCard.mockImplementationOnce(() => new Promise((_, reject) => { failOld = reject }))
    query.mockResolvedValueOnce({ data: [], meta: { requestId: '0123456789abcdef', reasonCode: 'NO_MATCHING_IMAGES' } })
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    const previous = archive.loadArchiveCasesByIdCard('SYNTH-ID')

    archive.searchBah.value = '123'
    await archive.loadImages()
    expect(idCard.mock.calls[0][1]?.aborted).toBe(true)
    failOld(new Error('过期的身份查询错误'))

    expect(await previous).toBeUndefined()
    expect(archive.errorMsg.value).toBe('该病案暂未查询到影像')
    expect(archive.requestId.value).toBe('0123456789abcdef')
    expect(archive.submittedImageQuery.value).toEqual({ bah: '123', sjh: '' })
    expect(archive.idCardLoading.value).toBe(false)
    scope.stop()
  })
  it('keeps patient details with the latest selected archive', async () => {
    let resolveOld: (value: unknown) => void = () => {}
    query.mockImplementationOnce(() => new Promise((resolve) => { resolveOld = resolve }))
      .mockResolvedValueOnce({ data: [{ id: 2, bah: '456' }], meta: { linkedArchiveId: '2' } })
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    archive.searchBah.value = '123'
    const previous = archive.loadImages(false, { bah: '123', sjh: '', name: '合成患者甲', relationState: 'LINKED', archiveId: '1' })
    archive.searchBah.value = '456'
    await archive.loadImages(false, { bah: '456', sjh: '', name: '合成患者乙', relationState: 'LINKED', archiveId: '2' })
    resolveOld({ data: [] })
    await previous

    expect(archive.patientList.value).toMatchObject([{ bah: '456', name: '合成患者乙' }])
    scope.stop()
  })
  it('blocks an unresolved high BAH before querying images and rejects cross-encounter responses', async () => {
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    archive.searchBah.value = '10000001'
    archive.searchSjh.value = '20000001'
    const item = { bah: '10000001', sjh: '20000001', name: 'Synthetic linked', archiveId: '1', relationState: 'LINKED' as const }
    await archive.loadImages(false, { ...item, relationState: 'REVIEW_REQUIRED' })
    expect(query).not.toHaveBeenCalled()
    query.mockResolvedValueOnce({ data: [{ id: 1, bah: '10000001', sjh: '20000002' }] })
    await archive.loadImages(false, item)
    expect(query).toHaveBeenCalledWith('10000001', '20000001', false, undefined, expect.any(AbortSignal))
    expect(archive.images.value).toEqual([])
    expect(archive.patientList.value).toEqual([])
    query.mockResolvedValueOnce({ data: [] })
    await archive.loadImages(false, item)
    expect(archive.patientList.value).toEqual([])
    query.mockResolvedValueOnce({ data: [{ id: 2, bah: '10000001', sjh: '20000001' }], meta: { linkedArchiveId: '2' } })
    await archive.loadImages(false, item)
    expect(archive.images.value).toEqual([])
    expect(archive.patientList.value).toEqual([])
    query.mockResolvedValueOnce({ data: [{ id: 2, bah: '10000001', sjh: '20000001' }], meta: { linkedArchiveId: '1' } })
    await archive.loadImages(false, item)
    expect(archive.patientList.value).toMatchObject([{ name: 'Synthetic linked' }])
    scope.stop()
  })
  it('never selects the first patient from an ambiguous ordinary BAH response', async () => {
    query.mockResolvedValue({ data: [{ id: 1, bah: '123' }] })
    patient.mockResolvedValue({ data: [{ bah: '123' }, { bah: '123' }] } as any)
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    archive.searchBah.value = '123'
    await archive.loadImages()
    expect(archive.images.value).toHaveLength(1)
    expect(archive.patientList.value).toEqual([])
    scope.stop()
  })
  it('自动展示同证件住院，切换前复核成员，已移除的病案不加载', async () => {
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    const current = { bah: '10000001', sjh: '20000001', archiveId: '42', relationState: 'LINKED' }
    const older = { bah: '10000002', sjh: '20000002', archiveId: '43', relationState: 'LINKED' }
    archive.searchSjh.value = current.sjh
    query.mockResolvedValue({ data: [{ id: 1, ...current }], meta: { linkedArchiveId: '42' } })
    exactPatient.mockResolvedValueOnce({ data: { archiveId: '42', state: 'LINKED', patient: current } })
    historyByShelf.mockResolvedValueOnce({ data: [current, older] }).mockResolvedValueOnce({ data: [current] })
    await archive.loadImages()
    expect(archive.archiveCases.value).toEqual([current, older])
    await archive.loadHistorySelection(current.sjh, older.bah, older.sjh)
    expect(query).toHaveBeenCalledTimes(1)
    expect(archive.images.value).toEqual([])
    expect(archive.archiveCases.value).toEqual([])
    expect(archive.errorMsg.value).toContain('关联已变化')
    scope.stop()
  })

  it('上架号冲突、主档不符及迟到的目录都不会覆盖当前住院', async () => {
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    const current = { bah: '10000001', sjh: '20000001', archiveId: '42', relationState: 'LINKED' }
    const prior = { ...current, archiveId: '43', sjh: '20000002' }
    archive.searchSjh.value = current.sjh
    query.mockResolvedValue({ data: [{ id: 1, ...current }], meta: { linkedArchiveId: '42' } })
    exactPatient.mockResolvedValue({ data: { archiveId: '42', state: 'LINKED', patient: current } })
    for (const rows of [[prior, current], [current, current], [{ ...current, archiveId: '12' }, prior]]) {
      historyByShelf.mockResolvedValueOnce({ data: rows })
      await archive.loadImages()
      expect(archive.archiveCases.value).toEqual([])
      expect(archive.images.value).toHaveLength(1)
    }
    let finish!: (result: unknown) => void
    historyByShelf.mockReturnValueOnce(new Promise((resolve) => { finish = resolve }))
    const pending = archive.loadImages()
    await vi.waitFor(() => expect(historyByShelf).toHaveBeenCalledTimes(4))
    archive.resetImageLookup()
    finish({ data: [current, prior] })
    await pending
    expect(archive.archiveCases.value).toEqual([])
    scope.stop()
  })

  it('uses the exact image foreign key for ordinary high BAH and never falls back to BAH', async () => {
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    archive.searchBah.value = '10000001'
    archive.searchSjh.value = '20000001'
    query.mockResolvedValue({ data: [{ id: 1, bah: '10000001', sjh: '20000001' }], meta: { linkedArchiveId: '42' } })
    exactPatient.mockResolvedValueOnce({ data: { archiveId: '42', state: 'LINKED', patient: { bah: '10000001', sjh: '20000001', name: 'Synthetic exact' } } })
    await archive.loadImages()
    expect(exactPatient).toHaveBeenCalledWith('42', '10000001', '20000001', expect.any(AbortSignal))
    expect(archive.patientList.value).toMatchObject([{ name: 'Synthetic exact' }])
    exactPatient.mockResolvedValueOnce({ data: { archiveId: '43', state: 'LINKED', patient: { bah: '10000001', sjh: '20000001' } } })
    await archive.loadImages()
    expect(archive.patientList.value).toEqual([])
    expect(archive.images.value).toHaveLength(1)
    exactPatient.mockRejectedValueOnce(new Error('synthetic audit unavailable'))
    await archive.loadImages()
    expect(archive.patientList.value).toEqual([])
    expect(archive.images.value).toHaveLength(1)
    expect(patient).not.toHaveBeenCalled()
    scope.stop()
  })
  it('rejects all ordinary image rows when they span different encounters', async () => {
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    archive.searchBah.value = '10000001'
    archive.searchSjh.value = '20000001'
    query.mockResolvedValue({ data: [{ id: 1, bah: '10000001', sjh: '20000001' }, { id: 2, bah: '10000001', sjh: '20000002' }], meta: { linkedArchiveId: '42' } })
    await archive.loadImages()
    expect(exactPatient).not.toHaveBeenCalled()
    expect(patient).not.toHaveBeenCalled()
    expect(archive.patientList.value).toEqual([])
    expect(archive.images.value).toEqual([])
    expect(archive.errorMsg.value).toContain('影像与当前住院编号不一致')
    scope.stop()
  })
  it('distinguishes unlinked, inconsistent, unavailable and successful exact patient reads', async () => {
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchBah.value = '10000001'
      archive.searchSjh.value = '20000001'
      query.mockResolvedValue({ data: [{ id: 1, bah: '10000001', sjh: '20000001' }], meta: { linkedArchiveId: '42' } })
      for (const [data, state] of [
        [{ archiveId: '42', state: 'UNLINKED', patient: null }, 'unlinked'],
        [{ archiveId: '43', state: 'UNLINKED', patient: null }, 'review'],
        [{ archiveId: '42', state: 'REVIEW_REQUIRED', patient: null }, 'review'],
        [{ archiveId: '42', state: 'LINKED', patient: { bah: '10000001', sjh: '20000002' } }, 'review'],
        [{ archiveId: '42', state: 'LINKED', patient: { bah: '10000001', sjh: '20000001' } }, 'linked'],
      ] as const) {
        exactPatient.mockResolvedValueOnce({ data })
        await archive.loadImages()
        expect(archive.patientReadState.value).toBe(state)
        expect(archive.images.value).toHaveLength(1)
        expect(archive.patientList.value).toHaveLength(state === 'linked' ? 1 : 0)
      }
      exactPatient.mockRejectedValueOnce(new Error('synthetic unavailable'))
      await archive.loadImages()
      expect(archive.patientReadState.value).toBe('unavailable')
      expect(archive.patientList.value).toEqual([])
      archive.resetImageLookup()
      expect(archive.patientReadState.value).toBe('idle')
    }
    finally { scope.stop() }
  })
  it('clears old images synchronously before the next encounter response', async () => {
    let finish!: (value: unknown) => void
    query.mockResolvedValueOnce({ data: [{ id: 1, bah: '123' }] })
      .mockReturnValueOnce(new Promise((resolve) => { finish = resolve }))
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchBah.value = '123'
      await archive.loadImages()
      expect(archive.images.value).toHaveLength(1)
      archive.searchBah.value = '456'
      const pending = archive.loadImages()
      expect(archive.images.value).toEqual([])
      expect(archive.patientList.value).toEqual([])
      finish({ data: [{ id: 2, bah: '456' }] })
      await pending
      expect(archive.images.value).toMatchObject([{ id: 2 }])
    }
    finally { scope.stop() }
  })
  it('does not restore a late patient observation after a new image lookup', async () => {
    let resolve!: (value: unknown) => void
    exactPatient.mockReturnValueOnce(new Promise((yes) => { resolve = yes }))
    query.mockResolvedValueOnce({ data: [{ id: 1, bah: '10000001', sjh: '20000001' }], meta: { linkedArchiveId: '42' } })
      .mockResolvedValueOnce({ data: [{ id: 2, bah: '10000002', sjh: '20000002' }] })
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchBah.value = '10000001'
      archive.searchSjh.value = '20000001'
      const old = archive.loadImages()
      await vi.waitFor(() => expect(exactPatient).toHaveBeenCalledTimes(1))
      archive.searchBah.value = '10000002'
      archive.searchSjh.value = '20000002'
      await archive.loadImages()
      expect(exactPatient.mock.calls[0][3]?.aborted).toBe(true)
      resolve({ data: { archiveId: '42', state: 'LINKED', patient: { bah: '10000001', sjh: '20000001' } } })
      await old
      expect(archive.patientReadState.value).toBe('review')
      expect(archive.patientList.value).toEqual([])
      expect(archive.images.value).toMatchObject([{ id: 2 }])
    }
    finally { scope.stop() }
  })
  it('shelf-only lookup with contradictory low BAH scan cannot attach a patient', async () => {
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchSjh.value = '456'
      query.mockResolvedValueOnce({ data: [{ id: 1, bah: '123', sjh: '123' }], meta: { linkedArchiveId: '42' } })
      await archive.loadImages()
      expect(exactPatient).not.toHaveBeenCalled()
      expect(patient).not.toHaveBeenCalled()
      expect(archive.images.value).toEqual([])
      expect(archive.errorMsg.value).toContain('影像与当前住院编号不一致')
    }
    finally { scope.stop() }
  })
  it('does not accept a legacy singleton with conflicting source shelf', async () => {
    query.mockResolvedValue({ data: [{ id: 1, bah: '123' }] })
    patient.mockResolvedValueOnce({ data: [{ bah: '123', sjh: '456' }] } as any)
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchBah.value = '123'
      await archive.loadImages()
      expect(archive.patientList.value).toEqual([])
      expect(archive.patientReadState.value).toBe('review')
      expect(archive.images.value).toHaveLength(1)
    }
    finally { scope.stop() }
  })
  it('does not fall back to BAH on malformed image identity proof', async () => {
    query.mockResolvedValue({ data: [{ id: 1, bah: '123' }], meta: { linkedArchiveId: 42 } })
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchBah.value = '123'
      await archive.loadImages()
      expect(exactPatient).not.toHaveBeenCalled()
      expect(patient).not.toHaveBeenCalled()
      expect(archive.patientReadState.value).toBe('review')
    }
    finally { scope.stop() }
  })
  it('shows malformed responses as failures instead of claiming there are no images', async () => {
    query.mockResolvedValue({ data: { unexpected: true }, meta: { requestId: 'schema-error' } })
    const scope = effectScope()
    const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
    archive.searchBah.value = '123'
    await archive.loadImages()
    expect(archive.errorMsg.value).toContain('响应格式异常')
    expect(archive.requestId.value).toBe('schema-error')
    scope.stop()
  })
  it('优先按服务端原因码识别目录上限，拒绝展示来源错误原文', async () => {
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      archive.searchSjh.value = '20000001'
      query.mockResolvedValue({ data: [] })
      historyByShelf.mockRejectedValueOnce({ response: { status: 409, data: { message: '合成内部错误', meta: { reasonCode: 'ARCHIVE_HISTORY_LIMIT' } } } })
      await archive.loadImages()
      expect(archive.historyNotice.value).toEqual({ text: '历史病案数量超过上限，请按次查询' })
      historyByShelf.mockRejectedValueOnce({ response: { status: 409, data: { message: '合成内部错误' } } })
      await archive.loadImages()
      expect(archive.historyNotice.value).toEqual({ text: '历史病案归属待核实' })
      await archive.loadImages()
      expect(archive.historyNotice.value).toBeUndefined()
    }
    finally { scope.stop() }
  })
  it.each([401, 403])('目录重试收到 %i 清空原患者、影像和提示', async (status) => {
    const scope = effectScope()
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null) }))!
      const current = { bah: '10000001', sjh: '20000001', archiveId: '42', relationState: 'LINKED' }
      archive.searchSjh.value = current.sjh
      query.mockResolvedValue({ data: [{ id: 1, ...current }], meta: { linkedArchiveId: '42' } })
      exactPatient.mockResolvedValueOnce({ data: { archiveId: '42', state: 'LINKED', patient: current } })
      historyByShelf.mockRejectedValueOnce({ response: { status: 503 } }).mockRejectedValueOnce({ response: { status } })
      await archive.loadImages()
      expect(archive.images.value).toHaveLength(1)
      expect(archive.patientList.value).toHaveLength(1)
      await archive.historyNotice.value!.retry!()
      expect(archive.images.value).toEqual([])
      expect(archive.patientList.value).toEqual([])
      expect(archive.historyNotice.value).toBeUndefined()
      expect(archive.errorMsg.value).toContain('权限')
    }
    finally { scope.stop() }
  })
  it('目录重试仅对当前查询和账号有效，迟到响应不覆盖其他查询', async () => {
    const scope = effectScope()
    let epoch = 1
    try {
      const archive = scope.run(() => useArchiveImages({ externalSession: ref(null), sessionEpoch: () => epoch }))!
      archive.searchSjh.value = '20000001'
      query.mockResolvedValue({ data: [] })
      let finish!: (response: unknown) => void
      historyByShelf.mockRejectedValueOnce({ code: 503 }).mockReturnValueOnce(new Promise((resolve) => { finish = resolve }))
      await archive.loadImages()
      const retry = archive.historyNotice.value!.retry!
      const pending = retry()
      await retry()
      expect(historyByShelf).toHaveBeenCalledTimes(2)
      archive.searchSjh.value = '20000002'
      historyByShelf.mockRejectedValueOnce({ code: 503 })
      await archive.loadImages()
      const fresh = archive.historyNotice.value!.retry!
      finish({ data: [] })
      await pending
      expect(archive.historyNotice.value?.retry).toBe(fresh)
      await retry()
      epoch++
      await fresh()
      expect(historyByShelf).toHaveBeenCalledTimes(3)
    }
    finally { scope.stop() }
  })
})
