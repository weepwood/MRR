import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import DataRelationWorkbenchPage from '../index.vue'

const apiMocks = vi.hoisted(() => ({
  getDataRelationOverview: vi.fn(),
  getDataQualitySummary: vi.fn(),
  getDataQualityIssues: vi.fn(),
  getDataQualityRepairPreview: vi.fn(),
  getArchiveRelationDetail: vi.fn(),
  runDataQualityChecks: vi.fn(),
  searchDataRelationArchives: vi.fn(),
}))

vi.mock('@/api/modules/data-relations', () => apiMocks)
vi.mock('../components/ArchiveReconciliationWorkbench.vue', () => ({ default: { template: '<div>主数据对账</div>' } }))
vi.mock('../components/CensusWorkbench.vue', () => ({ default: { template: '<div>历史普查工作台</div>' } }))
vi.mock('@/api/modules/classification', () => ({ getReviewImage: vi.fn() }))
vi.mock('@/api/modules/repair-orders', () => ({ listRepairOrders: vi.fn(), getRepairEvents: vi.fn(), proposeRepairOrder: vi.fn(), actOnRepairOrder: vi.fn() }))
vi.mock('@/api/modules/archive-manifest', () => ({ getLatestManifest: vi.fn(), getManifestHistory: vi.fn(), getManifestVersion: vi.fn(), getManifestIssues: vi.fn(), startManifest: vi.fn(), cancelManifest: vi.fn() }))
const sessionMock = vi.hoisted(() => ({ roleCode: 'ADMIN', permissions: ['system:read', 'record:read'] }))
vi.mock('@/store/modules/user', () => ({
  useUserStore: () => ({ token: 'synthetic-session', isSessionVerified: true, profile: { roleCode: sessionMock.roleCode }, permissions: sessionMock.permissions }),
}))
vi.mock('element-plus', () => ({
  ElMessage: {
    error: vi.fn(),
    info: vi.fn(),
    success: vi.fn(),
    warning: vi.fn(),
  },
}))

const overview = {
  generatedAt: '2026-07-21T00:00:00Z',
  archiveCount: 200000,
  healthScore: 98.75,
  relations: [
    {
      tableName: 'mr_scan',
      label: '扫描记录',
      relation: 'mr_scan.archive_id → mr_archive.id',
      totalCount: 30000000,
      linkedCount: 29500000,
      missingCount: 500000,
      coverage: 98.33,
      estimated: true,
      source: 'POSTGRES_STATISTICS',
      coverageIncluded: true,
      status: 'WARNING',
    },
    {
      tableName: 'mr_patient',
      label: '患者记录',
      relation: 'mr_patient.bah ⇢ mr_archive（遗留关联）',
      totalCount: 200000,
      linkedCount: 0,
      missingCount: 200000,
      coverage: 0,
      estimated: false,
      source: 'LEGACY_CODE_ONLY',
      coverageIncluded: false,
      status: 'LEGACY',
    },
  ],
  latestQualityRun: {
    id: 7,
    status: 'SUCCESS',
    criticalCount: 3,
    warningCount: 9,
  },
  relationChecks: [
    {
      checkCode: 'SCAN_ARCHIVE_LINK_MISSING_ESTIMATED',
      checkName: '扫描记录主档关联缺失（估算）',
      severity: 'WARNING',
      issueCount: 500000,
      sampledCount: 200,
    },
  ],
  notes: ['mr_scan 覆盖率来自 PostgreSQL 统计信息'],
}

