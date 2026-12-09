<script setup lang="ts">
import type { Settings } from '#/global'
import { useElementSize } from '@vueuse/core'
import MrrSegmentedTabs from '@/components/MrrSegmentedTabs/index.vue'
import settingsDefault from '@/settings.default'
import { notify } from '@/utils/notification'
import { diffTwoObj } from '@/utils/object'
import { normalizeThemeColor, readableInkOn, themeColorPresets } from '@/utils/theme-color'
import { gr8rPrimary, normalizeThemePalette, themePalettePresets } from '@/utils/theme-palette'

defineOptions({ name: 'AppConfigPanel' })

const props = withDefaults(defineProps<{
  drawer?: boolean
  commandTarget?: HTMLElement
}>(), {
  drawer: false,
})

const settingsStore = useSettingsStore()
const autoSaveState = ref<'idle' | 'saving' | 'saved'>('idle')
const tabsId = useId()
const panelRef = ref<HTMLElement>()
const { width: panelWidth } = useElementSize(panelRef)
const compactRows = computed(() => panelWidth.value > 0 && panelWidth.value < 560)
const iconOnlyGroups = computed(() => props.drawer || (panelWidth.value > 0 && panelWidth.value < 680))

const activeGroup = ref<string | number>('theme')
const groupTab = computed({
  get: () => `${tabsId}-group-${activeGroup.value}`,
  set: (value) => { activeGroup.value = value.slice(`${tabsId}-group-`.length) },
})
const themeTab = computed({
  get: () => `${tabsId}-theme-${settingsStore.settings.app.colorScheme}`,
  set: (value) => { settingsStore.settings.app.colorScheme = value.slice(`${tabsId}-theme-`.length) as typeof settingsStore.settings.app.colorScheme },
})
const titleTab = computed({
  get: () => `${tabsId}-title-${settingsStore.settings.app.pageTitleStyle}`,
  set: (value) => { settingsStore.settings.app.pageTitleStyle = value.slice(`${tabsId}-title-`.length) as typeof settingsStore.settings.app.pageTitleStyle },
})
const themeOptions = [
  { icon: 'i-lucide:sun', label: '明亮', value: 'light' },
  { icon: 'i-lucide:moon', label: '暗黑', value: 'dark' },
  { icon: 'i-lucide:sun-moon', label: '跟随系统', value: '' },
]
const titleOptions = [{ label: '页面同级', value: 'plain' }, { label: '卡片', value: 'card' }]
const importInput = ref<HTMLInputElement>()
let autoSaveTimer: ReturnType<typeof setTimeout> | undefined

const appearanceGroups = [
  { key: 'theme', label: '主题与页面样式', icon: 'i-lucide:paintbrush' },
  { key: 'navigation', label: '导航与顶栏', icon: 'i-lucide:menu' },
  { key: 'workspace', label: '工作区组件', icon: 'i-lucide:layout-dashboard' },
  { key: 'other', label: '主页、版权与其他', icon: 'i-lucide:house' },
]

/** 当前主色，统一规范化后与预设比对，避免大小写或 `#RGB` 写法导致选中态丢失。 */
const activeThemeColor = computed(() => normalizeThemeColor(settingsStore.settings.app.themeColor))
const activeThemePalette = computed(() => normalizeThemePalette(settingsStore.settings.app.themePalette))
const gr8rAccent = computed(() => gr8rPrimary(settingsStore.currentColorScheme ?? 'light'))

/** 预设色块的墨色随底色深浅自动切换，自定义成亮黄/近白时对勾仍可见。 */
function swatchInk(color: string): string {
  return readableInkOn(color)
}

const navigationModes = [
  { value: 'side', label: '双层侧栏' },
  { value: 'head', label: '顶部导航' },
  { value: 'single', label: '单侧栏' },
] as const

const radiusShapes = [
  { value: 'round', label: '标准圆弧' },
  { value: 'squircle', label: 'G2 连续曲线' },
] as const

/** 超椭圆圆角依赖 CSS corner-shape（Chrome/Edge 139+），不支持时保留圆弧。 */
const supportsCornerShape = typeof CSS !== 'undefined'
  && typeof CSS.supports === 'function'
  && CSS.supports('corner-shape', 'squircle')

const appRadius = computed<number>({
  get() {
    return settingsStore.settings.app.radius
  },
  set(value) {
    settingsStore.settings.app.radius = value
  },
})

/** 旧版本地配置可能没有该字段，统一按标准圆弧处理。 */
const radiusShape = computed<'round' | 'squircle'>(() => settingsStore.settings.app.radiusShape === 'squircle' ? 'squircle' : 'round')

watch(() => settingsStore.settings, () => {
  autoSaveState.value = 'saving'
  if (autoSaveTimer) {
    clearTimeout(autoSaveTimer)
  }
  autoSaveTimer = setTimeout(() => {
    settingsStore.saveAppSettings()
    autoSaveState.value = 'saved'
  }, 350)
}, { deep: true })

const autoSaveLabel = computed(() => {
  if (autoSaveState.value === 'saving') {
    return '正在自动保存…'
  }
  switch (settingsStore.uiSettingsSyncState) {
    case 'failed':
      return '已保存到本机，同步全站失败'
    case 'local-only':
      return '已保存到本机（当前账号无全站同步权限）'
    case 'synced':
      return '已自动保存并同步到全站'
    default:
      return autoSaveState.value === 'saved' ? '已自动保存' : '修改后自动保存'
  }
})

