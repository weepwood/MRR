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
  useUserStore: () => ({ sharedSessionIsCurrent: () => true, token: 'synthetic-session', isSessionVerified: true, profile: { roleCode: sessionMock.roleCode }, permissions: sessionMock.permissions }),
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

function mountPage(archiveOnly = false, attachTo?: HTMLElement) {
  return mount(DataRelationWorkbenchPage, {
    props: { archiveOnly },
    attachTo,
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

  it('异常筛选组合规则、级别与忽略大小写的关键字，清空后恢复当前批次', async () => {
    const wrapper = mountPage()
    try {
      await flushPromises()
      const vm = wrapper.vm as unknown as {
        sampleCountForRule: (code: string) => number
        issueKeyword: string
        issueRule: string
        issueSeverity: string
        issueFiltersActive: boolean
        filteredIssues: { id: number }[]
        resetIssueFilters: () => void
      }
      const code = overview.relationChecks[0]!.checkCode
      expect(vm.sampleCountForRule(code)).toBe(1)
      expect(vm.sampleCountForRule('UNKNOWN')).toBe(0)
      vm.issueKeyword = '  MR_SCAN  '
      vm.issueRule = code
      vm.issueSeverity = 'WARNING'
      expect(vm.filteredIssues.map(row => row.id)).toEqual([10])
      vm.issueSeverity = 'CRITICAL'
      expect(vm.filteredIssues).toEqual([])
      vm.issueSeverity = 'ALL'
      vm.issueRule = 'OTHER'
      expect(vm.filteredIssues).toEqual([])
      vm.issueRule = code
      vm.issueKeyword = '000001'
      expect(vm.filteredIssues).toHaveLength(1)
      vm.issueKeyword = 'absent'
      expect(vm.filteredIssues).toEqual([])
      expect(vm.issueFiltersActive).toBe(true)
      vm.resetIssueFilters()
      expect(vm.issueFiltersActive).toBe(false)
      expect(vm.filteredIssues.map(row => row.id)).toEqual([10])
      expect(apiMocks.getDataQualityIssues).toHaveBeenCalledTimes(1)
    }
    finally {
      wrapper.unmount()
    }
  })

  it('编号冲突、待核实与未关联候选均不能显示为编号一致', () => {
    const wrapper = mountPage(true)
    try {
      const vm = wrapper.vm as unknown as {
        identityLabel: (value: string) => string
        comparisonTagType: (value: string) => string
      }
      expect(['MATCH', 'CODE_CONFLICT', 'REVIEW_REQUIRED', 'UNLINKED_CANDIDATE', 'UNKNOWN'].map(vm.identityLabel))
        .toEqual(['编号一致', '编号冲突', '待核实', '未关联候选', '未核实'])
      expect(['EXACT', 'MISSING', 'FORMAT_ONLY', 'NO_CANONICAL', 'CONFLICT'].map(vm.comparisonTagType))
        .toEqual(['success', 'neutral', 'warning', 'warning', 'danger'])
    }
    finally {
      wrapper.unmount()
    }
  })

  it('快速切换核对分区会结束旧过渡，最终清除锁定高度且仅在遮挡时滚动', async () => {
    const row = { id: 71, bah: '10000001', sjh: '9701', matchType: 'EXACT' }
    apiMocks.getArchiveRelationDetail.mockResolvedValue({ data: {
      archive: row,
      statistics: [],
      patients: [],
      boxes: [],
      scanSummary: {},
      scanSamples: [],
      comparisons: [],
      warnings: [],
    } })
    const wrapper = mountPage(true)
    try {
      const vm = wrapper.vm as unknown as {
        openArchive: (record: typeof row) => Promise<void>
        switchArchiveTask: (name: string) => Promise<void>
        revealArchiveSection: (force?: boolean) => void
        archiveTask: string
      }
      await vm.openArchive(row)
      await flushPromises()
      const stage = wrapper.get('.archive-section-stage').element as HTMLElement
      const bar = wrapper.get('.archive-section-bar').element
      Object.defineProperty(stage, 'offsetHeight', { value: 160 })
      vi.spyOn(bar, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 600, 50))
      const bounds = vi.spyOn(stage, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 80, 600, 160))
      const scroll = vi.fn()
      stage.scrollIntoView = scroll
      vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
      const first = vm.switchArchiveTask('records')
      await wrapper.vm.$nextTick()
      expect(stage.style.height).toBe('160px')
      expect(stage.style.overflow).toBe('hidden')
      const second = vm.switchArchiveTask('manifest')
      await wrapper.vm.$nextTick()
      await first
      expect(vm.archiveTask).toBe('manifest')
      await vi.advanceTimersByTimeAsync(220)
      await second
      expect(stage.style.height).toBe('')
      expect(stage.style.overflow).toBe('')
      vm.revealArchiveSection()
      expect(scroll).not.toHaveBeenCalled()
      bounds.mockReturnValue(new DOMRect(0, 20, 600, 160))
      vm.revealArchiveSection()
      expect(scroll).toHaveBeenCalledWith({ block: 'start', behavior: 'smooth' })
      const interrupted = vm.switchArchiveTask('images')
      await wrapper.vm.$nextTick()
      wrapper.unmount()
      await interrupted
      expect(stage.style.overflow).toBe('')
    }
    finally {
      vi.useRealTimers()
      if (wrapper.exists()) { wrapper.unmount() }
    }
  })

  it('住院异常只显示当前关联和复核入口说明，不展示候选姓名或通用工单操作', async () => {
    const wrapper = mountPage()
    try {
      await flushPromises()
      const vm = wrapper.vm as unknown as { showRepairPreview: (issue: { id: number }) => Promise<void> }
      apiMocks.getDataQualityRepairPreview.mockResolvedValueOnce({
        data: {
          issue: { id: 21, entity_type: 'mr_patient', entity_id: '3219' },
          currentEntity: { entityId: 3219, archiveId: '9007199254740993' },
          candidateArchives: [{ patientName: '禁止回显的候选' }],
          deterministic: true,
          canApply: true,
          reason: '请在主数据对账中核实住院归属',
        },
      })
      await vm.showRepairPreview({ id: 21 })
      await flushPromises()
      const text = wrapper.get('aside').text()
      expect(text).toContain('3219')
      expect(text).toContain('9007199254740993')
      expect(text).toContain('核实住院归属')
      expect(text).not.toContain('禁止回显的候选')
      expect(text).not.toContain('能否直接执行')
    }
    finally {
      wrapper.unmount()
    }
  })

  it.each(['denied', 'newRun'])('样本拒绝或批次更换时废弃未完成的工单预览 %s', async (kind) => {
    const wrapper = mountPage()
    try {
      await flushPromises()
      const vm = wrapper.vm as unknown as {
        showRepairPreview: (issue: { id: number }) => Promise<void>
        loadQualityData: () => Promise<void>
        previewVisible: boolean
        repairPreview: unknown
      }
      let finish!: (result: unknown) => void
      apiMocks.getDataQualityRepairPreview.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve }))
      const reading = vm.showRepairPreview({ id: 10 })
      expect(vm.previewVisible).toBe(true)
      if (kind === 'denied') {
        apiMocks.getDataQualityIssues.mockRejectedValueOnce({ code: 403 })
        await expect(vm.loadQualityData()).rejects.toMatchObject({ code: 403 })
      }
      else {
        apiMocks.getDataQualitySummary.mockResolvedValueOnce({ data: { latestRun: { id: 8 }, checks: [] } })
        await vm.loadQualityData()
      }
      finish({ data: { issue: { id: 10 } } })
      await reading
      expect(vm.previewVisible).toBe(false)
      expect(vm.repairPreview).toBeNull()
    }
    finally { wrapper.unmount() }
  })

  it.each(['summary', 'preview'])('新结果显示后迟到的 %s 权限拒绝仍清空质量证据', async (kind) => {
    const wrapper = mountPage()
    try {
      await flushPromises()
      const vm = wrapper.vm as any
      let reject!: (error: unknown) => void
      const request = kind === 'summary' ? apiMocks.getDataQualitySummary : apiMocks.getDataQualityRepairPreview
      request.mockImplementationOnce(() => new Promise((_, fail) => { reject = fail }))
      const prior = kind === 'summary' ? vm.loadQualityData() : vm.showRepairPreview({ id: 10 })
      await vm.loadQualityData()
      apiMocks.getDataQualityRepairPreview.mockResolvedValueOnce({ data: { issue: { id: 11 }, currentEntity: { entityId: 1 }, candidateArchives: [], deterministic: false, canApply: false } })
      await vm.showRepairPreview({ id: 11 })
      expect(vm.repairPreview.issue.id).toBe(11)
      reject({ code: 403 })
      await prior
      await flushPromises()
      expect(vm.qualityFailed).toBe(true)
      expect(vm.qualitySummary).toBeNull()
      expect(vm.issues).toEqual([])
      expect(vm.repairPreview).toBeNull()
      expect(vm.previewVisible).toBe(false)
    }
    finally { wrapper.unmount() }
  })

  it.each(['search', 'detail'])('旧 %s 在新主档打开后返回 403 时清除档案', async (kind) => {
    const wrapper = mountPage(true)
    try {
      const vm = wrapper.vm as any
      let reject!: (error: unknown) => void
      const request = kind === 'search' ? apiMocks.searchDataRelationArchives : apiMocks.getArchiveRelationDetail
      request.mockImplementationOnce(() => new Promise((_, fail) => { reject = fail }))
      vm.searchValue = '00001'
      const prior = kind === 'search' ? vm.searchArchives() : vm.openArchive({ id: 1 })
      vm.searchValue = '00002'
      apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: { archive: { id: 2 }, statistics: [], patients: [], boxes: [], scanSummary: {}, scanSamples: [], comparisons: [], warnings: [] } })
      await vm.openArchive({ id: 2 })
      expect(vm.relationDetail.archive.id).toBe(2)
      reject({ response: { status: 403 } })
      await prior
      expect(vm.selectedArchive).toBeNull()
      expect(vm.relationDetail).toBeNull()
      expect(vm.searchValue).toBe('')
      expect(vm.searchError).toBe(true)
    }
    finally { wrapper.unmount() }
  })

  it('预览被拒后清空样本并阻止在途刷新恢复旧证据', async () => {
    const wrapper = mountPage()
    try {
      await flushPromises()
      const vm = wrapper.vm as unknown as {
        showRepairPreview: (issue: { id: number }) => Promise<void>
        loadQualityData: () => Promise<void>
        previewVisible: boolean
        issues: unknown[]
        qualityFailed: boolean
      }
      let finish!: (result: unknown) => void
      apiMocks.getDataQualityIssues.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve }))
      const pending = vm.loadQualityData()
      await flushPromises()
      apiMocks.getDataQualityRepairPreview.mockRejectedValueOnce({ response: { status: 403 } })
      await vm.showRepairPreview({ id: 10 })
      finish({ data: [{ id: 10 }] })
      await pending
      expect(vm.previewVisible).toBe(false)
      expect(vm.issues).toEqual([])
      expect(vm.qualityFailed).toBe(true)
    }
    finally { wrapper.unmount() }
  })

  it('过期汇总不能继续请求旧批次的样本', async () => {
    let finish!: (result: unknown) => void
    apiMocks.getDataQualitySummary.mockImplementationOnce(() => new Promise((resolve) => { finish = resolve }))
    const wrapper = mountPage()
    try {
      await flushPromises()
      await (wrapper.vm as unknown as { loadQualityData: () => Promise<void> }).loadQualityData()
      finish({ data: { latestRun: { id: 6 } } })
      await flushPromises()
      expect(apiMocks.getDataQualityIssues).toHaveBeenCalledExactlyOnceWith(300, 7)
    }
    finally { wrapper.unmount() }
  })

  it('独立病案入口直接展示查询且不请求全局治理数据', async () => {
    const wrapper = mountPage(true)
    await flushPromises()
    expect(wrapper.findComponent(MrrPageHeader).props('title')).toBe('病案工作台')
    const finder = wrapper.get('[role="region"][aria-label="病案检索及候选"]')
    expect(finder.get('h2').text()).toBe('开始病案核对')
    expect(finder.get('label[for="relation-search-type"]').text()).toBe('查询类型')
    expect(finder.get('label[for="relation-search-value"]').text()).toBe('查询值')
    expect(wrapper.text()).not.toContain('关联键非空率（估算）')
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

  it('概览失败可单独重试，不重复拉取已成功的质量证据或执行检查', async () => {
    apiMocks.getDataRelationOverview.mockRejectedValueOnce(new Error('unavailable'))
    const wrapper = mountPage()
    try {
      await flushPromises()
      const retry = wrapper.findAll('button').find(button => button.text() === '重试关联概览')
      expect(retry).toBeDefined()
      await retry!.trigger('click')
      await flushPromises()
      expect(wrapper.text()).toContain('98.75%')
      expect(apiMocks.getDataRelationOverview).toHaveBeenCalledTimes(2)
      expect(apiMocks.getDataQualitySummary).toHaveBeenCalledTimes(1)
      expect(apiMocks.getDataQualityIssues).toHaveBeenCalledTimes(1)
      expect(apiMocks.runDataQualityChecks).not.toHaveBeenCalled()
    }
    finally { wrapper.unmount() }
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
    expect(wrapper.find('[role="region"][aria-label="病案检索及候选"]').exists()).toBe(false)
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
          { ...sample, tableName: 'empty', totalCount: 0, coverage: 100, status: 'HEALTHY' },
          { ...sample, tableName: 'near', coverage: 99.999 },
          { ...sample, tableName: 'zero', coverage: 0 },
          { ...sample, tableName: 'mr_patient', source: 'PATIENT_ARCHIVE_ESTIMATE', estimated: true, coverageIncluded: false, coverage: 75, status: 'UNKNOWN' },
        ],
      },
    })
    const wrapper = mountPage()
    await flushPromises()
    const cards = wrapper.findAll('.relation-card')
    expect(cards.map(card => card.get('.coverage-row strong').text())).toEqual(['统计不可用', '待核实', '未知', '无样本', '<100%', '0%', '75%'])
    expect(cards[3].text()).not.toContain('正常')
    expect(cards[4].text()).toContain('未核实孤立或冲突')
    expect(cards[6].get('.mrr-status-tag--neutral').text()).toBe('估算')
    expect(cards.map(card => card.find('progress').exists())).toEqual([false, false, false, false, true, true, true])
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
    const descriptions = wrapper.findAll('.mrr-info-tip').map(button => button.attributes('aria-description') ?? '')
    expect(descriptions.some(text => text.includes('不可视为去重病案数'))).toBe(true)
    expect(descriptions.some(text => text.includes('无样本不等于无异常'))).toBe(true)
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

  it('初次读取中与响应失败都保留时间行，失败不能推断为没有批次', async () => {
    apiMocks.getDataRelationOverview.mockRejectedValueOnce(new Error('overview unavailable'))
    apiMocks.getDataQualitySummary.mockRejectedValueOnce(new Error('summary unavailable'))
    const wrapper = mountPage()
    try {
      await wrapper.vm.$nextTick()
      expect(wrapper.get('.quality-snapshot-time').text()).toContain('规则检查 · 正在读取')
      await flushPromises()
      expect(wrapper.get('.quality-snapshot-time').text()).toContain('规则检查 · 时间未知')
      expect(wrapper.text()).not.toContain('暂无批次')
      expect(apiMocks.runDataQualityChecks).not.toHaveBeenCalled()
    }
    finally { wrapper.unmount() }
  })

  it('明确无检查批次时不回退到旧概览计数', async () => {
    apiMocks.getDataQualitySummary.mockResolvedValue({ data: { running: false, enabled: true, latestRun: null, checks: [] } })
    const wrapper = mountPage()
    await flushPromises()
    const cards = wrapper.findAll('article')
    expect(cards.find(item => item.text().includes('严重规则计数'))?.find('strong').text()).toBe('未知')
    expect(wrapper.text()).toContain('尚未取得检查批次')
    expect(wrapper.get('.quality-snapshot-time').text()).toContain('规则检查 · 暂无批次')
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
  it('独立核对：只读用户从病案资料一次获取登记、零值、字段和关联记录，不重新读取', async () => {
    sessionMock.roleCode = 'READER'
    const wrapper = mountPage(true, document.body)
    const row = { id: 35, bah: '000035', sjh: '0035', patientName: '演示甲', department: '示例科', matchType: 'EXACT' }
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: {
      archive: row,
      statistics: [],
      patients: [],
      boxes: [],
      scanSamples: [],
      comparisons: [],
      warnings: [],
      patientRelation: { state: 'UNLINKED', patient: null },
      scanSummary: { activeCount: 2, missingPageValueCount: 0, repeatedPageValueExcess: 0, unlinkedCandidateCount: 0 },
    } })
    await (wrapper.vm as any).openArchive(row)
    const tasks = wrapper.get('[aria-label="病案详情分区"]').findAll('button')
    expect(tasks.map(button => button.text())).toEqual(['影像核对', '病案资料', '文件完整性'])
    const header = wrapper.get('.archive-header-card')
    for (const text of ['演示甲', '000035', '0035', '病案主档 #35']) {
      expect(header.text()).toContain(text)
    }
    for (const text of ['旧主档兼容属性', '示例科', '精确匹配']) {
      expect(header.text()).not.toContain(text)
    }
    expect(wrapper.find('[aria-label="病案核对提醒"]').exists()).toBe(false)
    expect(wrapper.get('[aria-label="记录观测概况"]').isVisible()).toBe(false)
    expect(wrapper.get('[aria-label="页码复核"]').isVisible()).toBe(false)
    const comparison = wrapper.findAll('h2').find(heading => heading.text() === '跨表字段对比')!
    const records = wrapper.get('[aria-label="关联记录分区"]')
    expect(comparison.isVisible()).toBe(false)
    expect(records.isVisible()).toBe(false)
    await tasks[1].trigger('click')
    await flushPromises()
    expect(document.activeElement).toBe(wrapper.get('[data-archive-section="records"]').element)
    expect(comparison.isVisible()).toBe(true)
    expect(records.isVisible()).toBe(true)
    expect(wrapper.get('[aria-label="记录观测概况"]').isVisible()).toBe(true)
    expect(wrapper.get('[aria-label="页码复核"]').text()).toContain('空页码 0 行')
    for (const text of ['旧主档兼容属性', '示例科', '精确匹配', '跨表字段对比', '统计记录 (0)', '患者住院记录', '装箱记录 (0)', '扫描样本 (0)']) {
      expect(wrapper.text()).toContain(text)
    }
    await wrapper.get('[aria-label="页码复核"] button').trigger('click')
    await flushPromises()
    expect(document.activeElement).toBe(wrapper.get('[data-archive-section="images"]').element)
    expect(apiMocks.getArchiveRelationDetail).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('独立核对：非精确匹配、异常及原文提醒不随任务隐藏；矛盾分项不推算成零', async () => {
    const wrapper = mountPage(true)
    const vm = wrapper.vm as any
    const open = async (id: number, scanSummary: Record<string, unknown>) => {
      const row = { id, matchType: 'IMPLICIT_SHELF' }
      apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: {
        archive: row,
        statistics: [],
        patients: [],
        boxes: [],
        scanSamples: [],
        comparisons: [],
        scanSummary,
        patientRelation: { state: 'CONFLICT', patient: null },
        warnings: ['原始提示一', '原始提示二'],
      } })
      await vm.openArchive(row)
    }
    const notices = () => wrapper.get('[aria-label="病案核对提醒"]')
    await open(41, { activeCount: 7, missingPageValueCount: 1, repeatedPageValueExcess: 2, unlinkedCandidateCount: 3 })
    for (const task of ['images', 'manifest', 'repairs']) {
      await vm.focusArchiveSection(task)
      expect(wrapper.get('.archive-header-card').text()).toContain('低位病案号匹配')
      expect(notices().isVisible()).toBe(true)
      for (const text of ['空页码 1 行', '同页多出 2 行', '未关联候选扫描行 3', '关联冲突', '原始提示一', '原始提示二']) {
        expect(notices().text()).toContain(text)
      }
    }
    await notices().get('button').trigger('click')
    expect(vm.archiveTask).toBe('records')
    expect(notices().text()).toContain('原始提示一')
    expect(wrapper.get('[aria-label="页码复核"]').isVisible()).toBe(true)
    expect(wrapper.get('[aria-label="页码复核"]').text()).toContain('不能据此删除影像')
    expect(wrapper.get('[aria-label="记录观测概况"]').text()).toContain('关联冲突')
    await open(42, { activeCount: 1, missingPageValueCount: 1, repeatedPageValueExcess: 1 })
    expect(notices().text()).toContain('页码分项未知')
    expect(notices().text()).toContain('未关联候选扫描行未知')
    expect(notices().text()).not.toContain('空页码')
    expect(notices().text()).not.toContain('同页多出')
    wrapper.unmount()
  })

  it('独立核对：同病案号的多次住院按主档选择，换案保留候选并回焦，不复用任务', async () => {
    const candidates = [
      { id: 71, bah: '10000001', sjh: '9701', matchType: 'EXACT' },
      { id: 72, bah: '10000001', sjh: '9702', matchType: 'EXACT' },
    ]
    apiMocks.searchDataRelationArchives.mockResolvedValue({ data: candidates })
    apiMocks.getArchiveRelationDetail.mockImplementation(async id => ({ data: {
      archive: candidates.find(row => row.id === id),
      statistics: [],
      patients: [],
      boxes: [],
      scanSummary: {},
      scanSamples: [],
      comparisons: [],
      warnings: [],
    } }))
    const wrapper = mountPage(true, document.body)
    const vm = wrapper.vm as any
    vm.searchValue = '10000001'
    await vm.searchArchives()
    await flushPromises()
    expect(apiMocks.getArchiveRelationDetail).not.toHaveBeenCalled()
    await wrapper.get('[aria-label="查看病案主档 72 的关系"]').trigger('click')
    await flushPromises()
    expect(vm.archiveFocused).toBe(true)
    expect(wrapper.findComponent(MrrPageHeader).exists()).toBe(true)
    expect(wrapper.find('[aria-label="病案检索及候选"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('病案主档 #72')
    expect(vm.archiveTask).toBe('images')
    await vm.focusArchiveSection('records')
    expect(document.activeElement).toBe(wrapper.get('[data-archive-section="records"]').element)
    expect(vm.archiveTask).toBe('records')
    await wrapper.findAll('button').find(button => button.text() === '更换病案')!.trigger('click')
    await flushPromises()
    expect(vm.searchValue).toBe('10000001')
    expect(vm.searchType).toBe('BAH')
    expect(vm.selectedArchive).toBeNull()
    expect(vm.relationDetail).toBeNull()
    expect(wrapper.find('[data-archive-section="images"]').exists()).toBe(false)
    expect(document.activeElement).toBe(wrapper.get('[data-candidate-id="72"]').element)
    await wrapper.get('[data-candidate-id="71"]').trigger('click')
    await flushPromises()
    expect(vm.archiveTask).toBe('images')
    expect(wrapper.text()).toContain('病案主档 #71')
    expect(wrapper.text()).not.toContain('病案主档 #72')
    expect(apiMocks.getArchiveRelationDetail.mock.calls.map(([id]) => id)).toEqual([72, 71])
    expect(apiMocks.searchDataRelationArchives).toHaveBeenCalledTimes(1)
    wrapper.unmount()
  })

  it('独立核对：详情错配不进入核对，重试仍绑定原主档，旧响应不得回填', async () => {
    let resolveDetail!: (value: unknown) => void
    const row = { id: 52, sjh: '0052', matchType: 'EXACT' }
    const detail = { archive: row, statistics: [], patients: [], boxes: [], scanSummary: {}, scanSamples: [], comparisons: [], warnings: [] }
    apiMocks.searchDataRelationArchives.mockResolvedValue({ data: [row] })
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: { ...detail, archive: { id: 53 } } })
    apiMocks.getArchiveRelationDetail.mockReturnValueOnce(new Promise((resolve) => { resolveDetail = resolve }))
    const wrapper = mountPage(true)
    const vm = wrapper.vm as any
    vm.searchType = 'SJH'
    vm.searchValue = '0052'
    await vm.searchArchives()
    await flushPromises()
    expect(vm.detailError).toBe(true)
    expect(vm.archiveFocused).toBe(false)
    expect(wrapper.find('[data-archive-section="images"]').exists()).toBe(false)
    vm.retryArchive()
    expect(apiMocks.getArchiveRelationDetail).toHaveBeenLastCalledWith(52, expect.any(AbortSignal))
    expect(vm.archiveFocused).toBe(false)
    const signal = apiMocks.getArchiveRelationDetail.mock.calls[1][1] as AbortSignal
    await vm.changeArchive()
    expect(signal.aborted).toBe(true)
    resolveDetail({ data: detail })
    await flushPromises()
    expect(vm.archiveFocused).toBe(false)
    expect(vm.relationDetail).toBeNull()
    expect(vm.searchResults).toEqual([row])
    await wrapper.setProps({ archiveOnly: false })
    expect(vm.searchValue).toBe('')
    expect(vm.searchResults).toEqual([])
    wrapper.unmount()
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
    expect(wrapper.get('[aria-label="病案详情分区"]').findAll('button').map(button => button.text())).toEqual(['影像核对', '文件完整性', '修复工单', '字段对比', '关联记录'])
    for (const section of ['images', 'manifest', 'repairs', 'comparison', 'records']) {
      expect(wrapper.get(`[data-archive-section="${section}"]`).isVisible()).toBe(true)
    }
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
    const descriptions = wrapper.findAll('.mrr-info-tip').map(button => button.attributes('aria-description') ?? '')
    expect(descriptions.some(text => text.includes('不代表全量一致或权威来源'))).toBe(true)
    expect(descriptions.some(text => text.includes('不能确认本次住院'))).toBe(true)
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
      [{ state: 'LINKED', patient, candidateTruncated: true }, '身份待核实'],
      [{ state: 'LINKED', patient: { ...patient, archiveId: '8' }, candidateTruncated: false }, '关联冲突'],
      [{ state: 'CONFLICT', patient, candidateTruncated: false }, '关联冲突'],
      [{ state: 'LINKED', patient: { ...patient, archiveId: '12' }, identityState: 'REVIEW_REQUIRED', candidateTruncated: false }, '身份待核实'],
    ] as const) {
      apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: { ...payload, archive: { ...payload.archive, id: archiveId }, patientRelation: observation } })
      await vm.openArchive({ id: archiveId++, matchType: 'EXACT' })
      await flushPromises()
      expect(vm.patientLinkLabel).toBe(expected)
      expect(vm.linkedPatient).toBeNull()
      expect(wrapper.text()).toContain(expected)
    }
    wrapper.unmount()
  })

  it('旧响应只保留未关联患者编号，已关联患者同时核对主档及两码', async () => {
    const wrapper = mountPage(true)
    const vm = wrapper.vm as any
    const row = { id: 42, bah: '10000001', sjh: '007777', matchType: 'EXACT' }
    const data = (sjh: string) => ({
      archive: { ...row, resolutionState: 'UNIQUE_MATCH' },
      patients: [{ id: 8, name: '旧姓名', idcard: '旧标识', bah: row.bah }],
      patientRelation: { state: 'LINKED', identityState: 'MATCH', patient: {
        archiveId: '42',
        relationMode: 'ARCHIVE_ID',
        bah: row.bah,
        sjh,
        name: '合成姓名',
      } },
      statistics: [],
      boxes: [],
      scanSamples: [],
      scanSummary: {},
      comparisons: [],
      warnings: [],
    })
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: data('7778') })
    await vm.openArchive(row)
    expect(vm.linkedPatient).toBeNull()
    expect(JSON.stringify(vm.relationDetail)).not.toMatch(/旧姓名|旧标识|合成姓名/)
    vm.invalidateArchiveDetail()
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: data('7777') })
    await vm.openArchive(row)
    expect(vm.linkedPatient?.name).toBe('合成姓名')
    wrapper.unmount()
  })

  it.each(['statistics', 'boxes', 'scanSamples'])('%s 伪一致或超限响应清空旧详情，重试可恢复', async (key) => {
    const wrapper = mountPage(true)
    const vm = wrapper.vm as any
    const row = { id: 42, bah: '10000001', sjh: '007777', matchType: 'EXACT' }
    const archive = { ...row, resolutionState: 'UNIQUE_MATCH' }
    const detail = { archive, patients: [], statistics: [], boxes: [], scanSamples: [], scanSummary: {}, comparisons: [], warnings: [] }
    const sample = { archiveId: 42, identityState: 'MATCH', bah: row.bah, sjh: '7777' }
    for (const rows of [[{ ...sample, sjh: '7778' }], Array.from({ length: 51 }).fill(sample)]) {
      apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: { ...detail, [key]: rows } })
      await vm.openArchive(row)
      expect(vm.detailError).toBe(true)
      expect(vm.relationDetail).toBeNull()
      expect(vm.archiveShelf).toBeNull()
    }
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: { ...detail, [key]: [sample] } })
    await vm.openArchive(row)
    expect(vm.detailError).toBe(false)
    expect(vm.relationDetail[key]).toHaveLength(1)
    wrapper.unmount()
  })

  it('旧服务未核实的三表明细与对比不保留个人字段，仍保留编号观察', async () => {
    const wrapper = mountPage(true)
    const vm = wrapper.vm as any
    const row = { id: 42, bah: '10000001', sjh: '007777', matchType: 'EXACT' }
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: {
      archive: row,
      patients: [],
      scanSummary: {},
      warnings: [],
      statistics: [{ bah: row.bah, patientName: '敏感姓名' }],
      boxes: [
        { identityState: 'CODE_CONFLICT', remark: '敏感备注', boxNo: '敏感箱号' },
        { identityState: 'UNLINKED_CANDIDATE', expectedBoxNo: '敏感计划箱号' },
      ],
      scanSamples: [{ filename: '敏感文件名' }],
      comparisons: [{ field: '患者姓名', source: 'mr_statistics', sourceValue: '敏感姓名' }],
    } })
    await vm.openArchive(row)
    expect(vm.relationDetail.statistics[0].bah).toBe(row.bah)
    expect(JSON.stringify(vm.relationDetail)).not.toContain('敏感')
    wrapper.unmount()
  })

  it('同主键编号变更不能沿用旧详情，检索后重试只接受新编号', async () => {
    const wrapper = mountPage(true)
    const vm = wrapper.vm as any
    const row = { id: 42, bah: '10000001', sjh: '007777', matchType: 'EXACT' }
    const next = { ...row, sjh: '007778' }
    const detail = { archive: { ...row, resolutionState: 'UNIQUE_MATCH' }, patients: [], statistics: [], boxes: [], scanSamples: [], scanSummary: {}, comparisons: [], warnings: [] }
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: detail }).mockResolvedValueOnce({ data: detail }).mockResolvedValueOnce({ data: { ...detail, archive: { ...next, resolutionState: 'UNIQUE_MATCH' } } })
    await vm.openArchive(row)
    expect(vm.archiveShelf).toBe(row.sjh)
    await vm.openArchive(next)
    expect(vm.detailError).toBe(true)
    expect(vm.relationDetail).toBeNull()
    vm.retryArchive()
    await flushPromises()
    expect(vm.archiveShelf).toBe(next.sjh)
    wrapper.unmount()
  })

  it('详情请求被拒后立即清除查询值、候选、已选病案和旧预览', async () => {
    const wrapper = mountPage(true)
    const vm = wrapper.vm as any
    vm.searchValue = '007777'
    apiMocks.searchDataRelationArchives.mockResolvedValueOnce({ data: [{ id: 7, matchType: 'EXACT', patientName: '合成候选' }] })
    apiMocks.getArchiveRelationDetail.mockRejectedValueOnce({ response: { status: 403 } })
    await vm.searchArchives()
    await flushPromises()
    expect(vm.searchValue).toBe('')
    expect(vm.searchResults).toEqual([])
    expect(vm.selectedArchive).toBeNull()
    expect(vm.relationDetail).toBeNull()
    expect(wrapper.text()).not.toContain('合成候选')
    wrapper.unmount()
  })

  it.each([['AMBIGUOUS', '007777', null], ['UNIQUE_MATCH', '007778', null], ['UNIQUE_MATCH', '007777', '007777']])('影像跳转同时校验主档解析和本次上架号 %s %s', async (resolutionState, sjh, expected) => {
    const wrapper = mountPage(true)
    const vm = wrapper.vm as any
    const row = { id: 7, bah: '10000007', sjh: '007777', matchType: 'EXACT' }
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: { archive: { ...row, sjh, resolutionState }, statistics: [], patients: [], boxes: [], scanSummary: {}, scanSamples: [], comparisons: [], warnings: [] } })
    await vm.openArchive(row)
    expect(vm.archiveShelf).toBe(expected)
    wrapper.unmount()
  })

  it('不接受超过安全整数范围的主档编号或混入其他主档的明细', async () => {
    const wrapper = mountPage(true)
    const vm = wrapper.vm as any
    await vm.openArchive({ id: Number.MAX_SAFE_INTEGER + 1 })
    expect(apiMocks.getArchiveRelationDetail).not.toHaveBeenCalled()
    apiMocks.getArchiveRelationDetail.mockResolvedValueOnce({ data: { archive: { id: 7 }, statistics: [], patients: [], boxes: [], scanSummary: {}, scanSamples: [{ archiveId: 8 }], comparisons: [], warnings: [] } })
    await vm.openArchive({ id: 7 })
    expect(vm.detailError).toBe(true)
    expect(vm.relationDetail).toBeNull()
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