function mountPage(archiveOnly = false) {
  return mount(DataRelationWorkbenchPage, {
    props: { archiveOnly },
    global: {
      components: { MrrPageHeader, MrrPageShell },
      directives: {
        loading: {},
      },
      stubs: {
        'FaIcon': true,
        'RouterLink': true,
        'MrrWorkspaceSwitch': true,
        'ArchiveScanInspector': true,
        'el-alert': {
          props: ['title'],
          template: '<div class="el-alert">{{ title }}</div>',
        },
        'el-button': {
          emits: ['click'],
          template: '<button @click="$emit(\'click\')"><slot /></button>',
        },
        'el-card': {
          template: '<section class="el-card"><slot name="header" /><slot /></section>',
        },
        // 指标卡统一由 MrrMetricCard 渲染，这里只验证数据接线。
        'MrrMetricCard': {
          props: ['label', 'value', 'note'],
          template: '<article><span>{{ label }}</span><strong>{{ value }}</strong><small>{{ note }}</small></article>',
        },
        'el-descriptions': {
          template: '<section><slot /></section>',
        },
        'el-descriptions-item': {
          props: ['label'],
          template: '<div>{{ label }}<slot /></div>',
        },
        'MrrDrawer': {
          props: ['modelValue'],
          template: '<aside v-if="modelValue"><slot /></aside>',
        },
        'el-empty': {
          props: ['description'],
          template: '<div>{{ description }}</div>',
        },
        'el-input': true,
        'el-option': true,
        'el-progress': { props: ['percentage'], template: '<progress :value="percentage" max="100" />' },
        'el-select': true,
        'el-tab-pane': {
          props: ['label'],
          template: '<section><h3>{{ label }}</h3><slot /></section>',
        },
        'el-tabs': {
          template: '<div><slot /></div>',
        },
        'el-table': {
          props: ['data'],
          template: '<div class="el-table"><div v-for="(row, index) in data" :key="index">{{ row.label || row.checkName || row.check_name || row.detail || row.id }}</div><slot /></div>',
        },
        'el-table-column': true,
        'el-tag': {
          template: '<span><slot /></span>',
        },
      },
    },
  })
}

