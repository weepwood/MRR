<script setup lang="ts">
import type { ElInput } from 'element-plus'
import type { Menu } from '@/types/global'
import { match } from 'pinyin-pro'
import { workspaces } from '@/store/menu-workspaces'
import { resolveRoutePath } from '@/utils'

defineOptions({
  name: 'NavSearchModal',
})

const props = defineProps<{ preview?: boolean }>()

const emit = defineEmits<{ previewSelect: [title: string], closed: [] }>()

const isShow = defineModel<boolean>({
  default: false,
})

const listId = useId()
const router = useRouter()
const settingsStore = useSettingsStore()
const routeStore = useRouteStore()
const menuStore = useMenuStore()

interface SearchItem {
  path: string
  group?: string
  icon?: string
  title?: string | (() => string)
  link?: string
}

const searchInput = ref('')
const searchInputRef = useTemplateRef<InstanceType<typeof ElInput>>('searchInputRef')
const sourceList = ref<SearchItem[]>([])
const activeIndex = ref(0)

const searchResultRef = useTemplateRef('searchResultRef')
const searchResultItemRef = useTemplateRef<HTMLElement[]>('searchResultItemRef')

function getResultTitle(item: SearchItem) {
  return (typeof item.title === 'function' ? item.title() : item.title) ?? '[ 无标题 ]'
}

// 先用首字母定位连续词组，避免 da 只高亮「档」的前两个拼音字母。
function matchLabel(label: string, keyword: string) {
  const text = label.toLowerCase()
  const start = text.indexOf(keyword)
  if (start >= 0) {
    return { start, end: start + keyword.length, score: text === keyword ? 8 : start === 0 ? 7 : 6 }
  }
  if (!/[a-z]/.test(keyword) || keyword.length > 256) { return }
  const initials = match(label, keyword, { continuous: true, precision: 'first', lastPrecision: 'first' })
  const positions = initials ?? match(label, keyword, { continuous: true, precision: 'start', lastPrecision: 'start' })
  if (!positions?.length) { return }
  // 同一档内前缀优先，首字母词组排在单字拼音片段之前。
  const score = (initials ? 4 : 2) + (positions[0] === 0 ? 1 : 0)
  return { start: positions[0], end: positions[positions.length - 1] + 1, score }
}

const aliasesByPath = new Map<string, readonly string[]>([
  ['/archive/embed', ['影视档案袋']],
])
for (const workspace of Object.values(workspaces)) {
  for (const view of workspace.views) {
    if ('searchAliases' in view && Array.isArray(view.searchAliases)) {
      aliasesByPath.set(view.value, view.searchAliases)
    }
  }
}
// 只从当前菜单及其授权投影建立索引，保留合并前各入口的真实目标。
const entries = computed(() => sourceList.value.map((item) => {
  const title = getResultTitle(item)
  const paths = new Set([item.path, ...(menuStore.workspacePaths[item.path] ?? [])])
  const targets = Array.from(paths, (path) => {
    const labels = routeStore.getRouteMatchedByPath(path).flatMap((route) => {
      const name = typeof route.meta?.title === 'function' ? route.meta.title() : route.meta?.title
      return name && name !== title ? [name] : []
    })
    return { path, labels, aliases: aliasesByPath.get(path) ?? [] }
  })
  return { item, title, targets, group: item.group || targets[0].labels.join(' / ') }
}))

const results = computed(() => {
  const keyword = searchInput.value.toLowerCase().replace(/\s+/g, '')
  return entries.value.flatMap(({ item, title, targets, group }) => {
    const base = { item, title, start: -1, end: 0, score: 0, hint: group }
    if (!keyword) { return [base] }
    const hit = matchLabel(title, keyword)
    if (hit) { return [{ ...base, ...hit }] }

    for (const { path, aliases, labels } of targets) {
      const alias = aliases.find(name => matchLabel(name, keyword))
      const label = labels.find(name => matchLabel(name, keyword))
      const hint = alias ? `别名 · ${alias}` : label || (path.toLowerCase().includes(keyword) ? path : '')
      if (hint) { return [{ ...base, item: { ...item, path }, hint, score: alias || label ? 1 : 0 }] }
    }
    return []
  }).sort((a, b) => b.score - a.score)
})

function clearSearch() {
  searchInput.value = ''
  searchInputRef.value?.focus()
}

watch(isShow, (show) => {
  if (!show) {
    return
  }

  searchInput.value = ''
  activeIndex.value = 0
}, { immediate: true })
watch(results, () => {
  activeIndex.value = 0
  void nextTick(handleScroll)
})

watch(() => menuStore.allMenus, initSourceList, { immediate: true })

function initSourceList() {
  sourceList.value = []
  menuStore.allMenus.forEach((item) => {
    getSourceList(item.children, undefined, undefined, item.meta?.title)
  })
}

function hasChildren(item: Menu.recordRaw) {
  let flag = true
  if (item.children?.every(i => i.meta?.menu === false)) {
    flag = false
  }
  return flag
}
function getSourceList(arr: Menu.recordRaw[], basePath?: string, icon?: string, parent?: SearchItem['title']) {
  const group = typeof parent === 'function' ? parent() : parent
  arr.forEach((item) => {
    if (item.meta?.menu !== false) {
      if (item.children && hasChildren(item)) {
        getSourceList(item.children, resolveRoutePath(basePath, item.path), item.meta?.icon ?? icon, item.meta?.title ?? group)
      }
      else {
        sourceList.value.push({
          group,
          path: resolveRoutePath(basePath, item.path),
          icon: item.meta?.icon ?? icon,
          title: item.meta?.title,
          link: item.meta?.link,
        })
      }
    }
  })
}

