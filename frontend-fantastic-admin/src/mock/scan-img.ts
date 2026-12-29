import { defineFakeRoute } from 'vite-plugin-fake-server/client'
import { MEDICAL_RECORD_TYPES } from '@/constants/medical-record-types'
import { requiresSjhForBah, toMedicalRecordCodeSearchTerm } from '@/utils/medical-record-code'
import { createMockArchiveHistory } from '../mock-support/archive-history'
import { ARCHIVE_BAH, archiveImages, findSyntheticArchiveImage, historyStays, LARGE_ARCHIVE_BAH, lookupMockArchiveImages, materializeArchiveImage, SPECIAL_ARCHIVE_BAH, specialArchivePatient, syntheticArchiveImages, syntheticArchivePatients } from '../mock-support/archive-images'
import { pageSvg, specialPageSvg } from '../mock-support/image'
import { demoRecords } from '../mock-support/records'
import { demoError, demoOk } from '../mock-support/response'

/**
 * 影像查询页（/idcard/:idCard，views/idcard）与影像档案袋（/archive，views/statistics/archive）的合成数据。
 *
 * - 身份证号与病案号都是明显的占位值，不对应任何真实患者；
 * - 图片是内联 SVG（data URI），不依赖后端、NAS 或 OSS，Pages 模式的 CSP 下也能显示；
 * - 覆盖：可访问区间内 / 区间外病案、多个类型、计数为 0 的类型、一张损坏的图片。
 *
 * 可访问区间由页面写死为 [00787327, 00855320]（views/idcard/ScanWorkspace.vue）。
 *
 * 用法：pnpm dev:mock 后打开 /idcard，在表单输入合成号码 000000200001010001；
 * 输入合成号码 000000200001010002 可验证无病案空态；旧深链保留兼容。
 *
 * 档案袋：打开 /archive?bah=00800001（14 张、4 个类型，可全屏看图、改分类、收藏）；
 * 共享扫描记录（如 SJH 90000001）也可查询档案袋；未知编号返回空结果。
 * 档案袋使用自包含合成 SVG，刷新时不得向 data URI 追加 HTTP 缓存参数。
 */

function ok<T>(data: T, message = '操作成功') {
  return { code: 200, message, data, timestamp: new Date().toISOString() }
}

const MOCK_SCAN_IMG_ID_CARD = '000000200001010001'

const records = syntheticArchivePatients

// The legacy reader keeps its intentionally corrupt fifth thumbnail, while the
// regular dossier uses the same canonical image identity and valid source.
const BROKEN_IMAGE_URL = 'data:image/png;base64,broken'

// ==================== 影像档案袋 ====================

const archiveHistory = createMockArchiveHistory(demoRecords.scans)
let archiveHistoryId = archiveHistory.length + 1

function svgMarkup(bah: string, page: number, typeLabel: string) {
  return decodeURIComponent((bah === SPECIAL_ARCHIVE_BAH ? specialPageSvg : pageSvg)(bah, page, typeLabel).replace('data:image/svg+xml;charset=utf-8,', ''))
}

function lookupMeta(reasonCode?: string) {
  return { requestId: `mock${Date.now().toString(16)}`, lookupStrategy: 'LEGACY_CODE', ...(reasonCode ? { reasonCode } : {}) }
}

