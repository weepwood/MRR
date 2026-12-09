import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..')
function sources(dir: string): string[] {
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const file = path.join(dir, entry.name)
    if (entry.isDirectory()) { return entry.name === '__tests__' ? [] : sources(file) }
    return /\.(?:vue|ts|tsx|css|scss)$/.test(entry.name) && !/\.test\.[jt]sx?$/.test(entry.name) ? [file] : []
  })
}

describe('唯一基础控件归属', () => {
  it('无调用的历史辅助组件不再恢复', () => {
    for (const component of ['FaAuth', 'FaFixedActionBar', 'FaPageHeader', 'FaPasswordStrength', 'FaSearchBar']) {
      expect(fs.existsSync(path.join(root, 'ui/components', component))).toBe(false)
    }
    const legacy = sources(root).filter(file => /\bFa(?:Auth|FixedActionBar|PageHeader|PasswordStrength|SearchBar)\b/.test(fs.readFileSync(file, 'utf8')))
    expect(legacy.map(file => path.relative(root, file))).toEqual([])
  })

  it('无业务调用的旧通知与上传预览链不恢复', () => {
    for (const component of ['FaNotification', 'FaFileUpload', 'FaImageUpload', 'FaImagePreview']) {
      expect(fs.existsSync(path.join(root, 'ui/components', component))).toBe(false)
    }
    const legacy = sources(root).filter(file => /\b(?:Fa(?:Notification|FileUpload|ImageUpload|ImagePreview)|useFa(?:Notification|ImagePreview)|faNotification)\b/.test(fs.readFileSync(file, 'utf8')))
    expect(legacy.map(file => path.relative(root, file))).toEqual([])
  })

  it('头像、进度、分隔线及无调用卡片和折叠不恢复旧实现', () => {
    for (const component of ['FaAvatar', 'FaProgress', 'FaDivider', 'FaCard', 'FaCollapsible']) {
      expect(fs.existsSync(path.join(root, 'ui/components', component))).toBe(false)
    }
    const legacy = sources(root).filter(file => /\bFa(?:Avatar|Progress|Divider|Card|Collapsible)\b/.test(fs.readFileSync(file, 'utf8')))
    expect(legacy.map(file => path.relative(root, file))).toEqual([])
  })

  it('账户与标签页菜单不恢复旧实现', () => {
    for (const component of ['FaDropdown', 'FaContextMenu']) {
      expect(fs.existsSync(path.join(root, 'ui/components', component))).toBe(false)
    }
    const legacy = sources(root).filter(file => /\bFa(?:Dropdown|ContextMenu)\b/.test(fs.readFileSync(file, 'utf8')))
    expect(legacy.map(file => path.relative(root, file))).toEqual([])
    expect(fs.readFileSync(path.join(root, 'components/AccountButton/index.vue'), 'utf8')).toContain('<el-dropdown')
    expect(fs.readFileSync(path.join(root, 'layouts/components/Topbar/Tabbar/index.vue'), 'utf8')).toContain('virtual-triggering')
  })

  it('命令菜单、账号菜单和虚拟上下文菜单各有唯一原生归属', () => {
    const expected = {
      'components/AccountButton/index.vue': 1,
      'components/MrrCommandMenu/index.vue': 1,
      'layouts/components/Topbar/Tabbar/index.vue': 1,
    }
    const actual: Record<string, number> = {}
    for (const file of sources(root).filter(file => file.endsWith('.vue'))) {
      const relative = path.relative(root, file).split(path.sep).join('/')
      if (relative.startsWith('views/ui-components/')) { continue }
      const source = fs.readFileSync(file, 'utf8')
      const tags = [...source.matchAll(/<(?:el-dropdown|ElDropdown)(?=[\s/>])[^>]*>/g)]
      if (!tags.length) { continue }
      actual[relative] = tags.length
      const surface = relative.includes('AccountButton') ? 'mrr-account-menu' : relative.includes('Tabbar') ? 'mrr-context-menu' : 'mrr-command-menu'
      for (const [tag] of tags) { expect(tag, relative).toContain(surface) }
    }
    expect(actual).toEqual(expected)
  })

  it('对话框和抽屉使用唯一底层实现', () => {
    for (const component of ['FaModal', 'FaDrawer']) {
      expect(fs.existsSync(path.join(root, 'ui/components', component))).toBe(false)
    }
    const legacy = sources(root).filter(file => /\bFa(?:Modal|Drawer)\b/.test(fs.readFileSync(file, 'utf8')))
    expect(legacy.map(file => path.relative(root, file))).toEqual([])
    expect(fs.readFileSync(path.join(root, 'components/MrrDialog/index.vue'), 'utf8')).toContain('<el-dialog')
    expect(fs.readFileSync(path.join(root, 'components/MrrDrawer/index.vue'), 'utf8')).toContain('<el-drawer')
  })

  it('业务浮层原生旁路只能出现在迁移清单，禁止新增分叉', () => {
    // Transitional inventory, not permanent exceptions. Remove entries only
    // after migrating the caller and verifying its behavior. Gallery comparisons
    // intentionally exercise both the underlying primitive and the wrapper.
    const pending: Record<string, Record<string, number>> = {
      dialog: {},
      drawer: {},
      tooltip: {},
    }
    const owners: Record<string, string> = {
      dialog: 'components/MrrDialog/index.vue',
      drawer: 'components/MrrDrawer/index.vue',
      tooltip: 'components/MrrTooltip/index.vue',
    }
    const vueSources = sources(root).filter(file => file.endsWith('.vue'))
    for (const [kind, entries] of Object.entries(pending)) {
      const actual: Record<string, number> = {}
      for (const file of vueSources) {
        const relative = path.relative(root, file).split(path.sep).join('/')
        if (relative === owners[kind] || relative.startsWith('views/ui-components/')) { continue }
        const source = fs.readFileSync(file, 'utf8').replace(/<!--[\s\S]*?-->/g, '')
        const pascal = kind.charAt(0).toUpperCase() + kind.slice(1)
        const count = [...source.matchAll(new RegExp(`<(?:el-${kind}|El${pascal})(?=[\\s/>])`, 'g'))].length
        if (count) { actual[relative] = count }
      }
      expect(actual, `${kind}: 移除已迁移条目，不新增原生旁路`).toEqual(entries)
    }
  })

  it('业务卡片只由分区卡和指标卡持有原生容器', () => {
    const expected = {
      'components/MrrMetricCard/index.vue': 1,
      'components/MrrSectionCard/index.vue': 1,
    }
    const actual: Record<string, number> = {}
    for (const file of sources(root).filter(file => file.endsWith('.vue'))) {
      const relative = path.relative(root, file).split(path.sep).join('/')
      if (relative.startsWith('views/ui-components/')) { continue }
      const source = fs.readFileSync(file, 'utf8').replace(/<!--[\s\S]*?-->/g, '')
      const count = [...source.matchAll(/<(?:el-card|ElCard)(?=[\s/>])/g)].length
      if (count) { actual[relative] = count }
    }
    expect(actual).toEqual(expected)
  })

  it('业务动态浮层不直接引用原生组件值（含导入别名）', () => {
    const allowed = new Set([
      'components/MrrDialog/index.vue',
      'components/MrrDrawer/index.vue',
      'components/MrrTooltip/index.vue',
    ])
    const direct = sources(root).filter((file) => {
      if (!/\.(?:vue|ts|tsx)$/.test(file) || file.endsWith('.d.ts')) { return false }
      const relative = path.relative(root, file).split(path.sep).join('/')
      if (allowed.has(relative) || relative.startsWith('views/ui-components/')) { return false }
      const source = fs.readFileSync(file, 'utf8').replace(/<!--[\s\S]*?-->|\/\*[\s\S]*?\*\//g, '').replace(/^\s*\/\/.*$/gm, '')
      // Check native identifiers as well as tags, so :is and imported aliases
      // cannot silently bypass the static tag inventory.
      return /\b(?:ElDialog|ElDrawer|ElTooltip)\b/.test(source)
    })
    expect(direct.map(file => path.relative(root, file))).toEqual([])
  })

  it('业务状态标签归属收口，普通标签只保留经审计的用途', () => {
    const expected: Record<string, number> = {
      'components/MrrDataTablePanel/index.vue': 1, // Result count
      'components/ScanQueryDiagnostics/index.vue': 1, // Read-only scope
      'views/archive-boxes/index.vue': 1, // Abnormal count
      'views/audit-images/components/AuditAnalytics.vue': 2, // Export capability
      'views/audit-images/index.vue': 1, // Access category
      'views/auth-test/index.vue': 1, // Permission scope
      'views/data-relations/index.vue': 3, // Match categories and read-only scope
      'views/database-browse/index.vue': 2, // Privacy and page-size limits
      'views/logs/index.vue': 1, // HTTP method
      'views/nginx-browser/index.vue': 1, // Read-only scope
      'views/operations-center/DeliveryStatusCard.vue': 1, // Delivery mode category
      'views/operations-center/index.vue': 5, // Counts, version and permission matrix
      'views/oss-browser/index.vue': 1, // Read-only scope
      'views/oss-migration/index.vue': 6, // Counts and result completeness
      'views/patients/components/PatientAnalyticsPanel.vue': 1, // Match category
      'views/permissions/index.vue': 5, // Role/permission labels and removable chips
      'views/settings/components/DeveloperSettings.vue': 1, // Input format hint
      'views/settings/components/ExternalLinksSettings.vue': 1, // Count
      'views/settings/components/ImageDirectoryRoutingSettings.vue': 1, // Rule source
      'views/settings/components/RuntimeSettings.vue': 1, // Configuration source
      'views/statistics-detail/ArchiveDetailContent.vue': 1, // Category
      'views/statistics/archive/components/ArchiveCaseList.vue': 1, // Count
      'views/statistics/index.vue': 1, // Count
    }
    const actual: Record<string, number> = {}
    for (const file of sources(root).filter(file => file.endsWith('.vue'))) {
      const relative = path.relative(root, file).split(path.sep).join('/')
      if (relative.startsWith('views/ui-components/')) { continue }
      const count = [...fs.readFileSync(file, 'utf8').replace(/<!--[\s\S]*?-->/g, '').matchAll(/<(?:el-tag|ElTag)(?=[\s/>])/g)].length
      if (count) { actual[relative] = count }
    }
    expect(actual).toEqual(expected)
  })

  it('空态与加载反馈不重新引入原生业务旁路', () => {
    const direct = sources(root).filter(file => file.endsWith('.vue') && !file.includes('/views/ui-components/') && /<(?:el-empty|ElEmpty|el-skeleton|ElSkeleton)(?=[\s/>])/.test(fs.readFileSync(file, 'utf8')))
    expect(direct.map(file => path.relative(root, file))).toEqual([])
  })

  it('普通单值分段选择不重新引入拼接按钮组', () => {
    // Only the two graphical print choices retain the specialized radio buttons.
    const direct = sources(root).filter(file => file.endsWith('.vue') && /<(?:el-radio-button|ElRadioButton)(?=[\s/>])/.test(fs.readFileSync(file, 'utf8')))
    expect(direct.map(file => path.relative(root, file))).toEqual(['views/statistics/archive/components/print/PrintStudio.vue'])
    expect([...fs.readFileSync(direct[0]!, 'utf8').matchAll(/<(?:el-radio-button|ElRadioButton)(?=[\s/>])/g)]).toHaveLength(2)
  })

  it('内容页签复用 Home/End 键盘契约而不新增独立处理器', () => {
    for (const file of sources(root).filter(file => file.endsWith('.vue'))) {
      const source = fs.readFileSync(file, 'utf8').replace(/<!--[\s\S]*?-->/g, '')
      for (const [tag] of source.matchAll(/<(?:el-tabs|ElTabs)(?=[\s/>])[^>]*>/g)) {
        expect(tag, path.relative(root, file)).toContain('@keydown="handleContentTabKey"')
      }
    }
  })

  it('业务确认框不绕过共享 ActionDialog 队列', () => {
    const direct = sources(root).filter(file => /\.(?:vue|ts|tsx)$/.test(file) && /\bElMessageBox\s*\./.test(fs.readFileSync(file, 'utf8')))
    expect(direct.map(file => path.relative(root, file))).toEqual([])
  })

  it('提示与轻量气泡不恢复旧浮层实现', () => {
    for (const component of ['FaTooltip', 'FaPopover']) {
      expect(fs.existsSync(path.join(root, 'ui/components', component))).toBe(false)
    }
    const legacy = sources(root).filter(file => /\bFa(?:Tooltip|Popover)\b/.test(fs.readFileSync(file, 'utf8')))
    expect(legacy.map(file => path.relative(root, file))).toEqual([])
    const policy = fs.readFileSync(path.join(root, 'components/MrrTooltip/index.vue'), 'utf8')
    expect(policy).toContain('<el-tooltip')
    expect(policy).not.toMatch(/reka-ui/)
  })

  it('所有按钮与按钮组已迁移，不恢复旧实现或样式', () => {
    for (const component of ['FaButton', 'FaButtonGroup']) {
      expect(fs.existsSync(path.join(root, 'ui/components', component))).toBe(false)
    }
    const legacy = sources(root).filter(file => /\bFaButton(?:Group)?\b|\.fa-button-(?:control|group)\b/.test(fs.readFileSync(file, 'utf8')))
    expect(legacy.map(file => path.relative(root, file))).toEqual([])
  })

  it('输入和文本域已迁移，不恢复旧实现', () => {
    for (const component of ['FaInput', 'FaTextarea']) {
      expect(fs.existsSync(path.join(root, 'ui/components', component))).toBe(false)
    }
    const legacy = sources(root).filter(file => /\bFa(?:Input|Textarea)\b|\.fa-(?:input|textarea)-control\b/.test(fs.readFileSync(file, 'utf8')))
    expect(legacy.map(file => path.relative(root, file))).toEqual([])
  })

  it('已迁移的全局按钮调用不得恢复 FaButton', () => {
    const migrated = [
      'components/AccountButton/index.vue',
      'layouts/components/AppSetting/index.vue',
      'layouts/components/Logo/index.vue',
      'layouts/components/SubSidebar/index.vue',
      'layouts/components/Topbar/Toolbar/ColorScheme/index.vue',
      'layouts/components/Topbar/Toolbar/Fullscreen/index.vue',
      'layouts/components/Topbar/Toolbar/NavSearch/index.vue',
      'layouts/components/Topbar/Toolbar/PageReload/index.vue',
      'layouts/components/Topbar/Toolbar/leftSide.vue',
    ]
    for (const file of migrated) {
      const source = fs.readFileSync(path.join(root, file), 'utf8')
      expect(source, file).not.toMatch(/\bFaButton\b/)
      expect(source, file).toContain('<el-button')
    }
  })

  it('页签已迁移，不恢复旧实现或直接导入', () => {
    expect(fs.existsSync(path.join(root, 'ui/components/FaTabs'))).toBe(false)
    const legacy = sources(root).filter(file => /\bFaTabs\b/.test(fs.readFileSync(file, 'utf8')))
    expect(legacy.map(file => path.relative(root, file))).toEqual([])
  })

  it('选择器及滑块已迁移，不恢复旧实现或旧样式锚点', () => {
    for (const component of ['FaSelect', 'FaSlider']) {
      expect(fs.existsSync(path.join(root, 'ui/components', component))).toBe(false)
    }
    const legacy = sources(root).filter(file => /\bFa(?:Select|Slider)\b|\.fa-(?:select|slider)\b/.test(fs.readFileSync(file, 'utf8')))
    expect(legacy.map(file => path.relative(root, file))).toEqual([])
  })

  it('复选框已全量迁移，不恢复旧实现或直接导入', () => {
    expect(fs.existsSync(path.join(root, 'ui/components/FaCheckbox'))).toBe(false)
    const legacy = sources(root).filter(file => /\bFaCheckbox\b|\.fa-checkbox\b/.test(fs.readFileSync(file, 'utf8')))
    expect(legacy.map(file => path.relative(root, file))).toEqual([])
  })

  it('开关已经迁移到 Element Plus，不能恢复旧实现或旧样式锚点', () => {
    expect(fs.existsSync(path.join(root, 'ui/components/FaSwitch'))).toBe(false)
    const legacy = sources(root).filter(file => /\bFaSwitch\b|\.fa-switch\b/.test(fs.readFileSync(file, 'utf8')))
    expect(legacy.map(file => path.relative(root, file))).toEqual([])
  })
  it('已迁移的业务字段不恢复重复原生实现', () => {
    const fields = [
      ['views/data-relations/ArchiveManifestCard.vue', /<select\b/, '<el-select'],
      ['views/statistics/archive/components/OcrPanel.vue', /<textarea\b/, '<el-input'],
      ['views/statistics/archive/components/ArchiveQueryFailure.vue', /<input\b/, '<el-input'],
      ['layouts/components/Topbar/Toolbar/NavSearch/search.vue', /<input\b/, '<el-input'],
    ] as const
    for (const [file, legacy, control] of fields) {
      const source = fs.readFileSync(path.join(root, file), 'utf8')
      expect(source, file).not.toMatch(legacy)
      expect(source, file).toContain(control)
    }
  })

  it('业务图标尺寸与设置滑块使用共享归属', () => {
    const read = (file: string) => fs.readFileSync(path.join(root, file), 'utf8')
    expect(read('assets/styles/tokens.css')).toContain('--mrr-control-icon-size: 16px')
    expect(read('assets/styles/tokens.css')).toContain('--mrr-button-icon-gap: 6px')
    expect(read('assets/styles/element-plus/foundation-buttons.css')).toContain('var(--mrr-control-icon-size)')
    expect(read('ui/components/FaIcon/index.vue')).toContain('mrr-icon')
    expect(read('assets/styles/components/form-controls.css')).toContain('.mrr-settings-slider-control')
    for (const file of ['ArchiveSettings.vue', 'SecuritySettings.vue']) {
      const source = read(`views/settings/components/${file}`)
      expect(source).toContain('mrr-settings-slider-control')
      expect(source).not.toMatch(/\.slider-control\s*:deep/)
    }
  })
  it('业务页头只允许公共实现和唯一尺寸', () => {
    const css = fs.readFileSync(path.join(root, 'assets/styles/components/page-header.css'), 'utf8')
    expect(css).not.toContain('mrr-page-header--compact')
    expect(css).not.toContain('--mrr-summary-min-height')
    for (const file of ['views/settings/components/UnifiedSettingsPage.vue', 'views/help/index.vue']) {
      const source = fs.readFileSync(path.join(root, file), 'utf8')
      expect(source).toContain('<MrrPageShell')
      expect(source).toContain('<MrrPageHeader')
      expect(source).not.toMatch(/<header class="(?:page-header|help-header)"/)
    }
  })
})