function handleSearchKeydown(event: Event) {
  if (!(event instanceof KeyboardEvent) || !isShow.value) { return }
  // 输入法需要自行处理候选键。只阻止冒泡，避免 Esc 传给对话框，不取消默认行为。
  if (event.isComposing || event.keyCode === 229) {
    event.stopPropagation()
    return
  }
  if (event.defaultPrevented) { return }
  const count = results.value.length
  if (event.key === 'Enter') {
    event.preventDefault()
    const result = results.value[activeIndex.value]
    if (result && !event.repeat) { pageJump(result.item) }
    return
  }
  if (!count) { return }
  if (event.key === 'ArrowUp' || event.key === 'ArrowDown') {
    activeIndex.value = (activeIndex.value + (event.key === 'ArrowUp' ? -1 : 1) + count) % count
  }
  else if (event.key === 'PageUp' || event.key === 'PageDown') {
    const height = searchResultRef.value?.viewport?.clientHeight ?? 0
    const step = Math.max(1, Math.floor(height / (searchResultItemRef.value?.[0]?.clientHeight || 1)))
    activeIndex.value = Math.max(0, Math.min(count - 1, activeIndex.value + (event.key === 'PageDown' ? step : -step)))
  }
  else { return }
  event.preventDefault()
  handleScroll()
}

function handleScroll() {
  const viewport = searchResultRef.value?.viewport
  const row = searchResultItemRef.value?.find(el => Number(el.dataset.index) === activeIndex.value)
  if (!viewport || !row) { return }
  const bottom = row.offsetTop + row.clientHeight
  if (row.offsetTop < viewport.scrollTop) { viewport.scrollTop = row.offsetTop }
  else if (bottom > viewport.scrollTop + viewport.clientHeight) { viewport.scrollTop = bottom - viewport.clientHeight }
}

function pageJump(item: SearchItem) {
  const { path, link } = item
  if (props.preview) {
    emit('previewSelect', getResultTitle(item))
  }
  else if (link) {
    window.open(link, '_blank', 'noopener')
  }
  else {
    router.push(path)
  }
  isShow.value = false
}
</script>

<template>
  <MrrDialog v-model="isShow" title="导航搜索" appearance="custom" :align-center="false" :border="false" :footer="false" :closable="false" overlay-class="mrr-vscode-overlay mrr-vscode-search-overlay" class="mrr-vscode-glass mrr-vscode-search" @opened="searchInputRef?.focus()" @closed="emit('closed')">
    <template #header>
      <div class="mrr-nav-search-field">
        <FaIcon name="i-lucide:search" class="size-5" />
        <el-input ref="searchInputRef" v-model="searchInput" aria-label="搜索页面" :aria-controls="listId" :aria-activedescendant="results.length ? `${listId}-${activeIndex}` : undefined" aria-autocomplete="list" :placeholder="preview ? '预览搜索，仅演示不跳转' : '搜索页面、拼音或路径'" class="mrr-nav-search-input" @keydown="handleSearchKeydown" />
        <el-button v-if="searchInput && settingsStore.mode === 'pc'" text class="mrr-button-square" aria-label="清空搜索" @click="clearSearch">
          <FaIcon name="i-lucide:circle-x" class="size-4" />
        </el-button>
        <span class="mrr-nav-count" role="status" :aria-label="`${results.length} 个页面`">{{ results.length }}</span>
        <el-button v-if="settingsStore.mode !== 'pc'" text class="mrr-button-square" aria-label="关闭导航搜索" @click="isShow = false">
          <FaIcon name="i-lucide:x" class="size-4" />
        </el-button>
      </div>
    </template>
    <div class="mrr-nav-results">
      <FaScrollArea ref="searchResultRef" class="mrr-nav-scroll">
        <div :id="listId" class="mrr-nav-list" role="listbox" aria-label="页面列表">
          <div v-if="results.length" :key="searchInput" class="mrr-nav-slider" aria-hidden="true" :style="{ transform: `translateY(${activeIndex * 100}%)` }" />
          <div v-for="({ item, title, start, end, hint }, index) in results" :id="`${listId}-${index}`" ref="searchResultItemRef" :key="item.path" :data-index="index" role="option" :aria-selected="index === activeIndex" @click="pageJump(item)" @pointermove="$event.pointerType === 'mouse' && (activeIndex = index)" @mousedown.prevent>
            <a :class="{ 'bg-accent': index === activeIndex }">
              <span class="mrr-nav-icon"><FaIcon :name="item.icon || 'i-lucide:layout-grid'" class="size-4" /></span>
              <span class="mrr-nav-title" :title="title"><template v-if="start >= 0">{{ title.slice(0, start) }}<mark>{{ title.slice(start, end) }}</mark>{{ title.slice(end) }}</template><template v-else>{{ title }}</template></span>
              <span class="mrr-nav-hint" :title="hint">{{ hint }}</span>
              <FaIcon name="i-lucide:corner-down-left" class="mrr-nav-return size-4" />
            </a>
          </div>
        </div>
        <div v-if="!results.length" class="mrr-nav-empty" role="status">
          <FaIcon name="i-lucide:search-x" class="size-6" />
          <strong>{{ searchInput.trim() ? '没有找到你想要的' : '暂无页面' }}</strong>
          <span v-if="searchInput.trim()">试试更短的名称或拼音</span>
        </div>
      </FaScrollArea>
    </div>
  </MrrDialog>
</template>
