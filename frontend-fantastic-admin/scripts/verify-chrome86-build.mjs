import fs from 'node:fs'
import path from 'node:path'
import process from 'node:process'
import { fileURLToPath } from 'node:url'

const projectRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
const distDir = path.resolve(projectRoot, process.argv[2] || 'dist')
const failures = []

function check(condition, message) {
  if (!condition) {
    failures.push(message)
  }
}

function readFiles(directory, extension) {
  if (!fs.existsSync(directory)) {
    return []
  }
  return fs.readdirSync(directory, { withFileTypes: true }).flatMap((entry) => {
    const target = path.join(directory, entry.name)
    if (entry.isDirectory()) {
      return readFiles(target, extension)
    }
    return entry.name.endsWith(extension) ? [target] : []
  })
}

const indexPath = path.join(distDir, 'index.html')
check(fs.existsSync(indexPath), `未找到生产入口：${indexPath}`)

if (fs.existsSync(indexPath)) {
  const html = fs.readFileSync(indexPath, 'utf8')
  const polyfillScript = html.match(/<script type="module"[^>]+src="([^"]*polyfills[^"]*\.js)"/)
  const appScript = html.match(/<script type="module"[^>]+src="([^"]*index-[^"]*\.js)"/)

  check(html.includes('Chrome 86'), '生产入口未声明 Chrome 86 最低版本')
  check(!html.includes('Chrome 109'), '生产入口仍包含 Chrome 109 旧基线')
  check(Boolean(polyfillScript), '生产入口未加载现代浏览器 polyfill')
  check(Boolean(appScript), '生产入口未加载应用主模块')

  if (polyfillScript && appScript) {
    check(
      html.indexOf(polyfillScript[0]) < html.indexOf(appScript[0]),
      'polyfill 必须在应用主模块之前加载',
    )
    check(
      fs.existsSync(path.join(distDir, polyfillScript[1].replace(/^\//, ''))),
      `polyfill 资源不存在：${polyfillScript[1]}`,
    )

    const polyfillPath = path.join(distDir, polyfillScript[1].replace(/^\//, ''))
    if (fs.existsSync(polyfillPath)) {
      const polyfillText = fs.readFileSync(polyfillPath, 'utf8')
      for (const feature of ['findLast', 'hasOwn', 'structuredClone', 'toReversed']) {
        check(
          polyfillText.includes(feature),
          `生产 polyfill 未包含当前代码使用的 ${feature}`,
        )
      }
    }
  }
}

const cssFiles = readFiles(distDir, '.css')
const cssText = cssFiles.map(file => fs.readFileSync(file, 'utf8')).join('\n')

check(cssFiles.length > 0, '生产构建未生成 CSS 资源')
check(
  !/@media\s*\(\s*(?:width|height)\s*(?:<=|>=|<|>)/.test(cssText),
  '生产 CSS 仍包含 Chrome 86 不支持的媒体查询范围语法',
)
check(
  !/(?:^|[;{])inset:/.test(cssText),
  '生产 CSS 仍包含 Chrome 86 不支持的 inset 简写',
)

/*
 * 选择器能力校验。
 *
 * Chrome 86 不支持 Selectors Level 4 的 :is() / :where()（Chrome 88+）与
 * :has()（Chrome 105+），也不支持 :not() 的列表形态（Chrome 88+）。
 * 这些选择器一旦出现，整条规则会被解析器丢弃，且无法通过变量或属性回退补救。
 *
 * 校验分两层：
 * 1. 源码层（阻断）：src/ 下的 CSS 与 <style> 块必须干净。这是本项目可控的部分。
 *    允许的用法是收在明确不适用于 Chrome 86 的单项正向能力检测内（如 `@supports selector(:has(*))`）——该分支在 Chrome 86 上
 *    判定为 false 并被跳过，属于渐进增强。
 * 2. 产物层（分层处理）：构建产物中的 :has() 同样阻断；而 :is() / :where() /
 *    :not() 列表形态主要由工具链生成（Lightning CSS 对逻辑属性的 RTL 降级、
 *    UnoCSS/Tailwind reset、Element Plus 自身样式），不阻断但输出清单，
 *    便于评估是否需要单独收紧 CSS 目标。
 */
function stripCssComments(css) {
  return css.replace(/\/\*[\s\S]*?\*\//g, '')
}

function stripAtSupportsBlocks(css) {
  let result = ''
  let index = 0
  while (index < css.length) {
    const at = css.indexOf('@supports', index)
    if (at === -1) {
      result += css.slice(index)
      break
    }
    result += css.slice(index, at)
    const braceStart = css.indexOf('{', at)
    if (braceStart === -1) {
      break
    }
    let depth = 0
    let cursor = braceStart
    for (; cursor < css.length; cursor++) {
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
    index = cursor + 1
  }
  return result
}

// Only an explicit positive, standalone probe for a known unsupported feature
// proves that the body cannot apply there. Negation, unrelated property
// checks and compound conditions must not hide unsupported selectors.
function maskModernSelectorEnhancements(css) {
  const probe = /^selector\(\s*:(?:has|is|where)\(\s*\*\s*\)\s*\)$/i
  const listProbe = /^selector\(\s*:not\(\s*\*\s*,\s*\*\s*\)\s*\)$/i
  const cornerShapeProbe = /^\(\s*corner-shape\s*:\s*squircle\s*\)$/i
  const blank = value => value.replace(/[^\n]/g, ' ')
  // Scan quoted strings and escapes without treating embedded braces as syntax.
  function skipString(index) {
    const quote = css[index]
    for (let cursor = index + 1; cursor < css.length; cursor++) {
      if (css[cursor] === '\\') { cursor++ }
      else if (css[cursor] === quote) { return cursor }
    }
    return css.length - 1
  }
  function endOfBlock(open) {
    let depth = 1
    for (let cursor = open + 1; cursor < css.length; cursor++) {
      const char = css[cursor]
      if (char === '"' || char === '\'') { cursor = skipString(cursor) }
      else if (char === '\\') { cursor++ }
      else if (char === '{') { depth++ }
      else if (char === '}' && --depth === 0) { return cursor }
    }
    return -1
  }
  let result = ''
  let start = 0
  for (let index = 0; index < css.length; index++) {
    const char = css[index]
    if (char === '"' || char === '\'') { index = skipString(index); continue }
    if (char === '\\') { index++; continue }
    if (!/^@supports\b/i.test(css.slice(index, index + 10))) { continue }
    let open = index + 9
    for (; open < css.length; open++) {
      if (css[open] === '"' || css[open] === '\'') { open = skipString(open) }
      else if (css[open] === '\\') { open++ }
      else if (css[open] === '{') { break }
    }
    if (open === css.length) { break }
    const condition = css.slice(index + 9, open).trim()
    const close = probe.test(condition) || listProbe.test(condition) || cornerShapeProbe.test(condition) ? endOfBlock(open) : -1
    // Preserve line numbers, and inspect the bodies of all other conditions.
    const end = close >= 0 ? close + 1 : open
    result += css.slice(start, index) + blank(css.slice(index, end))
    start = end
    index = end - 1
  }
  return result + css.slice(start)
}

const sourceChecks = [
  [/:has\(/, ':has()', 'Chrome 105+'],
  [/:is\(/, ':is()', 'Chrome 88+'],
  [/:where\(/, ':where()', 'Chrome 88+'],
  [/:not\([^)]*,/, ':not() 列表形态', 'Chrome 88+'],
]

function collectSourceStyleBlocks() {
  const blocks = []
  const walk = (directory) => {
    if (!fs.existsSync(directory)) {
      return
    }
    for (const entry of fs.readdirSync(directory, { withFileTypes: true })) {
      const target = path.join(directory, entry.name)
      if (entry.isDirectory()) {
        walk(target)
        continue
      }
      if (entry.name.endsWith('.css')) {
        blocks.push({ file: target, css: fs.readFileSync(target, 'utf8') })
        continue
      }
      if (!entry.name.endsWith('.vue')) {
        continue
      }
      const text = fs.readFileSync(target, 'utf8')
      for (const match of text.matchAll(/<style[^>]*>([\s\S]*?)<\/style>/g)) {
        blocks.push({ file: target, css: match[1] })
      }
    }
  }
  walk(path.join(projectRoot, 'src'))
  return blocks
}

const sourceBlocks = collectSourceStyleBlocks()
check(sourceBlocks.length > 0, '未扫描到前端样式源码')

for (const block of sourceBlocks) {
  const scannable = maskModernSelectorEnhancements(stripCssComments(block.css))
  for (const [pattern, feature, baseline] of sourceChecks) {
    const matched = scannable.match(pattern)
    if (!matched) {
      continue
    }
    const line = scannable.slice(0, matched.index).split('\n').length
    check(
      false,
      `源码使用了 Chrome 86 不支持的 ${feature}（需要 ${baseline}）：`
      + `${path.relative(projectRoot, block.file)} 附近第 ${line} 行。`
      + '请改为显式类选择器或逗号选择器列表；若确为渐进增强，请使用明确不适用于基线的单项正向能力检测。',
    )
  }
}

const ungatedCss = stripAtSupportsBlocks(stripCssComments(cssText))
const selectorCss = maskModernSelectorEnhancements(stripCssComments(cssText))

/*
 * 区间语法 (width <= 760px) 需要 Chrome 104+，@container 需要 Chrome 105+。
 * 这类写法在 Chrome 86 上不会报错——查询恒不匹配，整块规则静默失效，
 * 曾因此在响应式折叠上埋了 77 处而无人察觉。源码与产物都要拦。
 */
const RANGE_AT_RULE = /@(media|container)([^{]*)\{/g
/* 两种形态：(width <= 760px) 与 (400px <= width)。刻意不写 [^)]*，避免回溯开销。 */
const RANGE_NOTATION = new RegExp(
  String.raw`\(\s*(?:width|height|inline-size|block-size|aspect-ratio)\s*[<>]=?`
  + String.raw`|\(\s*[^()<>=\s]+\s*[<>]=?\s*(?:width|height|inline-size|block-size|aspect-ratio)\s*\)`,
)

function findRangeNotation(css) {
  const hits = []
  for (const atRule of css.matchAll(RANGE_AT_RULE)) {
    const matched = atRule[2].match(RANGE_NOTATION)
    if (matched) {
      hits.push({
        rule: `@${atRule[1]}`,
        text: matched[0].trim(),
        line: css.slice(0, atRule.index).split('\n').length,
      })
    }
  }
  return hits
}

for (const block of sourceBlocks) {
  for (const hit of findRangeNotation(stripCssComments(block.css))) {
    check(
      false,
      `源码的 ${hit.rule} 使用了区间语法「${hit.text}」（需要 Chrome 104+），`
      + `在 Chrome 86 上该查询恒不匹配，整块规则失效：`
      + `${path.relative(projectRoot, block.file)} 第 ${hit.line} 行。`
      + '请改用 (max-width: Npx) / (min-width: Npx)。',
    )
  }
}

/*
 * 产物层：@media 的区间语法必须阻断（这是我们自己的样式，改了就能修好）；
 * @container 的区间语法只提示——@container 本身需要 Chrome 105+，整块在 86 上
 * 无论写法如何都不会生效，且这类内容来自 UnoCSS / Element Plus 等依赖产物。
 */
const productRangeHits = findRangeNotation(ungatedCss)
for (const hit of productRangeHits.filter(item => item.rule === '@media')) {
  check(
    false,
    `生产 CSS 的 @media 使用了区间语法「${hit.text}」，在 Chrome 86 上不生效；`
    + '请检查构建目标的浏览器配置（Lightning CSS targets）是否覆盖了该语法。',
  )
}
const containerRangeHits = productRangeHits.filter(item => item.rule === '@container')
if (containerRangeHits.length > 0) {
  console.log(
    `提示：生产 CSS 中存在 ${containerRangeHits.length} 处 @container 区间语法（如「${containerRangeHits[0].text}」），`
    + '来自依赖产物；@container 本身需要 Chrome 105+，在基线浏览器上整块不生效。',
  )
}

check(
  !/:has\(/.test(selectorCss),
  '生产 CSS 使用了 Chrome 86 不支持的 :has()（需要 Chrome 105+），且未包在 @supports selector() 内',
)

/* 产物中由工具链生成的 Selectors Level 4 用法：不阻断，但保持可见。 */
const toolchainOccurrences = (selectorCss.match(/:is\(|:where\(|:not\([^)]*,/g) || []).length
if (toolchainOccurrences > 0) {
  const affectedChunks = cssFiles
    .filter(file => /:is\(|:where\(|:not\([^)]*,/.test(
      maskModernSelectorEnhancements(stripCssComments(fs.readFileSync(file, 'utf8'))),
    ))
    .map(file => path.relative(distDir, file))
  console.warn(
    `提示：生产 CSS 中存在 ${toolchainOccurrences} 处 Selectors Level 4 用法（:is() / :where() / `
    + `:not() 列表形态），主要来自 Lightning CSS 逻辑属性降级、UnoCSS/Tailwind reset 与 `
    + `Element Plus 自身样式。受影响分块：${affectedChunks.join('、') || '（无）'}`,
  )
}

/*
 * color-mix() 的既有兜底策略是「变量级回退」：自定义属性在
 * browser-compatibility.css 中重新赋值，直接声明在属性上的用法由该兼容层的
 * 同名属性覆盖。该策略对整体背景等已覆盖，但组件内部细节仍存在缺口，
 * 因此这里只统计并输出，不阻断构建，让遗留债务保持可见。
 */
/*
 * color-mix() 的兜底只认两种写法：变量级重设（browser-compatibility.css 的
 * @supports not 块）或把增强值收进 @supports 内。「先写静态值、再写含 var() 的
 * color-mix」不是回退，属已单独检测的「假回退」。
 *
 * 本项统计的是「未包在 @supports 里」的直接声明：其中多数属于已拍板接受降级的
 * 装饰性混色，因此不阻断；但没有 @supports not 回退块的分块需要逐块确认。
 */
const directColorMixCount = (ungatedCss.match(/(^|[;{])(?!\s*--)[\w-]+\s*:[^;{}]*color-mix\(/g) || []).length
if (directColorMixCount > 0) {
  const chunksWithoutFallback = cssFiles
    .filter((file) => {
      const raw = fs.readFileSync(file, 'utf8')
      return /color-mix\(/.test(stripAtSupportsBlocks(raw))
        && !/@supports\s+not\s*\(\s*color\s*:\s*color-mix\(/.test(raw)
    })
    .map(file => path.relative(distDir, file))
  console.warn(
    `提示：生产 CSS 中存在 ${directColorMixCount} 处未包在 @supports 内的 color-mix() 声明，`
    + '在 Chrome 86 上会整条失效。除已确认的装饰性降级外，其余应由变量级重设或 @supports 承载。'
    + `完全没有 @supports not 回退块的分块：${chunksWithoutFallback.join('、') || '（无）'}。`,
  )
}

for (const ruleMatch of cssText.matchAll(/([^{}]+)\{([^{}]*)\}/g)) {
  const selector = ruleMatch[1].trim()
  const declarations = ruleMatch[2]
  for (const declaration of declarations.split(';')) {
    const separatorIndex = declaration.indexOf(':')
    if (separatorIndex < 1) {
      continue
    }
    const property = declaration.slice(0, separatorIndex)
    const dynamicValue = declaration.slice(separatorIndex + 1)
    if (!dynamicValue.includes('dvh')) {
      continue
    }
    const fallbackDeclaration = `${property}:${dynamicValue.replaceAll('dvh', 'vh')}`
    check(
      declarations.includes(fallbackDeclaration),
      `使用 dvh 的规则缺少同属性 vh 回退：${selector.slice(0, 120)}`,
    )
  }
}

const browserNoticeCssPath = path.join(distDir, 'browser_upgrade', 'index.css')
check(fs.existsSync(browserNoticeCssPath), '生产构建缺少浏览器兼容提示样式')
if (fs.existsSync(browserNoticeCssPath)) {
  const noticeCss = fs.readFileSync(browserNoticeCssPath, 'utf8')
  for (const property of ['top: 0', 'right: 0', 'bottom: 0', 'left: 0']) {
    check(noticeCss.includes(property), `浏览器兼容提示缺少 ${property} 回退`)
  }
}

/*
 * 动效时长纪律。
 *
 * tokens.css 已按语义分四档（press 100 / feedback 120 / move 180 / overlay 220）。
 * 历史问题是这些时长只定义在 motion.css，作者在 tokens.css 里找不到，就各自编
 * 140/160/200/220/240ms，全仓出现过 15 种时长。这里统计源码里仍然直接写死时间的
 * transition / animation 声明，保持债务可见；不阻断构建，因为存量收敛需要逐处判断
 * 语义归属，不适合按行号批量替换。
 */
const MOTION_DECLARATION = /(?:^|[;{])\s*(transition(?:-[a-z]+)?|animation(?:-[a-z]+)?)\s*:\s*([^;{}]+)/g
const TIME_VALUE = /(?<![\w.(-])(\d+(?:\.\d+)?|\.\d+)(ms|s)(?![\w-])/g

const bareDurationSites = []
for (const block of sourceBlocks) {
  const text = stripCssComments(block.css)
  for (const match of text.matchAll(MOTION_DECLARATION)) {
    // Align with motion.test.ts: zero/<=1ms are lifecycle signals, not
    // design durations. A token in one transition does not excuse another.
    const literal = match[2].replace(/var\([^()]*(?:\([^()]*\)[^()]*)*\)/g, '')
    const hasDesignDuration = [...literal.matchAll(TIME_VALUE)].some(([, amount, unit]) => Number(amount) * (unit === 's' ? 1000 : 1) > 1)
    if (!hasDesignDuration) {
      continue
    }
    bareDurationSites.push({
      file: path.relative(projectRoot, block.file),
      line: text.slice(0, match.index).split('\n').length,
      property: match[1],
    })
  }
}
if (bareDurationSites.length > 0) {
  const samples = bareDurationSites
    .slice(0, 6)
    .map(site => `${site.file}:${site.line}（${site.property}）`)
    .join('；')
  console.warn(
    `提示：源码中有 ${bareDurationSites.length} 处 transition / animation 直接写死时长，`
    + `未使用 --mrr-motion-*：${samples}`
    + `${bareDurationSites.length > 6 ? ' 等' : ''}。`,
  )
}

/*
 * 「假回退」检测。
 *
 * 同一条规则里先写静态值、再写含 var() 的 color-mix()，看起来像回退，实际不是：
 * 含 var() 的声明不在解析阶段校验，Chrome 86 会在计算值阶段把该属性置为 unset，
 * 前一条静态声明不会回来。真实有效的回退只有两种 —— 变量级重设（browser-compatibility.css
 * 的 @supports not 块）或把增强值收进 @supports 内。
 */
const FAKE_FALLBACK_BLOCKS = /([^{}]+)\{([^{}]*)\}/g

function findFakeFallbacks(css) {
  const hits = []
  for (const blockMatch of css.matchAll(FAKE_FALLBACK_BLOCKS)) {
    const selector = blockMatch[1].trim()
    if (!selector || selector.startsWith('@')) {
      continue
    }
    const valuesByProperty = new Map()
    for (const declaration of blockMatch[2].split(';')) {
      const separator = declaration.indexOf(':')
      if (separator < 1) {
        continue
      }
      const property = declaration.slice(0, separator).trim()
      const value = declaration.slice(separator + 1).trim()
      if (property.startsWith('--')) {
        continue
      }
      const list = valuesByProperty.get(property) ?? []
      list.push({ value, index: blockMatch.index + blockMatch[2].indexOf(declaration) })
      valuesByProperty.set(property, list)
    }
    for (const [property, list] of valuesByProperty) {
      if (list.length < 2) {
        continue
      }
      const last = list.at(-1)
      const earlierStatic = list.slice(0, -1).some(item => !item.value.includes('color-mix(') && item.value !== '')
      if (earlierStatic && last.value.includes('var(') && last.value.includes('color-mix(')) {
        hits.push({
          selector: selector.slice(0, 80),
          property,
          line: css.slice(0, last.index).split('\n').length,
        })
      }
    }
  }
  return hits
}

const fakeFallbackSites = []
for (const block of sourceBlocks) {
  for (const hit of findFakeFallbacks(stripCssComments(block.css))) {
    fakeFallbackSites.push({ ...hit, file: path.relative(projectRoot, block.file) })
  }
}
if (fakeFallbackSites.length > 0) {
  const samples = fakeFallbackSites
    .slice(0, 6)
    .map(site => `${site.file}:${site.line} ${site.property}`)
    .join('；')
  console.warn(
    `提示：源码中有 ${fakeFallbackSites.length} 处「静态值 + 含 var() 的 color-mix()」双声明，`
    + '在 Chrome 86 上前一条静态值不会生效（属性会被置为 unset，不是回退）：'
    + `${samples}${fakeFallbackSites.length > 6 ? ' 等' : ''}。`,
  )
}

if (failures.length) {
  console.error('Chrome 86 生产构建校验失败：')
  failures.forEach(message => console.error(`- ${message}`))
  process.exit(1)
}

console.log(`Chrome 86 生产构建校验通过：${distDir}`)
