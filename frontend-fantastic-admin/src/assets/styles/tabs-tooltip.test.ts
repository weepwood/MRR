import fs from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'

const srcRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..')
const read = (file: string) => fs.readFileSync(path.join(srcRoot, file), 'utf8')

describe('页签共享选中底板', () => {
  it('分段页签使用实测宽度的单一底板，并保留首次定位与尺寸重算', () => {
    const component = read('composables/useSlidingIndicator.ts')
    const styles = read('assets/styles/components/form-controls.css')
    const tokens = read('assets/styles/tokens.css')
    const tabbar = read('layouts/components/Topbar/Tabbar/index.vue')
    expect(tokens).not.toContain('--mrr-indicator-left')
    expect(tokens).not.toContain('--mrr-indicator-width')
    expect(styles).toContain('--mrr-indicator-left: 0px;')
    expect(tabbar).toContain('--mrr-indicator-left: 0px;')
    expect(component).toContain('selected.offsetLeft')
    expect(component).toContain('selected.offsetWidth')
    expect(component).toContain('new ResizeObserver')
    expect(component).toContain('track.setAttribute(\'data-indicator-still\', \'\')')
    expect(styles).toContain('.el-tabs__nav::before')
    expect(styles).toContain('width: var(--mrr-indicator-width, 0)')
    expect(styles).toContain('transform: translateX(var(--mrr-indicator-left, 0))')
    expect(styles).toContain('.el-tabs__nav[data-indicator-still]::before')
    expect(styles).toContain('width: max-content;')
  })

  it('页面路由页签也复用同一滑动底板', () => {
    const tabbar = read('layouts/components/Topbar/Tabbar/index.vue')
    expect(tabbar).toContain('useSlidingIndicator')
    expect(tabbar).toContain('\'.tab.actived\'')
    expect(tabbar).toContain('.tab-container')
    expect(tabbar).toContain('&[data-indicator-ready] .tab.actived .tab-background')
  })
})

describe('tooltip 与信息提示的统一浮层表面', () => {
  it('tooltip 的宽度、间距、层级与动效来自 MRR 令牌', () => {
    const styles = read('assets/styles/element-plus/floating-feedback.css')
    expect(styles).toContain('z-index: var(--mrr-z-overlay-top) !important;')
    expect(styles).toContain('max-width: min(320px, calc(100vw - 32px));')
    expect(styles).toContain('padding: 7px 10px;')
    expect(styles).toContain('border-radius: var(--mrr-radius-md);')
    expect(styles).toContain('transition: opacity var(--mrr-motion-feedback) var(--mrr-ease-out);')
  })

  it('信息提示按钮保留键盘焦点与轻量悬停表面', () => {
    const component = read('components/MrrInfoTip/index.vue')
    expect(component).toContain('.mrr-info-tip:focus-visible')
    expect(component).toContain('background: var(--mrr-accent);')
    expect(component).toContain('aria-expanded')
    expect(component).toContain('@click.stop="activate"')
  })
})