/** 生效范围说明：与自动保存标签一起，避免向无权限的账号承诺「同步到全站」。 */
const syncScopeDescription = computed(() => {
  switch (settingsStore.uiSettingsSyncState) {
    case 'local-only':
      return '这些选项保存在本机浏览器。当前账号缺少系统管理权限，修改不会同步到全站。'
    case 'failed':
      return '这些选项已保存在本机浏览器，但写入系统数据库失败，尚未同步到全站。'
    case 'synced':
      return '这些选项已同步到系统数据库，作为全站默认外观。'
    default:
      return '外观修改先保存在本机；全站同步取决于账号权限及服务器返回结果。'
  }
})

function openGroup(group: string) {
  activeGroup.value = group
}

defineExpose({ openGroup })

onBeforeUnmount(() => {
  if (autoSaveTimer) {
    clearTimeout(autoSaveTimer)
  }
})

function handleExport() {
  const data = JSON.stringify(diffTwoObj(settingsDefault, settingsStore.settings), null, 2)
  const url = URL.createObjectURL(new Blob([data], { type: 'application/json' }))
  const link = document.createElement('a')
  link.href = url
  link.download = `mrr-interface-config-${new Date().toISOString().slice(0, 10)}.json`
  link.click()
  URL.revokeObjectURL(url)
  notify.success('界面外观配置已导出')
}

function triggerImport() {
  importInput.value?.click()
}

async function handleImport(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) {
    return
  }

  try {
    const data: unknown = JSON.parse(await file.text())
    if (!data || typeof data !== 'object' || Array.isArray(data)) {
      throw new TypeError('配置文件必须是 JSON 对象')
    }
    settingsStore.updateSettings(data as Settings.all)
    notify.success('界面外观配置已导入')
  }
  catch {
    notify.error('导入失败，请选择有效的配置 JSON 文件')
  }
  finally {
    input.value = ''
  }
}

function handleReset() {
  settingsStore.resetAppSettings()
  notify.success('已恢复默认应用配置')
}
</script>

