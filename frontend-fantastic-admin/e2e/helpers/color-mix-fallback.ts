import type { Page } from '@playwright/test'

/**
 * Exercise authored fallback branches and invalid-at-computed-value mix
 * declarations in the selected dev style sheets. Not old-engine emulation.
 */
export async function simulateColorMixFallback(page: Page, markers: string[], options: { invalidateDeclarations?: boolean, requireAllMarkers?: boolean } = {}) {
  return page.evaluate(({ markers, invalidateDeclarations, requireAllMarkers }) => {
    let changed = 0
    for (const style of document.querySelectorAll('style')) {
      const css = style.textContent || ''
      if (!(requireAllMarkers ? markers.every(marker => css.includes(marker)) : markers.some(marker => css.includes(marker)))) { continue }
      let next = css
        .replace(/@supports\s+not\s*\(\s*color:\s*color-mix\(in srgb, #000 50%, #fff\)\s*\)/g, '@supports (display: block)')
        .replace(/@supports\s*\(\s*color:\s*color-mix\(in srgb, #000 50%, #fff\)\s*\)/g, '@supports (display: mrr-unsupported)')
      if (invalidateDeclarations) { next = next.replace(/color-mix\((?:[^()]|\([^()]*\))*\)/g, 'var(--mrr-test-unsupported-mix)') }
      if (next !== css) { style.textContent = next; changed++ }
    }
    return changed
  }, { markers, invalidateDeclarations: options.invalidateDeclarations !== false, requireAllMarkers: options.requireAllMarkers === true })
}
