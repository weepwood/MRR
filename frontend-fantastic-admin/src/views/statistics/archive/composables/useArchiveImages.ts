import type { Ref } from 'vue'
import type { GalleryImage, PatientInfo, PatientReadState } from '../types'
import type { ExternalArchiveCase, ExternalArchiveSession } from '@/api/modules/external-archive'
import type { IdCardArchiveCase, IdCardArchiveSearchResponse } from '@/api/modules/search'
import type { ApiResult, BAHImageData } from '@/api/types'
import { ElMessage } from 'element-plus'
import { onScopeDispose, ref, shallowRef, watch } from 'vue'
import {
  externalArchiveSession,
  getExternalArchiveImages,
} from '@/api/modules/external-archive'
import { getImgByCode, updateImageType } from '@/api/modules/image'
import {
  getArchiveCasesByIdCard,
  getArchiveCasesByToken,
  getArchiveHistory,
  getPatientByArchive,
  getPatientByBah,
} from '@/api/modules/search'
import { addArchiveSearchHistory, captureArchiveSearchHistorySession, clearArchiveSearchHistory } from '@/features/archive/lookup/useArchiveSearchHistory'
import { archiveAccessMode } from '@/utils/archive-access-mode'
import { canSelectArchiveCase, chooseArchiveCase } from '@/utils/archive-case-selection'
import { clearArchiveCaseLocalState } from '@/utils/archive-local-state'
import useAuth from '@/utils/composables/useAuth'
import { isArchiveIdentityId, observeImageEncounter, readEncounterIdentity, sameReadEncounter } from '@/utils/encounter-read-identity'
import { isSafeArchiveLinkToken } from '@/utils/identifier-input'
import {
  normalizeMedicalRecordCode,
  requiresSjhForBah,
  resolveArchiveLookup,
  toMedicalRecordCodeSearchTerm,
} from '@/utils/medical-record-code'
import { getRawRequestErrorMessage, getRequestErrorMessage, getRequestErrorStatus } from '@/utils/request-error-message'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { readArchiveImageVersion, resolveImageUrl, writeArchiveImageVersion } from '../constants'
import { admissionTimeText } from '../utils/admission-time'
import { useArchiveZip } from './useArchiveZip'

export interface UseArchiveImagesOptions {
  sessionEpoch?: () => number
  sessionCurrent?: () => boolean
  externalSession?: Readonly<Ref<ExternalArchiveSession | null | undefined>>
}

const EXTERNAL_CASE_TOKEN = 'external-ticket'

function asResult<T>(promise: Promise<unknown>): Promise<ApiResult<T>> {
  return promise as unknown as Promise<ApiResult<T>>
}

function externalCaseToArchiveCase(item: ExternalArchiveCase): IdCardArchiveCase {
  return {
    bah: normalizeMedicalRecordCode(item.bah),
    sjh: normalizeMedicalRecordCode(item.sjh || ''),
    name: item.patientName,
    department: item.department,
    admissionTime: item.admissionTime,
  }
}