<template>
  <div ref="panelRef" class="app-config-panel" :class="{ 'app-config-panel--drawer': props.drawer, 'app-config-panel--compact': compactRows }">
    <Teleport :to="props.commandTarget || 'body'" :disabled="!props.commandTarget">
      <div class="config-summary" :class="{ 'config-summary--embedded': !!props.commandTarget, 'config-summary--warning': settingsStore.uiSettingsSyncState === 'failed' }">
        <div v-if="props.drawer || settingsStore.uiSettingsSyncState === 'failed'" class="config-save-feedback" role="status">
          <strong class="autosave-state">
            <FaIcon :name="settingsStore.uiSettingsSyncState === 'failed' ? 'i-lucide:triangle-alert' : 'i-lucide:save'" aria-hidden="true" />
            {{ autoSaveLabel }}
          </strong>
          <p>{{ syncScopeDescription }}</p>
        </div>
        <div class="config-summary-actions">
          <el-button @click="handleReset">
            <FaIcon name="i-lucide:rotate-cw" />
            恢复默认
          </el-button>
          <el-button @click="handleExport">
            <FaIcon name="i-lucide:download" />
            导出配置
          </el-button>
          <el-button @click="triggerImport">
            <FaIcon name="i-lucide:upload" />
            导入配置
          </el-button>
        </div>
      </div>
    </Teleport>
    <input ref="importInput" class="import-input" type="file" accept="application/json,.json" @change="handleImport">

    <MrrSegmentedTabs v-model="groupTab" label="外观设置分类" class="appearance-tabs" :class="{ 'appearance-tabs--icons': iconOnlyGroups }">
      <el-tab-pane :name="`${tabsId}-group-theme`" lazy>
        <template #label>
          <span data-settings-search-target="theme" class="appearance-tab-label" :title="appearanceGroups[0].label">
            <FaIcon :name="appearanceGroups[0].icon" class="appearance-tab-icon" aria-hidden="true" />
            <span class="appearance-tab-text">{{ appearanceGroups[0].label }}</span>
          </span>
        </template>
        <div v-if="activeGroup === 'theme'" class="appearance-tab-content">
          <div class="config-section">
            <div class="setting-item setting-item--stack">
              <div class="label-copy">
                <strong>整体配色方案</strong>
                <small>选择整套页面、侧栏、卡片和状态色；暖色扁平风格还会一并调整控件高度、圆角与描边层次。不改变布局结构与业务功能。</small>
              </div>
              <div class="theme-palette-options" role="group" aria-label="整体配色方案">
                <button
                  v-for="palette in themePalettePresets"
                  :key="palette.id"
                  type="button"
                  class="theme-palette-option"
                  :aria-pressed="activeThemePalette === palette.id"
                  @click="settingsStore.settings.app.themePalette = palette.id"
                >
                  <span
                    class="theme-palette-preview"
                    aria-hidden="true"
                    :style="{ backgroundColor: palette.preview.canvas, borderColor: palette.preview.line }"
                  >
                    <span class="theme-palette-preview__sidebar" :style="{ backgroundColor: palette.preview.sidebar, borderColor: palette.preview.line }">
                      <span :style="{ backgroundColor: palette.preview.ink, opacity: 0.5 }" />
                      <span :style="{ backgroundColor: palette.preview.ink, opacity: 0.25 }" />
                      <span :style="{ backgroundColor: palette.preview.accent, opacity: 0.75 }" />
                    </span>
                    <span class="theme-palette-preview__panel" :style="{ backgroundColor: palette.preview.surface, borderColor: palette.preview.line }">
                      <span class="theme-palette-preview__heading" :style="{ backgroundColor: palette.preview.ink }" />
                      <span class="theme-palette-preview__line" :style="{ backgroundColor: palette.preview.ink, opacity: 0.2 }" />
                      <span class="theme-palette-preview__line theme-palette-preview__line--short" :style="{ backgroundColor: palette.preview.ink, opacity: 0.2 }" />
                      <span class="theme-palette-preview__action" :style="{ backgroundColor: palette.preview.accent }" />
                    </span>
                  </span>
                  <span class="theme-palette-option__name">
                    <strong>{{ palette.name }}</strong>
                    <FaIcon v-if="activeThemePalette === palette.id" name="i-lucide:check-circle-2" aria-hidden="true" />
                  </span>
                  <small>{{ palette.description }}</small>
                </button>
              </div>
              <!-- 主题不只换色：把同时变化的结构项说清楚，避免用户以为是页面「变紧/变松」出了问题。 -->
              <p v-if="activeThemePalette === 'gr8r'" class="theme-palette-note">
                当前主题同时调整：控件高度 30px、表格行高 40px、卡片改为 1px 描边且去投影、圆角上限 10px。
              </p>
            </div>
            <div class="setting-item setting-item--stack">
              <div class="label-copy">
                <strong>颜色主题</strong>
                <small>可固定明亮、暗黑模式，或跟随操作系统。</small>
              </div>
              <MrrSegmentedTabs v-model="themeTab" label="颜色主题" class="theme-tabs">
                <el-tab-pane v-for="option in themeOptions" :key="option.value" :name="`${tabsId}-theme-${option.value}`">
                  <template #label>
                    <span class="mrr-segmented-label">
                      <FaIcon :name="option.icon" aria-hidden="true" />
                      {{ option.label }}
                    </span>
                  </template>
                </el-tab-pane>
              </MrrSegmentedTabs>
            </div>

            <div class="setting-item">
              <div class="label-copy">
                <strong>主题主色</strong>
                <small>{{ activeThemePalette === 'gr8r' ? '暖色扁平风格使用固定配套主色，随明暗模式自动调整；切回 MRR 经典可自由选色。' : '菜单、主要按钮和选中状态会同步使用此颜色。' }}</small>
              </div>
              <div v-if="activeThemePalette === 'mrr'" class="theme-colors" role="group" aria-label="主题主色">
                <button
                  v-for="preset in themeColorPresets"
                  :key="preset.color"
                  type="button"
                  class="theme-swatch"
                  :style="{ '--swatch-color': preset.color, '--swatch-ink': swatchInk(preset.color) }"
                  :title="preset.label"
                  :aria-label="preset.label"
                  :aria-pressed="activeThemeColor === preset.color"
                  @click="settingsStore.settings.app.themeColor = preset.color"
                >
                  <FaIcon v-if="activeThemeColor === preset.color" name="i-lucide:check" aria-hidden="true" />
                </button>
                <div class="custom-color">
                  <el-color-picker
                    v-model="settingsStore.settings.app.themeColor"
                    color-format="hex"
                    aria-label="自定义主题主色"
                  />
                  <span>自定义</span>
                </div>
              </div>
              <div v-else class="theme-palette-accent" aria-label="暖色扁平风格当前主色">
                <span class="theme-palette-accent__swatch" :style="{ backgroundColor: gr8rAccent }" aria-hidden="true" />
                <span class="theme-palette-accent__copy">
                  <strong>{{ gr8rAccent }}</strong>
                  <small>原 MRR 主色设置已保留</small>
                </span>
                <el-button size="small" text class="theme-palette-accent__reset mrr-button-secondary" :auto-insert-space="false" @click="settingsStore.settings.app.themePalette = 'mrr'">
                  自定义主色
                </el-button>
              </div>
            </div>

            <div class="setting-item">
              <div class="label-copy">
                <strong>圆角系数</strong>
                <small>{{ activeThemePalette === 'gr8r' ? '统一调整页面卡片与面板的圆角程度；暖色扁平风格会把上限收敛到 10px。' : '统一调整页面卡片与面板的圆角程度。' }}</small>
              </div>
              <div class="radius-control">
                <el-slider v-model="appRadius" aria-label="圆角系数" :min="0" :max="1" :step="0.25" class="slider-field mrr-compact-slider" />
                <span class="radius-value">{{ settingsStore.settings.app.radius }}</span>
              </div>
            </div>

            <div class="setting-item setting-item--stack">
              <div class="label-copy">
                <strong>圆角曲线</strong>
                <small>G2 连续曲线的曲率平滑过渡，观感接近 iOS 图标；标准圆弧为等半径圆角。差异随圆角系数增大而更明显。开关、滑块与圆形图标不属于圆角矩形，两种模式下都保持标准圆弧。</small>
              </div>
              <div class="corner-options" role="group" aria-label="圆角曲线">
                <button
                  v-for="shape in radiusShapes"
                  :key="shape.value"
                  type="button"
                  class="corner-option"
                  :aria-pressed="radiusShape === shape.value"
                  @click="settingsStore.settings.app.radiusShape = shape.value"
                >
                  <span class="corner-preview" :class="`corner-preview--${shape.value}`" aria-hidden="true" />
                  {{ shape.label }}
                </button>
              </div>
              <p v-if="!supportsCornerShape" class="corner-hint">
                <FaIcon name="i-lucide:info" aria-hidden="true" />
                当前浏览器未实现 CSS corner-shape，本机仍按标准圆弧绘制；设置会保存并对支持的浏览器生效。
              </p>
            </div>

            <div class="setting-item setting-item--stack">
              <div class="label-copy">
                <strong>页面标题风格</strong>
                <small>页面同级更简洁，卡片风格层次更突出。</small>
              </div>
              <MrrSegmentedTabs v-model="titleTab" label="页面标题风格" class="title-style-tabs">
                <el-tab-pane v-for="option in titleOptions" :key="option.value" :name="`${tabsId}-title-${option.value}`" :label="option.label" />
              </MrrSegmentedTabs>
            </div>

            <div class="setting-item">
              <div class="label-copy">
                <strong>动态效果</strong>
                <small>默认启用界面过渡和动效。关闭后会停用动态效果，仅保存在当前浏览器。</small>
              </div>
              <el-switch v-model="settingsStore.settings.app.enableMotion" aria-label="动态效果" />
            </div>
          </div>
        </div>
      </el-tab-pane>

      <el-tab-pane :name="`${tabsId}-group-navigation`" lazy>
        <template #label>
          <span data-settings-search-target="navigation" class="appearance-tab-label" :title="appearanceGroups[1].label">
            <FaIcon :name="appearanceGroups[1].icon" class="appearance-tab-icon" aria-hidden="true" />
            <span class="appearance-tab-text">{{ appearanceGroups[1].label }}</span>
          </span>
        </template>
        <div v-if="activeGroup === 'navigation'" class="appearance-tab-content">
          <div class="config-section">
            <div v-if="settingsStore.mode === 'pc'" class="setting-item setting-item--stack">
              <div class="label-copy">
                <strong>导航栏模式</strong>
                <small>选择适合当前工作区的菜单布局。</small>
              </div>
              <div class="menu-mode" role="group" aria-label="导航栏模式">
                <button
                  v-for="item in navigationModes"
                  :key="item.value"
                  type="button"
                  class="mode-option"
                  :aria-pressed="settingsStore.settings.menu.mode === item.value"
                  @click="settingsStore.settings.menu.mode = item.value"
                >
                  <span class="mode" :class="`mode-${item.value}`" aria-hidden="true">
                    <span class="mode-container" />
                  </span>
                  {{ item.label }}
                </button>
              </div>
            </div>

            <div class="setting-item">
              <div class="label-copy">
                <strong>主导航点击模式</strong>
                <small>智能选择会根据可访问菜单数量自动判断。</small>
              </div>
              <div class="button-options">
                <el-button
                  v-for="(item, index) in [
                    { label: '切换', value: 'switch' },
                    { label: '跳转', value: 'jump' },
                    { label: '智能选择', value: 'smart' },
                  ]"
                  :key="index"
                  :type="settingsStore.settings.menu.mainMenuClickMode === item.value ? 'primary' : 'default'"
                  :auto-insert-space="false"
                  :aria-pressed="settingsStore.settings.menu.mainMenuClickMode === item.value"
                  size="small"
                  @click="settingsStore.settings.menu.mainMenuClickMode = (item.value as any)"
                >
                  {{ item.label }}
                </el-button>
              </div>
            </div>

            <div class="setting-item">
              <div class="label-copy">
                <strong>次导航只展开一项</strong>
                <small>展开新菜单时自动收起其他菜单。</small>
              </div>
              <el-switch v-model="settingsStore.settings.menu.subMenuUniqueOpened" aria-label="次导航只展开一项" />
            </div>

            <div class="setting-item">
              <div class="label-copy">
                <strong>默认折叠次导航</strong>
                <small>进入系统时以紧凑状态显示次导航。</small>
              </div>
              <el-switch v-model="settingsStore.settings.menu.subMenuCollapse" aria-label="默认折叠次导航" />
            </div>

            <div v-if="settingsStore.mode === 'pc'" class="setting-item">
              <div class="label-copy">
                <strong>显示折叠按钮</strong>
                <small>允许用户手动展开或折叠次导航。</small>
              </div>
              <el-switch v-model="settingsStore.settings.menu.enableSubMenuCollapseButton" aria-label="显示折叠按钮" />
            </div>

            <div class="setting-item">
              <div class="label-copy">
                <strong>导航快捷键</strong>
                <small>单栏导航模式下不可用。</small>
              </div>
              <el-switch v-model="settingsStore.settings.menu.enableHotkeys" :disabled="['single'].includes(settingsStore.settings.menu.mode)" aria-label="导航快捷键" />
            </div>

            <div class="setting-item">
              <div class="label-copy">
                <strong>顶栏定位</strong>
                <small>控制滚动页面时顶栏的显示方式。</small>
              </div>
              <div class="button-options">
                <el-button
                  v-for="(item, index) in [
                    { label: '静止', value: 'static' },
                    { label: '固定', value: 'fixed' },
                    { label: '粘性', value: 'sticky' },
                  ]"
                  :key="index"
                  :type="settingsStore.settings.topbar.mode === item.value ? 'primary' : 'default'"
                  :auto-insert-space="false"
                  :aria-pressed="settingsStore.settings.topbar.mode === item.value"
                  size="small"
                  @click="settingsStore.settings.topbar.mode = (item.value as any)"
                >
                  {{ item.label }}
                </el-button>
              </div>
            </div>
          </div>
        </div>
      </el-tab-pane>

      <el-tab-pane :name="`${tabsId}-group-workspace`" lazy>
        <template #label>
          <span data-settings-search-target="workspace" class="appearance-tab-label" :title="appearanceGroups[2].label">
            <FaIcon :name="appearanceGroups[2].icon" class="appearance-tab-icon" aria-hidden="true" />
            <span class="appearance-tab-text">{{ appearanceGroups[2].label }}</span>
          </span>
        </template>
        <div v-if="activeGroup === 'workspace'" class="appearance-tab-content">
          <div class="config-section">
            <div class="subsection-heading group-heading">
              <strong>标签栏</strong>
              <p>管理已打开页面及其快捷操作。</p>
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>启用标签栏</strong>
              </div>
              <el-switch v-model="settingsStore.settings.tabbar.enable" aria-label="启用标签栏" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>显示页面图标</strong>
              </div>
              <el-switch v-model="settingsStore.settings.tabbar.enableIcon" :disabled="!settingsStore.settings.tabbar.enable" aria-label="显示页面图标" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>标签栏快捷键</strong>
              </div>
              <el-switch v-model="settingsStore.settings.tabbar.enableHotkeys" :disabled="!settingsStore.settings.tabbar.enable" aria-label="标签栏快捷键" />
            </div>
          </div>

          <div class="config-section">
            <div class="subsection-heading group-heading">
              <strong>工具栏</strong>
              <p>控制页面顶部常用工具的显示。</p>
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>启用工具栏</strong>
              </div>
              <el-switch v-model="settingsStore.settings.toolbar.enable" aria-label="启用工具栏" />
            </div>
            <div v-if="settingsStore.mode === 'pc'" class="setting-item">
              <div class="label-copy">
                <strong>面包屑导航</strong>
              </div>
              <el-switch v-model="settingsStore.settings.toolbar.breadcrumb" :disabled="!settingsStore.settings.toolbar.enable" aria-label="面包屑导航" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>导航搜索</strong>
              </div>
              <el-switch v-model="settingsStore.settings.toolbar.navSearch" :disabled="!settingsStore.settings.toolbar.enable" aria-label="导航搜索" />
            </div>
            <div v-if="settingsStore.mode === 'pc'" class="setting-item">
              <div class="label-copy">
                <strong>全屏入口</strong>
              </div>
              <el-switch v-model="settingsStore.settings.toolbar.fullscreen" :disabled="!settingsStore.settings.toolbar.enable" aria-label="全屏入口" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>页面刷新入口</strong>
              </div>
              <el-switch v-model="settingsStore.settings.toolbar.pageReload" :disabled="!settingsStore.settings.toolbar.enable" aria-label="页面刷新入口" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>主题切换入口</strong>
              </div>
              <el-switch v-model="settingsStore.settings.toolbar.colorScheme" :disabled="!settingsStore.settings.toolbar.enable" aria-label="主题切换入口" />
            </div>
          </div>

          <div class="config-section">
            <div class="subsection-heading group-heading">
              <strong>快捷键</strong>
              <p>控制主页和导航搜索的键盘操作。</p>
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>主页快捷键</strong>
              </div>
              <el-switch v-model="settingsStore.settings.mainPage.enableHotkeys" :disabled="!settingsStore.settings.toolbar.enable" aria-label="主页快捷键" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>导航搜索快捷键</strong>
              </div>
              <el-switch v-model="settingsStore.settings.navSearch.enableHotkeys" :disabled="!settingsStore.settings.toolbar.navSearch" aria-label="导航搜索快捷键" />
            </div>
          </div>
        </div>
      </el-tab-pane>

      <el-tab-pane :name="`${tabsId}-group-other`" lazy>
        <template #label>
          <span data-settings-search-target="other" class="appearance-tab-label" :title="appearanceGroups[3].label">
            <FaIcon :name="appearanceGroups[3].icon" class="appearance-tab-icon" aria-hidden="true" />
            <span class="appearance-tab-text">{{ appearanceGroups[3].label }}</span>
          </span>
        </template>
        <div v-if="activeGroup === 'other'" class="appearance-tab-content">
          <div class="config-section">
            <div class="subsection-heading group-heading">
              <strong>主页</strong>
              <p>控制登录后的默认入口与名称。</p>
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>启用主页</strong>
              </div>
              <el-switch v-model="settingsStore.settings.home.enable" aria-label="启用主页" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>主页名称</strong>
              </div>
              <el-input v-model="settingsStore.settings.home.title" class="appearance-field" aria-label="主页名称" />
            </div>
          </div>

          <div class="config-section">
            <div class="subsection-heading group-heading">
              <strong>底部版权</strong>
              <p>设置页脚展示的版权与备案信息。</p>
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>启用底部版权</strong>
              </div>
              <el-switch v-model="settingsStore.settings.copyright.enable" aria-label="启用底部版权" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>日期</strong>
              </div>
              <el-input v-model="settingsStore.settings.copyright.dates" :disabled="!settingsStore.settings.copyright.enable" class="appearance-field" aria-label="日期" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>公司</strong>
              </div>
              <el-input v-model="settingsStore.settings.copyright.company" :disabled="!settingsStore.settings.copyright.enable" class="appearance-field" aria-label="公司" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>网址</strong>
              </div>
              <el-input v-model="settingsStore.settings.copyright.website" :disabled="!settingsStore.settings.copyright.enable" class="appearance-field" aria-label="网址" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>备案号</strong>
              </div>
              <el-input v-model="settingsStore.settings.copyright.beian" :disabled="!settingsStore.settings.copyright.enable" class="appearance-field" aria-label="备案号" />
            </div>
          </div>

          <div class="config-section">
            <div class="subsection-heading group-heading">
              <strong>其他功能</strong>
              <p>权限、载入反馈和辅助显示选项。</p>
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>启用权限控制</strong>
              </div>
              <el-switch v-model="settingsStore.settings.app.enablePermission" aria-label="启用权限控制" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>显示载入进度条</strong>
              </div>
              <el-switch v-model="settingsStore.settings.app.enableProgress" aria-label="显示载入进度条" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>色弱模式</strong>
              </div>
              <el-switch v-model="settingsStore.settings.app.enableColorAmblyopiaMode" aria-label="色弱模式" />
            </div>
            <div class="setting-item">
              <div class="label-copy">
                <strong>动态页面标题</strong>
              </div>
              <el-switch v-model="settingsStore.settings.app.enableDynamicTitle" aria-label="动态页面标题" />
            </div>
          </div>
        </div>
      </el-tab-pane>
    </MrrSegmentedTabs>
  </div>
