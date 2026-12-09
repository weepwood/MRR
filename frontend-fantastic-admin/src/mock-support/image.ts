const palette = ['#2563EB', '#0F766E', '#B45309', '#7C3AED', '#BE123C']

function escapeSvgText(value: string) {
  return value.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
}

export function pageSvg(bah: string, page: number, typeLabel: string) {
  const color = palette[page % palette.length]
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="595" height="842" viewBox="0 0 595 842">`
    + `<rect width="595" height="842" fill="#F8FAFC"/>`
    + `<rect x="40" y="40" width="515" height="762" fill="#FFFFFF" stroke="${color}" stroke-width="4"/>`
    + `<rect x="40" y="40" width="515" height="96" fill="${color}"/>`
    + `<text x="297" y="100" font-size="34" text-anchor="middle" fill="#FFFFFF" font-family="sans-serif">合成影像 · 非真实病案</text>`
    + `<text x="297" y="400" font-size="96" text-anchor="middle" fill="${color}" font-family="sans-serif">P${page}</text>`
    + `<text x="297" y="480" font-size="32" text-anchor="middle" fill="#334155" font-family="sans-serif">${escapeSvgText(typeLabel)}</text>`
    + `<text x="297" y="760" font-size="24" text-anchor="middle" fill="#64748B" font-family="monospace">BAH ${escapeSvgText(bah)}</text>`
    + `</svg>`
  return `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`
}

/** Synthetic geometry samples, not clinical measurements or real patient data. */
export function specialPageSvg(bah: string, page: number, typeLabel: string) {
  const shapes: Record<number, [number, number, string]> = {
    2: [3200, 400, '横向长条心电图'],
    4: [1600, 900, '横向检查报告'],
    5: [600, 3200, '纵向长报告'],
    7: [4800, 400, '超宽心电图'],
  }
  const shape = shapes[page]
  if (!shape) { return pageSvg(bah, page, typeLabel) }
  const [width, height, label] = shape
  const grid = page === 2 || page === 7
  const content = grid
    ? `<defs><pattern id="grid" width="20" height="20" patternUnits="userSpaceOnUse"><path d="M20 0H0V20" fill="none" stroke="#f2c9c9" stroke-width="1"/></pattern></defs><rect x="20" y="80" width="${width - 40}" height="${height - 100}" fill="url(#grid)"/>${
      `<defs><pattern id="wave" width="200" height="400" patternUnits="userSpaceOnUse"><path d="M0 230 h35 l12 -18 12 18 h24 l10 25 12 -115 12 145 15 -55 h68" fill="none" stroke="#963e45" stroke-width="3"/></pattern></defs><rect x="20" y="80" width="${width - 40}" height="${height - 100}" fill="url(#wave)"/>`}`
    : Array.from({ length: Math.floor((height - 150) / 95) }, (_, i) => `<text x="40" y="${120 + i * 95}" font-size="25" fill="#334155">合成报告 · 项目 ${i + 1} · 仅用于布局验证</text><path d="M40 ${145 + i * 95}H${width - 40}" stroke="#d7dce2" stroke-width="2"/>`).join('')
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="${height}" viewBox="0 0 ${width} ${height}"><rect width="100%" height="100%" fill="#fff"/><rect x="3" y="3" width="${width - 6}" height="${height - 6}" fill="none" stroke="#0f766e" stroke-width="6"/><text x="24" y="48" font-size="30" fill="#0f766e">P${page} · ${label} · 合成影像 非真实病案</text>${content}<text x="24" y="${height - 12}" font-size="18" fill="#64748b">BAH ${bah} · ${width} × ${height} · END</text></svg>`
  return `data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}`
}