export function useArchiveImages(options: UseArchiveImagesOptions = {}) {
  const { auth } = useAuth()
  const images = shallowRef<GalleryImage[]>([])
  const patientList = shallowRef<PatientInfo[]>([])
  const archiveCases = shallowRef<IdCardArchiveCase[]>([])
  const historyNotice = shallowRef<{ text: string, retry?: () => Promise<void> }>()
  const loading = ref(false)
  const patientLoading = ref(false)
  const patientReadState = ref<PatientReadState>('idle')
  const idCardLoading = ref(false)
  const savingType = ref(false)
  const errorMsg = ref('')
  const requestId = ref('')
  const lookupReason = ref('')
  const submittedImageQuery = shallowRef<{ bah: string, sjh: string } | null>(null)
  // Preserve the original lookup pair for selection keys and exact external grants.
  const loadedImageQuery = shallowRef<{ bah: string, sjh: string } | null>(null)
  let queryVersion = 0
  // 同一次内部查询的影像和患者读取共用信号，写操作及下载独立执行。
  let lookupController: AbortController | undefined
  function lookupSignal() {
    lookupController ??= new AbortController()
    return lookupController.signal
  }
  let disposed = false
  const searchBah = ref('')
  const searchSjh = ref('')
  const searchUserId = ref('')
  const searchIdCard = ref('')
  const idCardToken = ref('')
  const maskedIdCard = ref('')

  const sessionSource = options.externalSession || externalArchiveSession
  const currentExternalSession = () => sessionSource.value || null
  const isExternalTicketMode = () => archiveAccessMode.value === 'external-ticket'

  const { bindDownloadArchive, resetArchiveDownload, ...zip } = useArchiveZip({
    images,
    loading,
    idCardLoading,
    loadedImageQuery,
    submittedImageQuery,
    currentExternalSession,
  })

  function clearExternalViewState(message = '') {
    historyNotice.value = undefined
    images.value = []
    patientList.value = []
    patientReadState.value = 'idle'
    archiveCases.value = []
    idCardToken.value = ''
    maskedIdCard.value = ''
    errorMsg.value = message
  }

  function syncExternalArchiveCases(session = currentExternalSession()) {
    if (!session) {
      return false
    }
    archiveCases.value = session.cases.map(externalCaseToArchiveCase)
    idCardToken.value = EXTERNAL_CASE_TOKEN
    maskedIdCard.value = ''
    return true
  }

  function findExternalCase(bah: string, sjh: string): ExternalArchiveCase | undefined {
    const normalizedBah = normalizeMedicalRecordCode(bah)
    const normalizedSjh = normalizeMedicalRecordCode(sjh)
    return currentExternalSession()?.cases.find(item =>
      normalizeMedicalRecordCode(item.bah) === normalizedBah
      && normalizeMedicalRecordCode(item.sjh || '') === normalizedSjh,
    )
  }

  async function loadPatient(bah: string, sjh = ''): Promise<void> {
    const version = queryVersion
    const externalCase = findExternalCase(bah, sjh)
    if (externalCase) {
      patientReadState.value = 'external'
      patientList.value = [{
        bah: normalizeMedicalRecordCode(externalCase.bah),
        name: externalCase.patientName,
        department: externalCase.department,
        admissionTime: externalCase.admissionTime,
      }]
      return
    }

    if (isExternalTicketMode() || currentExternalSession()) {
      patientList.value = []
      return
    }

    if (!bah || requiresSjhForBah(bah)) {
      patientList.value = []
      return
    }
    patientLoading.value = true
    try {
      const res = await getPatientByBah(bah, lookupSignal())
      if (version !== queryVersion) { return }
      const rows = res?.data
      const expected = readEncounterIdentity({ bah })
      const match = !!expected && Array.isArray(rows) && rows.length === 1
        && sameReadEncounter(expected, readEncounterIdentity(rows[0]))
      patientList.value = match ? rows : []
      patientReadState.value = match ? 'legacy' : Array.isArray(rows) ? 'review' : 'unavailable'
    }
    catch (error) {
      if (isSessionAccessDenied(error)) { throw error }
      if (version !== queryVersion) { return }
      patientList.value = []
      patientReadState.value = 'unavailable'
    }
    finally {
      if (version === queryVersion) { patientLoading.value = false }
    }
  }

  async function readHistory(sjh: string) {
    if (disposed || isExternalTicketMode() || currentExternalSession()
      || !auth('search:read') || !auth('record:read')) { return [] }
    const version = queryVersion
    const res = await getArchiveHistory(sjh, lookupSignal())
    if (version !== queryVersion) { return [] }
    const rows = res.data
    if (!Array.isArray(rows)) { throw new TypeError('历史目录格式异常') }
    if (!rows.length) { return [] }
    const ids = new Set<string>()
    const shelves = new Set<string>()
    for (const row of rows) {
      const identity = readEncounterIdentity(row)
      if (!identity?.sjh || row.relationState !== 'LINKED' || !isArchiveIdentityId(row.archiveId)
        || ids.has(row.archiveId) || shelves.has(identity.shelfKey)) { return null }
      ids.add(row.archiveId)
      shelves.add(identity.shelfKey)
    }
    return toMedicalRecordCodeSearchTerm(rows[0]!.sjh) === toMedicalRecordCodeSearchTerm(sjh) ? rows : null
  }

  // A failed directory must never turn a valid image lookup into an empty result.
  async function discoverHistory(sjh: string, bah: string, archiveId?: string) {
    const version = queryVersion
    const epoch = options.sessionEpoch?.()
    const current = () => !disposed && version === queryVersion && epoch === options.sessionEpoch?.()
      && !isExternalTicketMode() && !currentExternalSession() && !idCardToken.value
      && options.sessionCurrent?.() !== false && auth('search:read') && auth('record:read')
    if (!sjh || !current()) { return }
    if (sjh.length > 8) {
      historyNotice.value = { text: '上架号超过 8 位，暂不支持关联历史病案' }
      return
    }
    try {
      const rows = await readHistory(sjh)
      if (!current()) { return }
      historyNotice.value = undefined
      const anchor = rows?.[0]
      if (!rows || (anchor && ((archiveId && anchor.archiveId !== archiveId)
        || (bah && toMedicalRecordCodeSearchTerm(anchor.bah) !== toMedicalRecordCodeSearchTerm(bah))))) {
        historyNotice.value = { text: '历史病案归属待核实' }
        return
      }
      if (rows.length > 1) { archiveCases.value = rows }
    }
    catch (error) {
      if (isSessionAccessDenied(error)) { throw error }
      if (!current()) { return }
      const failure = error as { code?: number, payload?: ApiResult, response?: { data?: ApiResult } } | undefined
      const status = getRequestErrorStatus(error) ?? failure?.code
      if (status === 409 || status === 400) {
        const reason = failure?.response?.data?.meta?.reasonCode ?? failure?.payload?.meta?.reasonCode
        const limit = reason === 'ARCHIVE_HISTORY_LIMIT' || getRawRequestErrorMessage(error).includes('超过上限')
        historyNotice.value = { text: limit ? '历史病案数量超过上限，请按次查询' : '历史病案归属待核实' }
        return
      }
      const retry = async () => {
        if (!current() || historyNotice.value?.retry !== retry) { return }
        historyNotice.value = { text: '正在重试历史病案查询…' }
        try { await discoverHistory(sjh, bah, archiveId) }
        catch (failure) { clearDeniedLookup(failure, epoch) }
      }
      historyNotice.value = { text: '历史病案加载失败', retry }
    }
  }

  // Never treat a stale list item as authorization to switch to a different patient.
  async function loadHistorySelection(origin: string, bah: string, sjh: string, forceRefresh = false) {
    if (disposed || isExternalTicketMode() || currentExternalSession()) { return }
    const epoch = options.sessionEpoch?.()
    // 切换同一份目录时只保留已展示的行和滚动位置。旧目录不参与新影像授权。
    const sameDirectory = !idCardToken.value && !!origin && archiveCases.value[0]?.sjh === origin
      && !!bah && !!sjh && !!chooseArchiveCase(archiveCases.value, bah, sjh)
    const version = resetImageLookup()
    if (!sameDirectory) { clearIdCardSearch() }
    idCardLoading.value = true
    errorMsg.value = ''
    try {
      const rows = await readHistory(origin)
      if (version !== queryVersion) { return }
      const selected = rows && bah && sjh && chooseArchiveCase(rows, bah, sjh)
      if (!selected) {
        clearIdCardSearch()
        errorMsg.value = '历史病案关联已变化，请重新查询'
        return
      }
      archiveCases.value = rows
      searchBah.value = bah
      searchSjh.value = sjh
      await loadImages(forceRefresh, selected)
    }
    catch (error) {
      if (clearDeniedLookup(error, epoch) || version !== queryVersion) { return }
      clearIdCardSearch()
      errorMsg.value = '无法确认历史病案归属，请重新查询'
    }
    finally {
      if (version === queryVersion) { idCardLoading.value = false }
    }
  }

  async function loadExactPatient(archiveId: string, bah: string, sjh: string) {
    const version = queryVersion
    if (!auth('search:read') || !auth('record:read')) {
      patientReadState.value = 'restricted'
      return
    }
    patientLoading.value = true
    try {
      const res = await getPatientByArchive(archiveId, bah, sjh, lookupSignal())
      if (version !== queryVersion) { return }
      const data = res.data
      patientReadState.value = 'review'
      if (!data || data.archiveId !== archiveId) { return }
      if (data.state === 'UNLINKED' && data.patient === null) {
        patientReadState.value = 'unlinked'
        return
      }
      const expected = readEncounterIdentity({ bah, sjh })
      if (data.state !== 'LINKED' || !expected
        || !sameReadEncounter(expected, readEncounterIdentity(data.patient)) || !data.patient) {
        return
      }
      patientList.value = [data.patient]
      patientReadState.value = 'linked'
      await discoverHistory(data.patient.sjh || sjh, bah, archiveId)
    }
    catch (error) {
      if (isSessionAccessDenied(error)) { throw error }
      if (version === queryVersion) {
        patientList.value = []
        patientReadState.value = 'unavailable'
      }
    }
    finally {
      if (version === queryVersion) { patientLoading.value = false }
    }
  }

  function resetImageLookup(reason = '', keepWhole = false) {
    queryVersion++
    historyNotice.value = undefined
    lookupController?.abort()
    lookupController = undefined
    patientReadState.value = 'idle'
    patientList.value = []
    images.value = []
    savingType.value = false
    resetArchiveDownload(keepWhole)
    loading.value = false
    patientLoading.value = false
    idCardLoading.value = false
    requestId.value = ''
    lookupReason.value = reason
    submittedImageQuery.value = null
    loadedImageQuery.value = null
    return queryVersion
  }

  // 查询切换不能吞掉同一会话的拒绝。旧账号或外部票据的回执不能清理新会话。
  function clearDeniedLookup(error: unknown, epoch: number | undefined) {
    if (disposed || epoch !== options.sessionEpoch?.() || isExternalTicketMode() || !isSessionAccessDenied(error)) { return false }
    zip.dismissDownloadJob()
    resetImageLookup()
    clearExternalViewState('访问权限已失效，请重新确认权限')
    searchBah.value = ''
    searchSjh.value = ''
    searchIdCard.value = ''
    clearArchiveCaseLocalState()
    clearArchiveSearchHistory()
    return true
  }

  async function loadImages(forceRefresh = false, archiveCase?: IdCardArchiveCase): Promise<void> {
    if (disposed) { return }
    const epoch = options.sessionEpoch?.()
    const lookup = resolveArchiveLookup(searchBah.value, searchSjh.value)
    const { bah, sjh } = lookup
    if (!archiveCase && !isExternalTicketMode() && !idCardToken.value) { archiveCases.value = [] }
    const previous = loadedImageQuery.value
    const refreshSame = forceRefresh && !archiveCase && previous?.bah === bah && previous.sjh === sjh
    const version = resetImageLookup('', refreshSame)
    const historySession = captureArchiveSearchHistorySession()
    const userid = searchUserId.value.trim()
    const externalSession = currentExternalSession()

    searchBah.value = bah
    searchSjh.value = sjh

    if (isExternalTicketMode() && !externalSession) {
      clearExternalViewState('外部影像会话已失效，请重新发起访问')
      return
    }

    if (lookup.validationMessage) {
      loading.value = false
      patientLoading.value = false
      images.value = []
      patientList.value = []
      lookupReason.value = requiresSjhForBah(bah) && !sjh ? 'NEEDS_SJH' : 'INVALID_INPUT'
      errorMsg.value = lookup.validationMessage
      ElMessage.warning(lookup.validationMessage)
      return
    }

    // 外部 Ticket 授权以 bah + sjh 精确匹配。普通档案查询会对小于
    // 10000000 的 bah 省略 sjh，但那会使外部接口无法匹配已授权的组合。
    const requestBah = externalSession || (archiveCase && requiresSjhForBah(bah)) ? bah : lookup.requestBah || ''
    const requestSjh = externalSession ? sjh : lookup.requestSjh || ''
    if (externalSession && !findExternalCase(bah, sjh)) {
      images.value = []
      patientList.value = []
      errorMsg.value = '当前外部会话未授权访问该病案'
      return
    }

    if (!externalSession && archiveCase && (!canSelectArchiveCase(archiveCase)
      || toMedicalRecordCodeSearchTerm(archiveCase.bah) !== toMedicalRecordCodeSearchTerm(bah)
      || toMedicalRecordCodeSearchTerm(archiveCase.sjh) !== toMedicalRecordCodeSearchTerm(sjh))) {
      images.value = []
      lookupReason.value = 'INVALID_INPUT'
      errorMsg.value = '当前住院记录待核实，不能直接定位影像'
      return
    }

    if (externalSession) { bindDownloadArchive(requestBah, requestSjh) }

    if (!externalSession) {
      submittedImageQuery.value = { bah: requestBah, sjh: requestSjh }
    }
    loading.value = true
    errorMsg.value = ''
    try {
      const res = externalSession
        ? await getExternalArchiveImages(requestBah, requestSjh || undefined, forceRefresh)
        : await asResult<BAHImageData[]>(getImgByCode(
            requestBah || undefined,
            requestSjh || undefined,
            forceRefresh,
            userid || undefined,
            lookupSignal(),
          ))
      if (version !== queryVersion) { return }
      requestId.value = res?.meta?.requestId || ''
      lookupReason.value = res?.meta?.reasonCode || ''
      if (!Array.isArray(res?.data)) { throw new TypeError('服务响应格式异常，请联系管理员并提供追踪编号') }
      const rawList = res.data
      const identity = !externalSession && rawList.length
        ? observeImageEncounter(rawList, { bah, sjh: requestSjh })
        : null
      if (!externalSession && ((archiveCase && !canSelectArchiveCase(archiveCase))
        || (rawList.length > 0 && !identity))) {
        throw new Error('影像与当前住院编号不一致，请重新核实')
      }
      if (!externalSession && archiveCase?.relationState === 'LINKED' && rawList.length
        && res.meta?.linkedArchiveId !== archiveCase.archiveId) {
        throw new Error('影像外键关联尚未确认或与当前住院不符，请重新核实')
      }
      let cacheBuster = readArchiveImageVersion(requestBah, requestSjh)
      if (forceRefresh) {
        cacheBuster = Date.now()
        writeArchiveImageVersion(requestBah, requestSjh, cacheBuster)
      }
      images.value = rawList.map((item: BAHImageData) => ({
        ...item,
        bah: normalizeMedicalRecordCode(item.bah),
        sjh: normalizeMedicalRecordCode(item.sjh),
        // 外部调阅与内容网关（ADR-0009）都返回 /api/ 相对地址，统一按 API 基址解析；
        // 直连模式返回的影像源绝对地址不受影响。
        imageUrl: resolveImageUrl(
          item,
          cacheBuster,
          import.meta.env.DEV ? '/proxy' : import.meta.env.VITE_APP_API_BASEURL,
        ),
      }))
      // 按上架号检索时请求可省略病案号，整档 ZIP 绑定的却是已核实的影像病案号。
      if (!externalSession && images.value.length) { bindDownloadArchive(images.value[0].bah ?? '', requestSjh) }
      loadedImageQuery.value = images.value.length ? { bah, sjh } : null
      const patientBah = normalizeMedicalRecordCode(rawList[0]?.bah || bah)
      if (externalSession) {
        if (rawList.length) { await loadPatient(patientBah, requestSjh || sjh) }
      }
      else if (!rawList.length && !archiveCase && requestSjh) {
        await discoverHistory(requestSjh, bah)
      }
      else if (rawList.length && !archiveCase) {
        patientReadState.value = 'review'
        if (identity) {
          const linkedId = res.meta?.linkedArchiveId
          if (isArchiveIdentityId(linkedId)) {
            await loadExactPatient(linkedId, identity.bah, identity.high ? identity.sjh : '')
          }
          else if (linkedId == null && !identity.high) {
            await loadPatient(identity.bah)
          }
        }
      }
      else if (rawList.length && archiveCase?.relationState === 'LINKED') {
        setPatientFromArchiveCase(archiveCase)
        patientReadState.value = 'linked'
      }
      else if (rawList.length) {
        patientReadState.value = 'review'
      }
      if (version !== queryVersion) { return }

      if (!externalSession) {
        const firstImage = images.value[0]
        if (firstImage) {
          addArchiveSearchHistory({
            bah: firstImage.bah || bah,
            sjh: firstImage.sjh || requestSjh,
            imageCount: images.value.length,
          }, historySession)
        }
        else {
          addArchiveSearchHistory({
            bah,
            sjh: requestSjh,
            status: 'failure',
            failureReason: '未查询到影像',
          }, historySession)
        }
      }

      if (!images.value.length) {
        // 外调及旧接口可能只返回空数组，只有校验通过的成功响应可以推断无匹配。
        lookupReason.value ||= 'NO_MATCHING_IMAGES'
        errorMsg.value = '该病案暂未查询到影像'
      }
    }
    catch (err: unknown) {
      if ((!externalSession && clearDeniedLookup(err, epoch)) || version !== queryVersion) { return }
      const failed = err as { payload?: ApiResult, response?: { data?: ApiResult, headers?: Record<string, unknown> } }
      requestId.value = failed.payload?.meta?.requestId || failed.response?.data?.meta?.requestId || String(failed.response?.headers?.['x-request-id'] || '') || requestId.value
      loadedImageQuery.value = null
      const reason = failed.payload?.meta?.reasonCode || failed.response?.data?.meta?.reasonCode
      lookupReason.value = reason && reason !== 'NO_MATCHING_IMAGES' ? reason : 'QUERY_FAILED'
      errorMsg.value = getRequestErrorMessage(err)
      images.value = []
      patientList.value = []
      patientReadState.value = 'idle'
      if (!externalSession) {
        addArchiveSearchHistory({
          bah,
          sjh: requestSjh,
          status: 'failure',
          failureReason: '查询失败',
        }, historySession)
      }
    }
    finally {
      if (version === queryVersion) {
        loading.value = false
        if (!loadedImageQuery.value) { resetArchiveDownload() }
      }
    }
  }

  function applyArchiveCaseResponse(data: IdCardArchiveSearchResponse | undefined) {
    idCardToken.value = data?.token || ''
    maskedIdCard.value = data?.maskedIdCard || ''
    archiveCases.value = Array.isArray(data?.cases) ? data.cases : []
  }

  async function loadArchiveCasesByIdCard(idCard: string): Promise<IdCardArchiveSearchResponse | null | undefined> {
    if (disposed || isExternalTicketMode()) {
      return null
    }
    const epoch = options.sessionEpoch?.()
    const version = resetImageLookup()
    clearIdCardSearch()
    if (!hasPermission('search:read') || !hasPermission('record:read')) {
      errorMsg.value = '缺少病案搜索或读取权限'
      return null
    }
    idCardLoading.value = true
    errorMsg.value = ''
    try {
      const res = await asResult<IdCardArchiveSearchResponse>(getArchiveCasesByIdCard(idCard, lookupSignal()))
      if (version !== queryVersion) { return undefined }
      const data = res?.data
      if (data?.cases?.length && !isSafeArchiveLinkToken(data.token, idCard)) {
        errorMsg.value = '身份证查询链接无效，请重新查询'
        return null
      }
      applyArchiveCaseResponse(data)
      if (!archiveCases.value.length) {
        errorMsg.value = '未查询到该患者的影像病案'
      }
      return data || null
    }
    catch (err: unknown) {
      if (clearDeniedLookup(err, epoch)) { return null }
      if (version !== queryVersion) { return undefined }
      applyArchiveCaseResponse(undefined)
      errorMsg.value = (err as { message?: string })?.message || '身份证查询失败'
      return null
    }
    finally {
      if (version === queryVersion) { idCardLoading.value = false }
    }
  }

  async function loadArchiveCasesByToken(token: string): Promise<IdCardArchiveSearchResponse | null | undefined> {
    if (disposed) { return null }
    const externalSession = currentExternalSession()
    if (isExternalTicketMode()) {
      if (!externalSession || token !== EXTERNAL_CASE_TOKEN) {
        clearExternalViewState('外部影像会话已失效，请重新发起访问')
        return null
      }
      syncExternalArchiveCases(externalSession)
      return {
        token: EXTERNAL_CASE_TOKEN,
        maskedIdCard: '',
        cases: archiveCases.value,
      }
    }
    const epoch = options.sessionEpoch?.()
    const version = resetImageLookup()
    clearIdCardSearch()
    if (!hasPermission('search:read') || !hasPermission('record:read')) {
      errorMsg.value = '缺少病案搜索或读取权限'
      return null
    }
    idCardLoading.value = true
    errorMsg.value = ''
    try {
      const res = await asResult<IdCardArchiveSearchResponse>(getArchiveCasesByToken(token, lookupSignal()))
      if (version !== queryVersion) { return undefined }
      const data = res?.data
      if (!data || !token || data.token !== token || !Array.isArray(data.cases)) {
        errorMsg.value = '身份证查询链接无效或已过期，请重新查询'
        return null
      }
      applyArchiveCaseResponse(data)
      if (!archiveCases.value.length) {
        errorMsg.value = '未查询到该患者的影像病案'
      }
      return data || null
    }
    catch (err: unknown) {
      if (clearDeniedLookup(err, epoch)) { return null }
      if (version !== queryVersion) { return undefined }
      applyArchiveCaseResponse(undefined)
      const failure = err as { code?: number, response?: { status?: number, data?: { code?: number } } }
      const code = failure?.response?.data?.code ?? failure?.code ?? failure?.response?.status
      errorMsg.value = code === 400
        ? '身份证查询链接无效或已过期，请重新查询'
        : '无法恢复档案，请检查网络和访问权限后重新查询'
      return null
    }
    finally {
      if (version === queryVersion) { idCardLoading.value = false }
    }
  }

  function setPatientFromArchiveCase(archiveCase: IdCardArchiveCase) {
    patientList.value = [{
      id: archiveCase.patientRecordId,
      bah: archiveCase.bah,
      name: archiveCase.name,
      department: archiveCase.department,
      admissionTime: admissionTimeText(archiveCase),
    }]
  }

  function clearIdCardSearch() {
    historyNotice.value = undefined
    if (isExternalTicketMode()) {
      if (!syncExternalArchiveCases()) {
        clearExternalViewState('外部影像会话已失效，请重新发起访问')
      }
      return
    }
    archiveCases.value = []
    idCardToken.value = ''
    maskedIdCard.value = ''
  }

  async function saveImageType(img: GalleryImage, nextType: number): Promise<void> {
    if (archiveAccessMode.value !== 'internal') {
      ElMessage.warning('外部影像会话为只读模式，不能修改图片类型')
      return
    }
    if (!img?.id) {
      ElMessage.warning('当前影像缺少记录 ID，无法修改类型')
      return
    }
    if (disposed || savingType.value || loading.value || idCardLoading.value) { return }
    const id = img.id
    const index = images.value.findIndex(item => item.id === id)
    if (index < 0 || images.value[index] !== img) { return }
    if (!hasPermission('record:edit') || img.btype === nextType) { return }
    const epoch = options.sessionEpoch?.()
    const version = queryVersion
    const sameQuery = () => !disposed && version === queryVersion
    const current = () => sameQuery() && epoch === options.sessionEpoch?.()
    savingType.value = true
    try {
      const result = await updateImageType(id, { btype: nextType })
      if (result?.code !== 200) { throw result }
      if (!current() || !hasPermission('record:edit') || images.value[index] !== img) { return }
      const next = images.value.slice()
      next[index] = { ...img, btype: nextType }
      images.value = next
      ElMessage.success('影像类型已更新')
    }
    catch (err: unknown) {
      if (clearDeniedLookup(err, epoch) || !current()) { return }
      ElMessage.error('类型更新失败，请重新查询后确认')
    }
    finally {
      if (sameQuery()) { savingType.value = false }
    }
  }

  watch(sessionSource, (session, previous) => {
    if (session !== previous && (session || previous || isExternalTicketMode())) {
      resetImageLookup()
      clearExternalViewState()
    }
    if (session) {
      syncExternalArchiveCases(session)
      return
    }
    if (isExternalTicketMode()) {
      clearExternalViewState('外部影像会话已失效，请重新发起访问')
    }
  }, { immediate: true, flush: 'sync' })

  onScopeDispose(() => {
    disposed = true
    resetImageLookup()
    clearExternalViewState()
  })

  return {
    images,
    patientList,
    archiveCases,
    historyNotice,
    loading,
    patientLoading,
    patientReadState,
    idCardLoading,
    ...zip,
    savingType,
    errorMsg,
    requestId,
    lookupReason,
    submittedImageQuery,
    loadedImageQuery,
    searchBah,
    searchSjh,
    searchUserId,
    searchIdCard,
    idCardToken,
    maskedIdCard,
    loadImages,
    resetImageLookup,
    getImageLookupVersion: () => queryVersion,
    loadArchiveCasesByIdCard,
    loadArchiveCasesByToken,
    loadHistorySelection,
    clearIdCardSearch,
    saveImageType,
  }
}
