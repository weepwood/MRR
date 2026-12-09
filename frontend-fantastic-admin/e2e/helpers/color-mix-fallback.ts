import type { Page } from '@playwright/test'

/**
 * Exercise authored fallback branches and invalid-at-computed-value mix
 * declarations in the selected dev style sheets. Not old-engine emulation.
 */
export async function simulateColorMixFallback(page: Page, markers: string[]) {
  return page.evaluate((markers) => {
    let changed = 0
    for (const style of document.querySelectorAll('style')) {
      const css = style.textContent || ''
      if (!markers.some(marker => css.includes(marker))) { continue }
      const next = css
        .replace(/@supports\s+not\s*\(\s*color:\s*color-mix\(in srgb, #000 50%, #fff\)\s*\)/g, '@supports (display: block)')
        .replace(/@supports\s*\(\s*color:\s*color-mix\(in srgb, #000 50%, #fff\)\s*\)/g, '@supports (display: mrr-unsupported)')
        .replace(/color-mix\((?:[^()]|\([^()]*\))*\)/g, 'var(--mrr-test-unsupported-mix)')
      if (next !== css) { style.textContent = next; changed++ }
    }
    return changed
  }, markers)
}
