import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import postcss from 'postcss'
import { describe, expect, it } from 'vitest'
import { readElementPlusCss } from './read-element-plus-css'

const dir = path.dirname(fileURLToPath(import.meta.url))

describe('element Plus 样式模块级联契约', () => {
  it('桥接模块按实际声明顺序加载，且无遗漏或重复', () => {
    const entry = fs.readFileSync(path.join(dir, 'element-plus-overrides.css'), 'utf8')
    const modules = [...entry.matchAll(/@import "\.\/element-plus\/([a-z-]+\.css)";/g)].map(match => match[1])
    expect(modules).toEqual(['foundation-buttons.css', 'fields.css', 'floating-feedback.css', 'data-display.css', 'forms-geometry-viewer.css', 'overlay-shells.css', 'menus.css', 'auxiliary-controls.css'])
    expect([...modules].sort()).toEqual(fs.readdirSync(path.join(dir, 'element-plus')).filter(name => name.endsWith('.css')).sort())
    expect(readElementPlusCss()).not.toContain('@import')
  })

  it('导航搜索和设置遮罩只在浮层模块绘制', () => {
    const shell = fs.readFileSync(path.join(dir, 'element-plus/overlay-shells.css'), 'utf8')
    const glass = fs.readFileSync(path.join(dir, 'components/glass-surface.css'), 'utf8')
    const warm = fs.readFileSync(path.join(dir, 'themes/warm-flat.css'), 'utf8')
    for (const name of ['mrr-vscode-overlay', 'mrr-vscode-search-overlay']) {
      expect(shell).toContain(`.mrr-dialog-mask.${name} {`)
      expect(glass).not.toContain(`.${name}`)
    }
    expect(warm).not.toContain('.mrr-vscode-search [data-index]')
  })

  it('表格、分页及阅读器的重复根规则不再分散于同一媒体层', () => {
    const read = (name: string) => fs.readFileSync(path.join(dir, 'element-plus', name), 'utf8')
    const data = read('data-display.css')
    const viewer = read('forms-geometry-viewer.css')
    expect(data.match(/^body \.el-table \{/gm)).toHaveLength(1)
    expect(data.match(/^body \.el-pagination \.el-pagination__sizes \.el-select__wrapper \{/gm)).toHaveLength(1)
    for (const selector of [
      'body .el-image-viewer__actions.mrr-floating-viewer-toolbar',
      'body .mrr-floating-viewer-toolbar.is-toolbar-vertical .viewer-toolbar-content',
      'body .mrr-floating-viewer-toolbar .reader-more-popper',
      'body .mrr-floating-viewer-toolbar .reader-more-popper .viewer-action',
    ]) {
      expect(postcss.parse(viewer).nodes.filter(node => node.type === 'rule' && node.selector === selector)).toHaveLength(1)
    }
    const material = postcss.parse(viewer).nodes.find(node => node.type === 'rule' && node.selector === 'body .preview-panel .mrr-inline-toolbar.mrr-floating-viewer-toolbar')
    expect(material?.toString()).toContain('background: transparent')
    expect(material?.toString()).toContain('border-color: transparent')
    expect(viewer).not.toContain('@supports not (color: color-mix')
    expect(read('foundation-buttons.css')).toContain('@supports not (color: color-mix')
  })

  it('命令菜单颜色由菜单模块统一持有，禁用态不争夺 important', () => {
    const menus = fs.readFileSync(path.join(dir, 'element-plus/menus.css'), 'utf8')
    const actions = fs.readFileSync(path.join(dir, '../../components/MrrTableActions/index.vue'), 'utf8')
    for (const tone of ['danger', 'warning', 'success']) {
      expect(menus).toContain(`[data-menu-tone="${tone}"]:not(.is-disabled)`)
    }
    expect(menus).not.toContain('!important')
    expect(actions).not.toContain('!important')
    expect(actions).not.toContain('mrr-table-actions__menu-item--')
  })

  it('侧栏与沉浸式工作区不重复持有全局强制样式', () => {
    const read = (name: string) => fs.readFileSync(path.join(dir, '../../', name), 'utf8')
    for (const name of ['MainSidebar', 'SubSidebar']) {
      expect(read(`layouts/components/${name}/index.vue`)).not.toContain('!important')
    }
    expect(read('views/statistics/archive.vue')).not.toContain(':global(body.archive-immersive')
    const shell = read('assets/styles/components/archive-workspace.css')
    const rules = postcss.parse(shell)
    rules.walkRules((rule) => {
      if (rule.selector.includes('.main-container') || rule.selector.includes('.toolbar-container')) {
        rule.walkDecls(decl => expect(decl.important).toBeFalsy())
      }
    })
    expect(shell).toContain('body.archive-immersive .toolbar-container')
  })

  it('全局桥接先于共享组件和最终主题', () => {
    const entry = fs.readFileSync(path.join(dir, 'globals.css'), 'utf8')
    const order = ['tokens.css', 'browser-compatibility.css', 'element-plus-overrides.css', 'components/corner-shape.css', 'components/form-controls.css', 'themes/warm-flat.css'].map(name => entry.indexOf(`@import "./${name}";`))
    expect(order.every(i => i >= 0)).toBe(true)
    expect(order).toEqual([...order].sort((a, b) => a - b))
  })
})