</template>

<style scoped>
.app-config-panel {
  width: 100%;
  min-width: 0;
}

.app-config-panel--drawer .config-summary {
  flex-direction: column;
  align-items: stretch;
}

.app-config-panel--drawer .config-summary-actions {
  flex-wrap: wrap;
  justify-content: flex-start;
}

.app-config-panel--drawer .config-save-feedback {
  flex-basis: auto;
}

.config-summary {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: flex-end;
  padding: var(--mrr-space-3) var(--mrr-space-4);
  margin-bottom: var(--mrr-space-4);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
}

.config-summary.config-summary--embedded {
  width: 100%;
  min-width: 0;
  padding: 0;
  margin: 0;
  background: transparent;
  border: 0;
  border-radius: 0;
}

.config-save-feedback {
  flex: 1 1 240px;
  min-width: 0;
}

.config-save-feedback p {
  margin: var(--mrr-space-1) 0 0;
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.autosave-state {
  display: inline-flex;
  gap: var(--mrr-space-2);
  align-items: center;
  font-size: var(--mrr-font-size-sm);
  font-weight: 650;
}

.config-summary--warning .autosave-state { color: var(--mrr-destructive); }

.config-summary-actions {
  display: flex;
  flex: 0 1 auto;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: flex-end;
  max-width: 100%;
}

.config-summary-actions :deep(.el-button) {
  gap: var(--mrr-space-2);
  margin-left: 0;
}

.import-input { display: none; }

.appearance-tabs > :deep(.el-tabs__header),
.appearance-tabs > :deep(.el-tabs__header .el-tabs__nav-wrap),
.appearance-tabs > :deep(.el-tabs__header .el-tabs__nav-scroll),
.appearance-tabs > :deep(.el-tabs__header .el-tabs__nav) {
  width: 100%;
}

.appearance-tabs > :deep(.el-tabs__header .el-tabs__nav) {
  --mrr-segmented-item-padding: 0px;
  --mrr-segmented-item-flex: 1 1 0;
  --mrr-segmented-border-width: 1px;

  border: var(--mrr-segmented-border-width) solid var(--mrr-border);
}

.appearance-tabs--icons .appearance-tab-text {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  overflow: hidden;
  white-space: nowrap;
  clip-path: inset(50%);
}

.appearance-tabs--icons .appearance-tab-label { width: 100%; }
.appearance-tabs--icons .appearance-tab-label :deep(.appearance-tab-icon) { width: 18px; height: 18px; font-size: 18px; }

.appearance-tab-label {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: center;
  font-size: var(--mrr-font-size-sm);
  line-height: 1.35;
}

.appearance-tab-label :deep(.appearance-tab-icon) { flex-shrink: 0; }
.appearance-tabs > :deep(.el-tabs__content) { padding-top: var(--mrr-space-4); }

.config-section {
  overflow: hidden;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
}

.setting-item {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3) var(--mrr-space-5);
  align-items: center;
  justify-content: space-between;
  min-height: 64px;
  padding: var(--mrr-space-3) var(--settings-group-inset, var(--mrr-space-4));
}

