import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import postcss from 'postcss'
import { describe, expect, it } from 'vitest'
import { readElementPlusCss } from './read-element-plus-css'

/*
 * Chrome 86 的 color-mix 回退契约。
 *
 * 这些断言不是在测样式「长什么样」，而是在守两条无法靠肉眼发现的规则：
 * 1. 「先静态值、再 color-mix」的双声明不是回退，全仓必须为 0 处；
 * 2. 已确认必须回退的分层表面与数据编码，其 @supports not 块不能在某次重构里被删掉。
 */

const srcRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..')

function walk(directory: string, collected: string[] = []): string[] {
  for (const entry of fs.readdirSync(directory, { withFileTypes: true })) {
    const target = path.join(directory, entry.name)
    if (entry.isDirectory()) {
      walk(target, collected)
    }
    else if (target.endsWith('.vue') || target.endsWith('.css')) {
      collected.push(target)
    }
  }
  return collected
}

// 注释先抹成等长空白，避免注释里的示例代码被当成真实声明。
function stripComments(css: string): string {
  return css.replace(/\/\*[\s\S]*?\*\//g, match => match.replace(/[^\n]/g, ' '))
}

function read(file: string): string {
  return stripComments(fs.readFileSync(path.join(srcRoot, file), 'utf8'))
}

function fakeFallbacks(file: string): string[] {
  const css = read(file)
  const hits: string[] = []
  for (const block of css.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
    const selector = block[1].trim().replace(/\s+/g, ' ')
    if (!selector || selector.startsWith('@')) {
      continue
    }
    const valuesByProperty = new Map<string, string[]>()
    for (const declaration of block[2].split(';')) {
      const separator = declaration.indexOf(':')
      if (separator < 1) {
        continue
      }
      const property = declaration.slice(0, separator).trim()
      if (property.startsWith('--')) {
        continue
      }
      valuesByProperty.set(property, [...(valuesByProperty.get(property) ?? []), declaration.slice(separator + 1).trim()])
    }
    for (const [property, values] of valuesByProperty) {
      const last = values.at(-1) ?? ''
      const earlierStatic = values.slice(0, -1).some(value => !value.includes('color-mix(') && value !== '')
      if (earlierStatic && last.includes('var(') && last.includes('color-mix(')) {
        hits.push(`${selector} { ${property} }`)
      }
    }
  }
  return hits
}

function notBlockAwareness(file: string) {
  const css = read(file)
  const covering = new Set<string>()
  const marker = /@supports\s+not\s*\(\s*color\s*:\s*color-mix\(/g
  for (const match of css.matchAll(marker)) {
    const open = css.indexOf('{', match.index + match[0].length)
    if (open < 0) {
      continue
    }
    let depth = 0
    let cursor = open
    for (; cursor < css.length; cursor += 1) {
      if (css[cursor] === '{') {
        depth += 1
      }
      else if (css[cursor] === '}') {
        depth -= 1
        if (depth === 0) {
          break
        }
      }
    }
    for (const rule of css.slice(open + 1, cursor).matchAll(/([^{}]+)\{/g)) {
      covering.add(rule[1].trim().replace(/\s+/g, ' '))
    }
  }
  return { hasBlock: covering.size > 0, covering }
}

// A failed mixed shorthand loses width/style as well as color. Check actual
// declarations, not merely the presence of a fallback block in the file.
function uncoveredDirectMix(css: string): string[] {
  const root = postcss.parse(css)
  const hits: string[] = []
  const probe = /^(not\s+)?\(\s*(?:color|background):\s*color-mix\(in srgb, [^)]*\)\s*\)$/i
  const normalize = (selector: string) => selector.replace(/\s+/g, ' ').trim()
  const fallbacks: Array<{ selectors: string[], property: string, offset: number }> = []
  root.walkAtRules('supports', (at) => {
    if (!probe.exec(at.params)?.[1] || at.parent?.type !== 'root') { return }
    at.walkRules((rule) => {
      if (rule.parent !== at) { return }
      rule.walkDecls((decl) => {
        if (decl.parent !== rule || decl.value.includes('color-mix(')) { return }
        fallbacks.push({ selectors: rule.selectors.map(normalize), property: decl.prop, offset: decl.source?.start?.offset ?? 0 })
      })
    })
  })
  root.walkDecls((decl) => {
    if (decl.prop.startsWith('--') || !decl.value.includes('color-mix(') || decl.parent?.type !== 'rule') { return }
    const rule = decl.parent
    let ancestor = rule.parent
    while (ancestor) {
      if (ancestor.type === 'atrule' && ancestor.name === 'supports' && probe.test(ancestor.params) && !probe.exec(ancestor.params)?.[1]) { return }
      ancestor = ancestor.parent
    }
    const offset = decl.source?.start?.offset ?? 0
    for (const selector of rule.selectors.map(normalize)) {
      if (!fallbacks.some(f => f.offset > offset && f.property === decl.prop && f.selectors.includes(selector))) {
        hits.push(`${selector} { ${decl.prop} }`)
      }
    }
  })
  return hits
}

describe('chrome 86 color-mix 回退契约', () => {
  it('直接混色只在确认支持该函数的浏览器中生效', () => {
    const offenders: string[] = []
    for (const file of walk(srcRoot)) {
      const raw = fs.readFileSync(file, 'utf8')
      const css = file.endsWith('.vue') ? [...raw.matchAll(/<style[^>]*>([\s\S]*?)<\/style>/g)].map(match => match[1]).join('\n') : raw
      if (!css.includes('color-mix(')) { continue }
      postcss.parse(css).walkDecls((decl) => {
        if (decl.prop.startsWith('--') || !decl.value.includes('color-mix(')) { return }
        for (let p = decl.parent; p; p = p.parent) {
          if (p.type === 'atrule' && p.name === 'supports' && /^\(\s*(?:background|color):\s*color-mix\(/.test(p.params)) { return }
        }
        offenders.push(`${path.relative(srcRoot, file)}:${decl.source?.start?.line} ${decl.prop}`)
      })
    }
    expect(offenders).toEqual([])
  })

  it('直接混色在逐选择器、逐属性层面具有能力增强或完整静态回退', () => {
    const offenders = walk(srcRoot).flatMap((file) => {
      const raw = fs.readFileSync(file, 'utf8')
      const css = file.endsWith('.vue') ? [...raw.matchAll(/<style[^>]*>([\s\S]*?)<\/style>/g)].map(match => match[1]).join('\n') : raw
      if (!css.includes('color-mix(')) { return [] }
      return uncoveredDirectMix(css).map(hit => `${path.relative(srcRoot, file)}: ${hit}`)
    })
    expect(offenders).toEqual([])
  })

  it('不将颜色长属性、无关选择器、过早声明当作完整回退', () => {
    const mixed = '.example { border: 1px solid color-mix(in srgb, var(--primary), transparent); }'
    const fallback = (selector: string, declaration: string) => `@supports not (color: color-mix(in srgb, #000 50%, #fff)) { ${selector} { ${declaration}; } }`
    expect(uncoveredDirectMix(mixed + fallback('.example', 'border-color: red'))).toHaveLength(1)
    expect(uncoveredDirectMix(mixed + fallback('.other', 'border: 1px solid red'))).toHaveLength(1)
    expect(uncoveredDirectMix(fallback('.example', 'border: 1px solid red') + mixed)).toHaveLength(1)
    expect(uncoveredDirectMix(mixed + fallback('.example', 'border: 1px solid red'))).toEqual([])
    expect(uncoveredDirectMix(`@supports (color: color-mix(in srgb, #000 50%, #fff)) { ${mixed} }`)).toEqual([])
  })

  it('全仓不存在「先静态值再 color-mix」的假回退', () => {
    const offenders = walk(srcRoot)
      .flatMap(file => fakeFallbacks(path.relative(srcRoot, file).split(path.sep).join('/'))
        .map(hit => `${path.relative(srcRoot, file).split(path.sep).join('/')} -> ${hit}`))
    expect(offenders).toEqual([])
  })

  it('搜索及主色状态表面在旧浏览器复用运行时静态色阶', () => {
    const css = read('assets/styles/browser-compatibility.css')
    expect([...css.matchAll(/--mrr-tone-primary-soft:\s*var\(--el-color-primary-light-9, #[a-f0-9]{6}\);/g)]).toHaveLength(2)
    expect([...css.matchAll(/--mrr-tone-primary-border:\s*var\(--el-color-primary-light-7, #[a-f0-9]{6}\);/g)]).toHaveLength(2)
    const search = read('assets/styles/components/glass-surface.css')
    expect(search).toMatch(/\[data-index\] > a\.bg-accent \{[^}]*background-color: var\(--mrr-tone-primary-soft\);[^}]*border-color: var\(--mrr-tone-primary-border\);/)
  })

  it('旧浏览器导航及焦点环复用运行时主色色阶', () => {
    const css = read('assets/styles/browser-compatibility.css')
    expect(css).toContain('--mrr-navigation-active: var(--el-color-primary-light-9, #eaf0fe);')
    expect(css).toContain('--mrr-navigation-active: var(--el-color-primary-light-8, #1c2d4d);')
    expect([...css.matchAll(/--mrr-navigation-active-border:\s*var\(--el-color-primary-light-7, #[a-f0-9]{6}\);/g)]).toHaveLength(2)
    expect(css).toContain('--mrr-focus-ring: 0 0 0 3px var(--el-color-primary-light-7, #bacbee);')
    expect(css).toContain('--mrr-field-focus-ring: 0 0 0 2px var(--el-color-primary-light-8, #d3e0f9);')
  })

  it('档案袋使用静态卡面与浅色科室底，不需要选中混色回退', () => {
    const css = read('views/statistics-detail/ArchiveDetailContent.vue')
    expect(css).toMatch(/\.folder-tab \{[^}]*color: var\(--mrr-muted-foreground\)/)
    expect(css).toMatch(/\.folder-card-body \{[^}]*background: var\(--mrr-card\)/)
    expect(css).toMatch(/\.folder-card-body::before \{[^}]*background: var\(--folder-accent\)/)
    expect(css).not.toContain('color-mix(')
    expect(css).not.toContain('folder-selected-label')
  })

  it('热力图四档色阶在 86 上仍可分辨', () => {
    const { covering } = notBlockAwareness('components/charts/MrrRequestHeatmap.vue')
    for (const selector of ['.level-0', '.level-1', '.level-2', '.level-3']) {
      expect(covering.has(selector)).toBe(true)
    }
  })

  it('表格表头与行悬停底色由变量级重设兜底', () => {
    const css = readElementPlusCss()
    expect(css).toMatch(/--el-table-header-bg-color:\s*color-mix\(/)
    const table = read('assets/styles/element-plus/data-display.css')
    expect(table).toMatch(/body \.el-table \{[^}]*--el-table-header-bg-color:\s*var\(--mrr-muted\)/)
    expect(table).toMatch(/@supports \(color: color-mix\([^)]*\)\) \{[^@]*--el-table-row-hover-bg-color:\s*color-mix\(/)
    expect(read('assets/styles/element-plus/forms-geometry-viewer.css')).not.toContain('--el-table-header-bg-color')
  })

  it('工作台表面、图标与拖拽反馈直接使用旧浏览器可用的静态颜色', () => {
    const css = read('views/home/DashboardWorkspace.vue')
    expect(css).toMatch(/background:\s*linear-gradient\(rgba?\(var\(--widget-tint-rgb\), var\(--widget-tint-alpha\)\)/)
    expect(css).not.toMatch(/--widget-(surface|border):\s*color-mix/)
    expect(css).toMatch(/background:\s*var\(--widget-icon-surface/)
    expect(css).toMatch(/\.dashboard-widget\.is-drag-over\s*\{[^}]*border-color:\s*var\(--widget-accent\)/)
  })

  it('帮助页文档卡复用静态语义表面，注册页审核条带静态回退', () => {
    const help = read('views/help/index.vue')
    expect(help).toContain('<MrrSectionCard')
    expect(help).toContain('background: var(--card-icon-bg)')
    expect(help).not.toContain('color-mix(')

    const register = notBlockAwareness('components/AccountForm/RegisterForm.vue')
    expect(register.covering.has('.review-flow')).toBe(true)
    expect(register.covering.has('.form-section')).toBe(true)
  })

  it('危险模式徽标与安全标识块带静态回退', () => {
    const badge = notBlockAwareness('layouts/components/Logo/index.vue')
    expect(badge.covering.has('.developer-mode-badge')).toBe(true)

    const mark = notBlockAwareness('views/password/change-required.vue')
    expect(mark.covering.has('.security-mark')).toBe(true)
  })

  it('主按钮与危险按钮在旧浏览器保留可见描边和危险悬停底色', () => {
    const { covering } = notBlockAwareness('assets/styles/element-plus/foundation-buttons.css')
    expect(covering.has('.el-button--danger:not(.is-link):not(.is-text):not(.is-plain):not(.is-disabled):hover')).toBe(true)
    expect(covering.has('body .el-button--primary.is-plain')).toBe(true)
    expect(covering.has('body .el-button--primary.is-plain:not(.is-disabled):hover')).toBe(true)
    expect(covering.has('body .el-button--danger.is-plain')).toBe(true)
  })

  it('导航模式示意图和影像分类选中态先有可用基线，再按能力增强', () => {
    const settings = read('views/settings/components/AppConfigPanel.vue')
    expect(settings).toMatch(/\.mode::after\s*\{[^}]*background: var\(--el-color-primary\);[^}]*opacity: 0\.6;/)
    expect(settings).toMatch(/\.mode-container\s*\{[^}]*background: var\(--mrr-tone-primary-soft\);/)
    expect(settings).toMatch(/@supports \(color: color-mix\([^)]*\)\)\s*\{\s*\.mode-container\s*\{/)
    const types = read('views/statistics/archive/components/TypeFilterBar.vue')
    expect(types).toMatch(/\.type-tab-entry\.active\s*\{[^}]*border-color: var\(--mrr-navigation-active-border\);/)
    expect(types).not.toMatch(/\.type-tab-entry\.active\s*\{[^}]*color-mix\(/)
  })

  it('焦点环不自己算混色，走已带回退的 --mrr-ring', () => {
    for (const file of ['components/MrrTableActions/index.vue', 'components/SystemAdminContactPopover/index.vue']) {
      const css = read(file)
      expect(css).toMatch(/outline:\s*2px solid var\(--mrr-ring\)/)
      expect(css).not.toMatch(/outline:\s*2px solid color-mix\(/)
    }
  })
})

describe('分段标签的 Chrome 86 选择器契约', () => {
  it('首尾标签使用等价显式选择器而非 :is()', () => {
    const css = read('assets/styles/components/form-controls.css')
    expect(css).toContain('.mrr-segmented-tabs > .el-tabs__header .el-tabs__item:nth-child(2),')
    expect(css).toContain('.mrr-segmented-tabs > .el-tabs__header .el-tabs__item:last-child {')
    expect(css.replace(/\/\*[\s\S]*?\*\//g, '')).not.toMatch(/:is\(/)
  })
})