describe('dataRelationWorkbenchPage', () => {
  beforeEach(() => {
    sessionMock.roleCode = 'ADMIN'
    sessionMock.permissions = ['system:read', 'record:read']
    Object.values(apiMocks).forEach(mock => mock.mockReset())
    apiMocks.getDataRelationOverview.mockResolvedValue({ code: 200, data: overview })
    apiMocks.getDataQualitySummary.mockResolvedValue({
      code: 200,
      data: {
        running: false,
        enabled: true,
        latestRun: overview.latestQualityRun,
        checks: overview.relationChecks,
      },
    })
    apiMocks.getDataQualityIssues.mockResolvedValue({
      code: 200,
      data: [
        {
          id: 10,
          check_code: 'SCAN_ARCHIVE_LINK_MISSING_ESTIMATED',
          check_name: '扫描记录主档关联缺失（估算）',
          severity: 'WARNING',
          entity_type: 'mr_scan',
          entity_id: '30000001',
          bah: '00789508',
          detail: 'archive_id 为空',
        },
      ],
    })
  })

  it('独立病案入口直接展示查询且不请求全局治理数据', async () => {
    const wrapper = mountPage(true)
    await flushPromises()
    expect(wrapper.findComponent(MrrPageHeader).props('title')).toBe('病案工作台')
    expect(wrapper.text()).toContain('查找病案')
    expect(wrapper.get('label[for="relation-search-type"]').text()).toBe('查询类型')
    expect(wrapper.get('label[for="relation-search-value"]').text()).toBe('查询值')
    expect(wrapper.text()).not.toContain('已统计记录关联覆盖率')
    expect(wrapper.text()).not.toContain('执行检查')
    expect(apiMocks.getDataRelationOverview).not.toHaveBeenCalled()
    expect(apiMocks.getDataQualitySummary).not.toHaveBeenCalled()
    expect(apiMocks.getDataQualityIssues).not.toHaveBeenCalled()
    expect(apiMocks.runDataQualityChecks).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('系统读取角色保留规则摘要但不请求或显示医疗样本', async () => {
    sessionMock.roleCode = 'READER'
    sessionMock.permissions = ['system:read']
    const wrapper = mountPage()
    await flushPromises()
    expect(apiMocks.getDataQualitySummary).toHaveBeenCalledTimes(1)
    expect(apiMocks.getDataQualityIssues).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('查看异常样本需要病案读取权限')
    expect(wrapper.text()).not.toContain('00789508')
    expect(wrapper.text()).not.toContain('执行检查')
    await (wrapper.vm as any).runChecks()
    expect(apiMocks.runDataQualityChecks).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('loads overview and latest quality results without starting a new check', async () => {
    const wrapper = mountPage()
    await flushPromises()

    expect(apiMocks.getDataRelationOverview).toHaveBeenCalledTimes(1)
    expect(apiMocks.getDataQualitySummary).toHaveBeenCalledTimes(1)
    expect(apiMocks.getDataQualityIssues).toHaveBeenCalledWith(300, 7)
    expect(apiMocks.runDataQualityChecks).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('病案工作台')
    expect(wrapper.text()).not.toContain('查找病案')
    expect(wrapper.text()).toContain('98.75%')
    expect(wrapper.text()).toContain('200,000')
    expect(wrapper.text()).toContain('扫描记录')
    expect(wrapper.find('.relation-card .mrr-status-tag--warning').text()).toBe('警告')
    expect(wrapper.text()).toContain('患者记录')
    expect(wrapper.text()).toContain('扫描记录主档关联缺失（估算）')
  })

  it('统计不可用、待核实和缺失覆盖率不显示零进度，真实零保留进度', async () => {
    const sample = overview.relations[0]
    apiMocks.getDataRelationOverview.mockResolvedValueOnce({
      code: 200,
      data: {
        ...overview,
        relations: [
          { ...sample, source: 'STATISTICS_UNAVAILABLE', coverage: 0 },
          { ...sample, tableName: 'patient', source: 'PATIENT_LINK_NOT_MEASURED', coverage: 0 },
          { ...sample, tableName: 'missing', coverage: null },
          { ...sample, tableName: 'zero', coverage: 0 },
        ],
      },
    })
    const wrapper = mountPage()
    await flushPromises()
    const cards = wrapper.findAll('.relation-card')
    expect(cards.map(card => card.get('.coverage-row strong').text())).toEqual(['统计不可用', '待核实', '未知', '0%'])
    expect(cards.map(card => card.find('progress').exists())).toEqual([false, false, false, true])
    wrapper.unmount()
  })

  it('未完成批次默认零不显示为已确认异常计数', async () => {
    apiMocks.getDataRelationOverview.mockResolvedValueOnce({
      data: { ...overview, relationChecks: [{ ...overview.relationChecks[0], checkName: '上一批次专属观察' }] },
    })
    apiMocks.getDataQualitySummary.mockResolvedValue({
      data: { running: false, enabled: true, latestRun: { id: 8, status: 'FAILED', criticalCount: 0, warningCount: 0 }, checks: [] },
    })
    const wrapper = mountPage()
    await flushPromises()
    const cards = wrapper.findAll('article')
    for (const label of ['严重规则计数', '警告规则计数']) {
      const card = cards.find(item => item.text().includes(label))
      expect(card?.find('strong').text()).toBe('未知')
      expect(card?.text()).toContain('汇总未知')
    }
    expect(wrapper.text()).toContain('检查批次已变化')
    expect(wrapper.text()).not.toContain('上一批次专属观察')
    expect(wrapper.text()).toContain('不可视为去重病案数')
    expect(wrapper.text()).toContain('无样本不等于无异常')
    wrapper.unmount()
  })

  it('检查批次缺少 ID 时不请求未限定批次的样本', async () => {
    apiMocks.getDataQualitySummary.mockResolvedValue({ data: { latestRun: { status: 'SUCCESS' }, checks: [] } })
    const wrapper = mountPage()
    await flushPromises()
    expect(apiMocks.getDataQualityIssues).not.toHaveBeenCalled()
    expect((wrapper.vm as any).qualityFailed).toBe(true)
    wrapper.unmount()
  })

  it('明确无检查批次时不回退到旧概览计数', async () => {
    apiMocks.getDataQualitySummary.mockResolvedValue({ data: { running: false, enabled: true, latestRun: null, checks: [] } })
    const wrapper = mountPage()
    await flushPromises()
    const cards = wrapper.findAll('article')
    expect(cards.find(item => item.text().includes('严重规则计数'))?.find('strong').text()).toBe('未知')
    expect(wrapper.text()).toContain('尚未取得检查批次')
    expect(apiMocks.getDataQualityIssues).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('keeps the first phase visibly read-only', async () => {
    const wrapper = mountPage()
    await flushPromises()

    expect(wrapper.text()).toContain('关联检查、影像完整性观察与修复预览集中查看')
    expect(wrapper.text()).toContain('修复预览')
  })

  it('keeps refresh and check actions next to the saved results', async () => {
    apiMocks.runDataQualityChecks.mockResolvedValue({ code: 200, data: { running: false } })
    const wrapper = mountPage()
    await flushPromises()
    const header = wrapper.get('.overview-stack')
    await header.findAll('button').find(button => button.text() === '刷新')!.trigger('click')
    await flushPromises()
    expect(apiMocks.getDataRelationOverview).toHaveBeenCalledTimes(2)
    await header.findAll('button').find(button => button.text() === '执行检查')!.trigger('click')
    await flushPromises()
    expect(apiMocks.runDataQualityChecks).toHaveBeenCalledTimes(1)
  })
  it('切换候选时清除旧详情，较早的响应不能覆盖当前病案', async () => {
    const wrapper = mountPage()
    await flushPromises()
    const vm = wrapper.vm as any
    const detail = (id: number) => ({ data: { archive: { id, bah: `00${id}` }, statistics: [], patients: [], boxes: [], scanSummary: {}, scanSamples: [], comparisons: [], warnings: [] } })
    let resolveFirst!: (value: ReturnType<typeof detail>) => void
    apiMocks.getArchiveRelationDetail.mockReturnValueOnce(new Promise((resolve) => { resolveFirst = resolve }))
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce(detail(2))
    const first = vm.openArchive({ id: 1, matchType: 'EXACT' })
    const second = vm.openArchive({ id: 2, matchType: 'EXACT' })
    await second
    await flushPromises()
    expect(wrapper.text()).toContain('病案主档 #2')
    resolveFirst(detail(1))
    await first
    await flushPromises()
    expect(wrapper.text()).toContain('病案主档 #2')
    expect(wrapper.text()).not.toContain('病案主档 #1')
  })

  it('页码复核分别展示空值和同页多行，旧接口差额不能替代任一计数', async () => {
    const wrapper = mountPage()
    await flushPromises()
    const vm = wrapper.vm as any
    const detail = (id: number, scanSummary: Record<string, unknown>) => ({ data: {
      archive: { id },
      statistics: [],
      patients: [],
      boxes: [],
      scanSummary,
      scanSamples: [],
      comparisons: [],
      warnings: [],
    } })
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce(detail(7, { activeCount: 6, missingPageValueCount: 1, repeatedPageValueExcess: 2 }))
    await vm.openArchive({ id: 7, matchType: 'EXACT' })
    const panel = () => wrapper.get('[aria-label="页码复核"]').text()
    expect(panel()).toContain('空页码 1 行')
    expect(panel()).toContain('同页多出 2 行')
    expect(wrapper.findAll('.page-review .mrr-status-tag--warning')).toHaveLength(2)
    expect(panel()).toContain('不能据此删除影像')
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce(detail(8, { duplicatePageCount: 3 }))
    await vm.openArchive({ id: 8, matchType: 'EXACT' })
    expect(panel()).toContain('暂无分项数据')
    expect(panel()).not.toContain('同页多出')
    wrapper.unmount()
  })

  it('同BAH患者样本不作为单次住院的正式关联或字段冲突', async () => {
    const wrapper = mountPage()
    await flushPromises()
    const vm = wrapper.vm as any
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: {
      archive: { id: 7, bah: '10000001' },
      statistics: [],
      patients: [{ id: 1 }, { id: 2 }],
      boxes: [],
      scanSummary: {},
      scanSamples: [],
      comparisons: [
        { field: '患者姓名', source: 'mr_patient', status: 'DIFFERENT' },
        { field: 'BAH', source: 'mr_statistics', status: 'EXACT' },
      ],
      warnings: [],
    } })
    await vm.openArchive({ id: 7, matchType: 'EXACT' })
    await flushPromises()
    expect(wrapper.text()).toContain('同病案号患者样本 (2)')
    expect(wrapper.text()).toContain('旧主档兼容属性')
    expect(wrapper.text()).toContain('不代表全量一致或权威来源')
    expect(wrapper.text()).toContain('不能确认本次住院')
    expect(vm.visibleComparisons).toEqual([{ field: 'BAH', source: 'mr_statistics', status: 'EXACT' }])
    wrapper.unmount()
  })

  it('外键精确读取与候选分离，旧响应与冲突不会冒充已关联', async () => {
    const wrapper = mountPage()
    await flushPromises()
    const vm = wrapper.vm as any
    const patient = { id: 9, archiveId: '9', relationMode: 'ARCHIVE_ID', name: 'Synthetic linked' }
    const payload = {
      archive: { id: 7, bah: '10000001' },
      statistics: [],
      patients: [{ id: 2, name: 'Synthetic candidate' }],
      boxes: [],
      scanSummary: {},
      scanSamples: [],
      comparisons: [],
      warnings: [],
    }
    let archiveId = 7
    for (const [observation, expected] of [
      [undefined, '未知'],
      [{ state: 'UNLINKED', patient: null, candidateTruncated: false }, '未关联'],
      [{ state: 'LINKED', patient, candidateTruncated: true }, '已关联'],
      [{ state: 'LINKED', patient: { ...patient, archiveId: '8' }, candidateTruncated: false }, '关联冲突'],
      [{ state: 'CONFLICT', patient, candidateTruncated: false }, '关联冲突'],
    ] as const) {
      apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: { ...payload, archive: { ...payload.archive, id: archiveId }, patientRelation: observation } })
      await vm.openArchive({ id: archiveId++, matchType: 'EXACT' })
      await flushPromises()
      expect(vm.patientLinkLabel).toBe(expected)
      expect(vm.linkedPatient).toEqual(expected === '已关联' ? patient : null)
      expect(wrapper.text()).toContain(expected)
    }
    wrapper.unmount()
  })

  it('详情失败时不显示旧详情，并可重试当前病案', async () => {
    const wrapper = mountPage()
    await flushPromises()
    const vm = wrapper.vm as any
    apiMocks.getArchiveRelationDetail.mockRejectedValueOnce(new Error('failed'))
    await vm.openArchive({ id: 7, matchType: 'EXACT' })
    await flushPromises()
    expect(wrapper.text()).toContain('病案关系加载失败')
    expect(wrapper.text()).not.toContain('查询并选择一份病案后查看跨表关系')
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: { archive: { id: 7 }, statistics: [], patients: [], boxes: [], scanSummary: {}, scanSamples: [], comparisons: [], warnings: [] } })
    await wrapper.findAll('button').find(button => button.text() === '重试')!.trigger('click')
    await flushPromises()
    expect(apiMocks.getArchiveRelationDetail).toHaveBeenLastCalledWith(7, expect.any(AbortSignal))
    expect(wrapper.text()).toContain('病案主档 #7')
  })

  it('查询失败不保留先前候选，也不会显示为无结果', async () => {
    const wrapper = mountPage()
    await flushPromises()
    const vm = wrapper.vm as any
    vm.searchValue = '00001'
    apiMocks.searchDataRelationArchives.mockResolvedValueOnce({ data: [{ id: 1 }, { id: 2 }] })
    await vm.searchArchives()
    await flushPromises()
    expect(wrapper.text()).toContain('病案主档候选')
    apiMocks.searchDataRelationArchives.mockRejectedValueOnce(new Error('failed'))
    await vm.searchArchives()
    await flushPromises()
    expect(wrapper.find('.archive-candidate').exists()).toBe(false)
    expect(wrapper.text()).toContain('病案查询失败')
    expect(wrapper.text()).not.toContain('当前条件未找到病案主档')
  })

  it('单候选检索独立结束，详情仍加载，重复点击不重发', async () => {
    const wrapper = mountPage(true)
    const vm = wrapper.vm as any
    let resolveDetail!: (value: unknown) => void
    apiMocks.searchDataRelationArchives.mockResolvedValueOnce({ data: [{ id: 1, matchType: 'EXACT' }] })
    apiMocks.getArchiveRelationDetail.mockReturnValueOnce(new Promise((resolve) => { resolveDetail = resolve }))
    vm.searchValue = '00001'
    void vm.searchArchives()
    await flushPromises()
    expect(vm.searchLoading).toBe(false)
    expect(vm.detailLoading).toBe(true)
    const candidate = wrapper.get('.archive-candidate')
    expect(candidate.attributes('aria-pressed')).toBe('true')
    await candidate.trigger('click')
    expect(apiMocks.getArchiveRelationDetail).toHaveBeenCalledTimes(1)
    resolveDetail({ data: { archive: { id: 1 }, statistics: [], patients: [], boxes: [], scanSummary: {}, scanSamples: [], comparisons: [], warnings: [] } })
    await flushPromises()
    await candidate.trigger('click')
    expect(apiMocks.getArchiveRelationDetail).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('编辑查询条件立即隐藏旧候选和详情，未提交的新条件不会触发请求', async () => {
    const wrapper = mountPage(true)
    const vm = wrapper.vm as any
    let resolveSearch!: (value: unknown) => void
    vm.searchValue = '00001'
    apiMocks.searchDataRelationArchives.mockReturnValueOnce(new Promise((resolve) => { resolveSearch = resolve }))
    void vm.searchArchives()
    await flushPromises()
    const signal = apiMocks.searchDataRelationArchives.mock.calls[0][3] as AbortSignal
    vm.searchValue = '00002'
    await flushPromises()
    expect(signal.aborted).toBe(true)
    expect(vm.searchLoading).toBe(false)
    resolveSearch({ data: [{ id: 1, matchType: 'EXACT' }] })
    await flushPromises()
    expect(wrapper.find('.archive-candidate').exists()).toBe(false)
    expect(apiMocks.getArchiveRelationDetail).not.toHaveBeenCalled()
    expect(apiMocks.searchDataRelationArchives).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('清空检索取消在途详情，不允许迟到响应重新打开病案', async () => {
    const wrapper = mountPage(true)
    const vm = wrapper.vm as any
    let resolveDetail!: (value: unknown) => void
    vm.searchValue = '00001'
    apiMocks.searchDataRelationArchives.mockResolvedValueOnce({ data: [{ id: 1, matchType: 'EXACT' }] })
    apiMocks.getArchiveRelationDetail.mockReturnValueOnce(new Promise((resolve) => { resolveDetail = resolve }))
    void vm.searchArchives()
    await flushPromises()
    const signal = apiMocks.getArchiveRelationDetail.mock.calls[0][1] as AbortSignal
    vm.searchValue = ''
    await flushPromises()
    expect(signal.aborted).toBe(true)
    expect(wrapper.find('.archive-candidate').exists()).toBe(false)
    expect(vm.detailLoading).toBe(false)
    resolveDetail({ data: { archive: { id: 1 }, statistics: [], patients: [], boxes: [], scanSummary: {}, scanSamples: [], comparisons: [], warnings: [] } })
    await flushPromises()
    expect(wrapper.text()).not.toContain('病案主档 #1')
    expect(vm.relationDetail).toBeNull()
    wrapper.unmount()
  })

  it('新查询使旧查询和旧病案详情失效，并区分无匹配结果', async () => {
    const wrapper = mountPage()
    await flushPromises()
    const vm = wrapper.vm as any
    let resolveDetail!: (value: unknown) => void
    let resolveSearch!: (value: unknown) => void
    apiMocks.getArchiveRelationDetail.mockReturnValueOnce(new Promise((resolve) => { resolveDetail = resolve }))
    const oldDetail = vm.openArchive({ id: 1, matchType: 'EXACT' })
    vm.searchValue = '00001'
    apiMocks.searchDataRelationArchives.mockReturnValueOnce(new Promise((resolve) => { resolveSearch = resolve }))
    const oldSearch = vm.searchArchives()
    vm.searchValue = '00002'
    apiMocks.searchDataRelationArchives.mockResolvedValueOnce({ data: [] })
    await vm.searchArchives()
    resolveSearch({ data: [{ id: 1 }, { id: 2 }] })
    resolveDetail({ data: { archive: { id: 1 } } })
    await Promise.all([oldSearch, oldDetail])
    await flushPromises()
    expect(wrapper.text()).toContain('当前条件未找到病案主档')
    expect(wrapper.find('.archive-candidate').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('病案主档 #1')
  })
})