.setting-item + .setting-item {
  border-top: 1px solid var(--mrr-border);
}

.setting-item--stack {
  align-items: flex-start;
}

.label-copy {
  flex: 1 1 180px;
  min-width: 0;
  max-width: 420px;
}

.label-copy strong,
.label-copy small {
  display: block;
}

.label-copy strong {
  font-size: var(--mrr-font-size-sm);
  color: var(--el-text-color-primary);
}

.label-copy small {
  margin-top: 4px;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
  color: var(--mrr-muted-foreground);
}

.theme-tabs {
  width: min(280px, 100%);
}

/* 配色预览始终显示方案自身的真实色值，而非当前主题的颜色。 */
.theme-palette-options {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--mrr-space-3);
  width: 100%;
}

.theme-palette-option {
  display: grid;
  gap: var(--mrr-space-2);
  min-width: 0;
  padding: 12px;
  text-align: start;
  cursor: pointer;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
  transition: border-color var(--mrr-motion-feedback) var(--mrr-ease-out), box-shadow var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.theme-palette-option[aria-pressed="true"] {
  border-color: var(--mrr-primary);
  box-shadow: inset 0 0 0 1px var(--mrr-primary);
}

.theme-palette-option:focus-visible,
.theme-palette-accent__reset:focus-visible {
  outline: 2px solid var(--mrr-navigation-active-foreground, var(--mrr-primary));
  outline-offset: 2px;
}

@media (hover: hover) {
  .theme-palette-option:not([aria-pressed="true"]):hover {
    border-color: var(--mrr-control-border-hover);
  }
}

.theme-palette-preview {
  display: flex;
  gap: 8px;
  width: 100%;
  height: 84px;
  padding: 8px;
  overflow: hidden;
  border: 1px solid;
  border-radius: var(--mrr-radius-md);
}

.theme-palette-preview__sidebar {
  display: grid;
  flex: 0 0 24%;
  gap: var(--mrr-space-2);
  align-content: start;
  padding: var(--mrr-space-2);
  border-right: 1px solid;
  border-radius: 4px;
}

.theme-palette-preview__sidebar > span {
  display: block;
  width: 100%;
  height: 5px;
  border-radius: 2px;
}

.theme-palette-preview__panel {
  display: grid;
  flex: 1;
  gap: var(--mrr-space-2);
  align-content: start;
  min-width: 0;
  padding: var(--mrr-space-2);
  border: 1px solid;
  border-radius: 4px;
}

.theme-palette-preview__heading {
  width: 66%;
  height: 7px;
  border-radius: 2px;
}

.theme-palette-preview__line {
  width: 92%;
  height: 5px;
  border-radius: 2px;
}

.theme-palette-preview__line--short {
  width: 70%;
}

.theme-palette-preview__action {
  width: 39%;
  height: 9px;
  border-radius: 3px;
}

.theme-palette-option__name {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: space-between;
  font-size: var(--mrr-font-size-sm);
  color: var(--mrr-foreground);
}

.theme-palette-option__name :deep(svg) {
  color: var(--mrr-primary);
}

.theme-palette-option > small {
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
  color: var(--mrr-muted-foreground);
}

/* 主题附带的结构变化说明：弱化处理，不与选项卡片争夺注意力。 */
.theme-palette-note {
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.6;
  color: var(--mrr-muted-foreground);
}

.theme-palette-accent {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
}

.theme-palette-accent__swatch {
  display: block;
  flex: 0 0 32px;
  height: 32px;
  border: 2px solid var(--mrr-card);
  border-radius: 50%;
  box-shadow: 0 0 0 1px var(--mrr-border);
}

.theme-palette-accent__copy {
  display: grid;
  gap: 2px;
  font-size: var(--mrr-font-size-xs);
}

.theme-palette-accent__copy small {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.theme-palette-accent__reset.el-button {
  margin-inline-start: auto;
  color: var(--mrr-navigation-active-foreground);
}

.title-style-tabs {
  width: min(360px, 55%);
}

.radius-control {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  width: min(360px, 100%);
}

.slider-field { flex: 1; min-width: 0; }
.radius-value { min-width: 4ch; font-size: var(--mrr-font-size-xs); font-variant-numeric: tabular-nums; text-align: right; }

.corner-options {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--mrr-space-2);
  width: min(320px, 100%);
}

.corner-option {
  display: grid;
  gap: var(--mrr-space-1);
  place-items: center;
  min-width: 0;
  padding: var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  white-space: nowrap;
  cursor: pointer;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
  transition: border-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.corner-option:hover,
.corner-option[aria-pressed="true"] { border-color: var(--mrr-primary); }
.corner-option[aria-pressed="true"] { color: var(--mrr-navigation-active-foreground, var(--mrr-primary)); }
.corner-option:focus-visible { outline: 2px solid var(--mrr-navigation-active-foreground, var(--mrr-primary)); outline-offset: 2px; }

/*
 * 预览块沿用实际圆角基准，切换曲线时能直接看出差别。
 * 尺寸刻意放大到 56px / 20px 半径：曲线差异只在「半径 / 尺寸」比例较大时
 * 才可感知（12px 半径的大卡片上两者相差不到 1.5px），预览块太小等于看不到。
 */
.corner-preview {
  width: 56px;
  height: 56px;
  background: var(--mrr-muted);
  border: 1px solid var(--mrr-border);
  border-radius: 20px;
}

/*
 * 两个预览块各自锁定曲线，不受全局开关影响，才能并排对比。
 * 选择器带上 .corner-option 提高特异性，压过 corner-shape.css 里
 * `:root[data-radius-shape="squircle"] *` 的默认值。
 */
@supports (corner-shape: squircle) {
  .corner-option .corner-preview--squircle { corner-shape: squircle; }
  :root[data-radius-shape="squircle"] .corner-option .corner-preview--round { corner-shape: round; }
}

.corner-hint {
  display: flex;
  flex-basis: 100%;
  gap: var(--mrr-space-1);
  align-items: center;
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
  color: var(--mrr-muted-foreground);
}

.theme-colors,
.custom-color {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
}

.theme-swatch {
  display: grid;
  flex-shrink: 0;
  place-items: center;
  width: 32px;
  height: 32px;
  font-size: 16px;
  color: var(--swatch-ink, white);
  cursor: pointer;
  background: var(--swatch-color);
  border: 2px solid var(--mrr-card);
  border-radius: 50%;
  box-shadow: 0 0 0 1px var(--mrr-border);
  transition: box-shadow var(--mrr-motion-feedback) var(--mrr-ease-out), transform var(--mrr-motion-press) var(--mrr-ease-out);
}

.theme-swatch:hover { box-shadow: 0 0 0 1px var(--mrr-border), var(--mrr-shadow-xs, 0 2px 6px rgb(0 0 0 / 12%)); transform: var(--mrr-motion-decor, translateY(-1px)); }
.theme-swatch:active { transform: var(--mrr-motion-decor, scale(0.94)); }
.theme-swatch[aria-pressed="true"] { box-shadow: 0 0 0 2px var(--swatch-color); }
.theme-swatch:focus-visible { outline: 2px solid var(--mrr-navigation-active-foreground, var(--mrr-primary)); outline-offset: 3px; }
.custom-color { padding-left: var(--mrr-space-2); font-size: var(--mrr-font-size-xs); color: var(--mrr-muted-foreground); border-left: 1px solid var(--mrr-border); }

.setting-item > :not(.label-copy) {
  max-width: 100%;
}

/* Preserve the existing 200px field column rather than ElInput's default 100% width. */
.appearance-field {
  width: 200px;
  max-width: 100%;
}

/* The existing flex gap is the only spacing owner for this option group. */
.button-options :deep(.el-button + .el-button) {
  margin-left: 0;
}

.button-options {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  justify-content: flex-end;
}

.appearance-tab-content { display: grid; gap: var(--mrr-space-4); min-width: 0; }

.subsection-heading {
  padding: var(--mrr-space-3) var(--settings-group-inset, var(--mrr-space-4));
  border-bottom: 1px solid var(--mrr-border);
}

.subsection-heading strong,
.subsection-heading p {
  display: block;
}

.subsection-heading strong {
  font-size: var(--mrr-font-size-md);
  font-weight: 650;
  line-height: 1.4;
  color: var(--mrr-card-foreground);
}

.subsection-heading p {
  margin: var(--mrr-space-1) 0 0;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.6;
  color: var(--mrr-muted-foreground);
}

.menu-mode {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--mrr-space-2);
  width: min(300px, 100%);
}

.mode-option {
  display: grid;
  gap: var(--mrr-space-1);
  place-items: center;
  min-width: 0;
  padding: var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  white-space: nowrap;
  cursor: pointer;
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
  transition: border-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.mode-option:hover,
.mode-option[aria-pressed="true"] { border-color: var(--mrr-primary); }
.mode-option[aria-pressed="true"] { color: var(--mrr-navigation-active-foreground, var(--mrr-primary)); }
.mode-option:focus-visible { outline: 2px solid var(--mrr-navigation-active-foreground, var(--mrr-primary)); outline-offset: 2px; }

.mode {
  position: relative;
  width: 64px;
  max-width: 100%;
  height: 48px;
  background: var(--mrr-muted);
  border-radius: var(--mrr-radius-md);
}

.mode::before,
.mode::after,
.mode-container {
  position: absolute;
  pointer-events: none;
  content: "";
}

.mode::before {
  background: var(--el-color-primary);
}

.mode::after {
  background: var(--el-color-primary);
  opacity: 0.6;
}

.mode-container {
  background: var(--mrr-tone-primary-soft);
  border: 1px dashed var(--el-color-primary);
}

@supports (color: color-mix(in srgb, #000 50%, #fff)) {
  .mode-container {
    background: color-mix(in srgb, var(--el-color-primary) 12%, transparent);
  }
}

.mode-side::before {
  top: 8px;
  bottom: 8px;
  left: 8px;
  width: 8px;
  border-radius: 4px 0 0 4px;
}

.mode-side::after {
  top: 8px;
  bottom: 8px;
  left: 18px;
  width: 12px;
}

.mode-side .mode-container {
  inset: 8px 8px 8px 32px;
  border-radius: 0 4px 4px 0;
}

.mode-head::before {
  top: 8px;
  right: 8px;
  left: 8px;
  height: 8px;
  border-radius: 4px 4px 0 0;
}

.mode-head::after {
  top: 18px;
  bottom: 8px;
  left: 8px;
  width: 12px;
  border-radius: 0 0 0 4px;
}

.mode-head .mode-container {
  inset: 18px 8px 8px 22px;
  border-radius: 0 0 4px;
}

.mode-single::after {
  top: 8px;
  bottom: 8px;
  left: 8px;
  width: 12px;
  border-radius: 4px 0 0 4px;
}

.mode-single .mode-container {
  inset: 8px 8px 8px 22px;
  border-radius: 0 4px 4px 0;
}

.app-config-panel--compact .setting-item--stack { flex-direction: column; align-items: stretch; }
.app-config-panel--compact .setting-item--stack .label-copy { flex-basis: auto; }
.app-config-panel--compact .setting-item:not(.setting-item--stack) .label-copy { flex-basis: 120px; }
.app-config-panel--compact .setting-item > .el-switch { flex: none; margin-inline-start: auto; }
.app-config-panel--compact .appearance-field { flex: 0 1 200px; }

@media (max-width: 720px) {
  .config-save-feedback {
    flex-basis: auto;
  }

  .config-summary {
    flex-direction: column;
    align-items: stretch;
  }

  .theme-tabs,
  .title-style-tabs,
  .radius-control {
    width: 100%;
  }
  .theme-palette-options { grid-template-columns: 1fr; }
  .theme-palette-accent { flex-wrap: wrap; }

  .button-options {
    justify-content: flex-start;
  }

  .config-summary-actions {
    flex-wrap: wrap;
    justify-content: flex-start;
  }

  .config-summary-actions :deep(.el-button) {
    flex: 1 1 140px;
  }
}
</style>