export default defineFakeRoute([
  // 必须排在 /api/v1/img/:bah 之前，否则 search 会被当成病案号
  {
    url: '/api/v1/img/search',
    response: ({ query }) => {
      const bah = toMedicalRecordCodeSearchTerm(query?.bah)
      const sjh = toMedicalRecordCodeSearchTerm(query?.sjh)
      if (!bah && !sjh) {
        return { ...ok([]), meta: lookupMeta('INVALID_INPUT') }
      }
      if (requiresSjhForBah(bah) && !sjh) {
        return { ...ok([]), meta: lookupMeta('NEEDS_SJH') }
      }
      const images = lookupMockArchiveImages(demoRecords.scans, bah, sjh)
      // Explicit synthetic dossier fixtures share this defined identity contract with archive-cases.local.
      const linked = images.length && !sjh
        ? syntheticArchivePatients.find(item =>
            toMedicalRecordCodeSearchTerm(item.bah) === bah && images.every(image => toMedicalRecordCodeSearchTerm(image.bah) === bah))
        : historyStays.find(item => item.sjh === sjh && images.length > 0 && images.every(image => item.bah === image.bah && item.sjh === image.sjh))
      return { ...ok(images), meta: { ...lookupMeta(images.length ? undefined : 'NO_MATCHING_IMAGES'), ...(linked ? { linkedArchiveId: String(linked.id), lookupStrategy: 'ARCHIVE_ID_EXACT' } : {}) } }
    },
  },
  {
    url: '/api/v1/img/image/:bah/:brxh/:folder/:filename',
    response: ({ params }) => {
      const bah = String(params.bah)
      if (requiresSjhForBah(bah)) { return demoError(400, '旧路径无法唯一识别该病案') }
      const match = syntheticArchiveImages().filter(row => toMedicalRecordCodeSearchTerm(row.bah) === toMedicalRecordCodeSearchTerm(bah)
        && row.brxh === String(params.brxh) && row.filename === String(params.filename) && String(params.folder) === '26.07.13')
      return match.length === 1 ? demoOk({ svg: decodeURIComponent(materializeArchiveImage(match[0]).img_url.split(',')[1]) }) : demoError(404, '未找到唯一演示影像')
    },
  },
  {
    url: '/api/v1/img/image/:cx',
    response: () => demoError(410, '旧 CX 路径不再提供影像，请使用扫描记录 ID'),
  },
  {
    url: '/api/v1/img/oss-image/:id',
    response: ({ params }) => {
      const id = Number(params.id)
      const scan = demoRecords.scans.find(row => row.id === id && row.uploadFlag !== 0) ?? findSyntheticArchiveImage(id)
      return scan ? demoOk({ svg: svgMarkup(scan.bah, scan.pages, MEDICAL_RECORD_TYPES.find(type => type.value === scan.btype)?.label ?? '未分类') }) : demoError(404, '未找到有效演示影像')
    },
  },
  {
    url: '/api/v1/img/content/:id',
    headers: { 'content-type': 'image/svg+xml; charset=utf-8', 'cache-control': 'no-store' },
    response: ({ params }, _req, res) => {
      const scan = demoRecords.scans.find(row => row.id === Number(params.id) && row.uploadFlag !== 0) ?? findSyntheticArchiveImage(Number(params.id))
      if (!scan) {
        if (res) { res.statusCode = 404 }
        return ''
      }
      return svgMarkup(scan.bah, scan.pages, MEDICAL_RECORD_TYPES.find(type => type.value === scan.btype)?.label ?? '未分类')
    },
  },
  {
    url: '/mock-images/:bah/:page',
    headers: { 'content-type': 'image/svg+xml; charset=utf-8', 'cache-control': 'no-store' },
    response: ({ params }) => {
      const page = Number.parseInt(String(params.page), 10) || 1
      const image = archiveImages.find(item => item.pages === page)
      const label = MEDICAL_RECORD_TYPES.find(item => item.value === image?.btype)?.label ?? '未分类'
      return svgMarkup(String(params.bah), page, label)
    },
  },
  {
    url: '/api/v1/search/archive-patient/:archiveId',
    response: ({ params, query }) => {
      const archiveId = String(params.archiveId)
      const stay = historyStays.find(item => String(item.id) === archiveId)
      if (stay && query?.bah === stay.bah && query?.sjh === stay.sjh) {
        return ok({ archiveId, state: 'LINKED', patient: { bah: stay.bah, sjh: stay.sjh, name: stay.name, department: stay.department, admissionTime: stay.admissionTime } })
      }
      const fixture = syntheticArchivePatients.find(item => String(item.id) === archiveId)
      if (!fixture) { return ok({ archiveId, state: 'REVIEW_REQUIRED', patient: null }) }
      if (toMedicalRecordCodeSearchTerm(query?.bah) !== toMedicalRecordCodeSearchTerm(fixture.bah) || String(query?.sjh || '')) {
        return ok({ archiveId, state: 'REVIEW_REQUIRED', patient: null })
      }
      return ok({ archiveId, state: 'LINKED', patient: { bah: fixture.bah, sjh: '', name: fixture.name, department: fixture.department, admissionTime: fixture.admissionTime } })
    },
  },
  {
    url: '/api/v1/search/patient/:bah',
    response: ({ params }) => {
      const bah = toMedicalRecordCodeSearchTerm(params.bah)
      if (bah === toMedicalRecordCodeSearchTerm(LARGE_ARCHIVE_BAH)) {
        return ok([{ id: 990600000, bah: LARGE_ARCHIVE_BAH, name: '合成长病案', department: '模拟科室', admissionTime: '2026-07-13 08:00:00' }])
      }
      if (bah === toMedicalRecordCodeSearchTerm(SPECIAL_ARCHIVE_BAH)) { return ok([specialArchivePatient]) }
      const patient = demoRecords.patients.find(item => toMedicalRecordCodeSearchTerm(item.bah) === bah)
      if (patient) {
        const { id, name, department, admissiontime } = patient
        return ok([{ id, bah: patient.bah, name, department, admissionTime: admissiontime }])
      }
      return ok(records.filter(item => toMedicalRecordCodeSearchTerm(item.bah) === bah))
    },
  },
  {
    url: '/api/v1/archive-search-history',
    response: ({ query }) => {
      const sorted = [...archiveHistory].sort((a, b) => b.searchedAt.localeCompare(a.searchedAt) || b.id - a.id)
      if (query?.limit === undefined) { return ok(sorted) }
      const limit = Number(query.limit)
      const before = query.beforeSearchedAt === undefined ? undefined : String(query.beforeSearchedAt)
      const beforeId = query.beforeId === undefined ? undefined : Number(query.beforeId)
      if (!Number.isInteger(limit) || limit < 1 || limit > 100 || (before === undefined) !== (beforeId === undefined)
        || (beforeId !== undefined && (!Number.isSafeInteger(beforeId) || beforeId <= 0))) {
        return { code: 400, message: '查询历史分页参数无效', data: null }
      }
      return ok(sorted.filter(row => before === undefined || row.searchedAt < before
        || (row.searchedAt === before && row.id < beforeId!)).slice(0, limit))
    },
  },
  {
    url: '/api/v1/archive-search-history',
    method: 'POST',
    response: ({ body }) => {
      const item = { favorite: false, queryCount: 1, imageCount: 0, success: true, ...body, id: archiveHistoryId++, searchedAt: new Date().toISOString() }
      archiveHistory.push(item)
      return ok(item)
    },
  },
  {
    url: '/api/v1/archive-search-history/:id/favorite',
    method: 'PUT',
    response: ({ params, body }) => {
      const item = archiveHistory.find(entry => entry.id === Number(params.id))
      if (!item) {
        return { code: 404, message: '模拟历史记录不存在', data: null }
      }
      item.favorite = Boolean(body?.favorite)
      return ok('ok')
    },
  },
  {
    url: '/api/v1/search/getBAHByID',
    method: 'POST',
    response: ({ body }) => {
      const idCard = String(body?.idCard ?? '')
      if (!/^\d{15}(?:\d{2}[0-9X])?$/i.test(idCard)) { return { code: 400, message: '身份证号格式不正确', data: null } }
      return ok(idCard === MOCK_SCAN_IMG_ID_CARD ? records : [])
    },
  },
  {
    url: '/api/v1/search/getBAHByID/:idCard',
    response: ({ params }) => {
      const idCard = String(params.idCard)
      if (!/^\d{15}(?:\d{2}[0-9X])?$/i.test(idCard)) { return { code: 400, message: '身份证号格式不正确', data: null } }
      if (idCard === MOCK_SCAN_IMG_ID_CARD) {
        return ok(records)
      }
      // 其余身份证号返回空列表，用于验证"无病案"空态
      return ok([])
    },
  },
  {
    url: '/api/v1/img/:bah',
    response: ({ params }) => {
      const bah = String(params.bah)
      // 非纯数字（如未知子路径）按未定义接口处理
      if (!/^\d+$/.test(bah)) {
        return { code: 404, message: '模拟接口未定义', data: null }
      }
      return ok(lookupMockArchiveImages(demoRecords.scans, bah, '').map(image =>
        image.bah === ARCHIVE_BAH && image.pages === 5 ? { ...image, img_url: BROKEN_IMAGE_URL } : image,
      ))
    },
  },
  {
    url: '/api/v1/img/updateImageType/:id',
    method: 'PUT',
    response: ({ params, body }) => {
      const id = Number(params.id)
      const btype = Number(body?.btype)
      const scan = demoRecords.scans.find(item => item.id === id)
      if (scan && Number.isFinite(btype)) {
        scan.btype = btype
        return ok(null, '图片类型已更新（模拟）')
      }
      const target = findSyntheticArchiveImage(id)
      if (target && Number.isFinite(btype)) {
        target.btype = btype
        return ok(null, '图片类型已更新（模拟）')
      }
      return { code: 404, message: '模拟图片不存在', data: null }
    },
  },
])
