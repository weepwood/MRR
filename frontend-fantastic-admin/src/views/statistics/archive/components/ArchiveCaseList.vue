<script setup lang="ts">
import type { IdCardArchiveCase } from '@/api/modules/search'
import type { ArchiveDepartmentTheme } from '@/utils/archive-department-theme'
import { useResizeObserver } from '@vueuse/core'
import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import { getSystemSettings } from '@/api/modules/settings'
import MrrTooltip from '@/components/MrrTooltip/index.vue'
import { selectableArchiveCases } from '@/utils/archive-case-selection'
import {
  ARCHIVE_DEPARTMENT_THEME_LOCAL_KEY,
  ARCHIVE_DEPARTMENT_THEME_SETTING_KEY,
  ARCHIVE_DEPARTMENT_THEME_UPDATED_EVENT,
  archiveDepartmentThemeCssVariables,
  loadArchiveDepartmentThemesFromLocal,
  normalizeArchiveDepartmentThemes,
  parseArchiveDepartmentThemeJson,
  resolveArchiveDepartmentTheme,
  saveArchiveDepartmentThemesToLocal,
} from '@/utils/archive-department-theme'
import { formatMedicalRecordCode, normalizeMedicalRecordCode } from '@/utils/medical-record-code'
import { hasPermission } from '@/utils/session'
import { admissionTimeText } from '../utils/admission-time'
import ArchiveAdmissionDate from './ArchiveAdmissionDate.vue'

const props = defineProps<{
  cases: IdCardArchiveCase[]
  activeBah?: string
  activeSjh?: string
  maskedIdCard?: string
  loading?: boolean
  external?: boolean
  history?: boolean
  embedded?: boolean
  visibleScrollbar?: boolean
  departmentColorsEnabled?: boolean
}>()

const emit = defineEmits<{
  select: [archiveCase: IdCardArchiveCase]
}>()

const historyCountHint = '仅统计当前关联的住院病案，不代表患者全部住院次数。'
const caseCountLabel = computed(() => `${props.cases.length} 条记录`)
const departmentThemes = ref<ArchiveDepartmentTheme[]>([])

function inpatientLocation(item: IdCardArchiveCase) {
  return [item.department, item.bingqu, item.chuangwei].filter(Boolean).join(' · ') || '住院位置未知'
}

const selectableCases = computed(() => new Set(selectableArchiveCases(props.cases, props.external)))

function selectable(item: IdCardArchiveCase) {
  return selectableCases.value.has(item)
}

function isActive(item: IdCardArchiveCase) {
  return selectable(item) && normalizeMedicalRecordCode(item.bah) === normalizeMedicalRecordCode(props.activeBah)
    && normalizeMedicalRecordCode(item.sjh) === normalizeMedicalRecordCode(props.activeSjh)
}

const caseList = ref<HTMLElement>()

// 恢复指定住院或窗口缩小时只滚动住院目录，避免 scrollIntoView 带动侧栏和整页。
function revealCurrentCase() {
  const list = caseList.value
  if (!props.history || !list || list.scrollHeight <= list.clientHeight) { return }
  const row = list.querySelector<HTMLElement>('[aria-current="true"]')
  const header = list.querySelector<HTMLElement>('.history-columns')
  if (!row || !header) { return }
  const bounds = row.getBoundingClientRect()
  const top = header.getBoundingClientRect().bottom
  const bottom = list.getBoundingClientRect().bottom
  if (bounds.top < top) { list.scrollTop += bounds.top - top }
  else if (bounds.bottom > bottom) { list.scrollTop += bounds.bottom - bottom }
}

useResizeObserver(caseList, revealCurrentCase)
watch(() => [props.activeBah, props.activeSjh, props.cases.length], revealCurrentCase, { flush: 'post' })

function departmentStyle(department: string | undefined) {
  if (!props.departmentColorsEnabled) {
    return undefined
  }
  return archiveDepartmentThemeCssVariables(resolveArchiveDepartmentTheme(department, departmentThemes.value)) as Record<string, string>
}

const active = ref(false)
const needsServerThemes = computed(() => active.value && !props.external && !!props.departmentColorsEnabled
  && props.cases.length > 0 && hasPermission('system:read'))
let generation = 0

function handleDepartmentThemeUpdate(event: Event) {
  generation++
  const detail = event instanceof CustomEvent ? event.detail : null
  departmentThemes.value = detail ? normalizeArchiveDepartmentThemes(detail) : loadArchiveDepartmentThemesFromLocal()
}

function handleStorage(event: StorageEvent) {
  if (event.key === ARCHIVE_DEPARTMENT_THEME_LOCAL_KEY || event.key === null) { handleDepartmentThemeUpdate(event) }
}

// 仅在需要显示关联病案配色时读取。新配色通知、切档清空或离页后不再发布迟到的结果。
watch(needsServerThemes, async (enabled) => {
  const attempt = ++generation
  if (!enabled) { return }
  try {
    const response = await getSystemSettings()
    if (attempt !== generation || !needsServerThemes.value) { return }
    const value = response.data?.[ARCHIVE_DEPARTMENT_THEME_SETTING_KEY]
    if (value !== undefined) {
      departmentThemes.value = parseArchiveDepartmentThemeJson(value)
      saveArchiveDepartmentThemesToLocal(departmentThemes.value)
    }
  }
  catch {
    // 服务端设置不可用时继续使用本地配色。
  }
})

function startObserving() {
  if (active.value) { return }
  departmentThemes.value = loadArchiveDepartmentThemesFromLocal()
  window.addEventListener(ARCHIVE_DEPARTMENT_THEME_UPDATED_EVENT, handleDepartmentThemeUpdate)
  window.addEventListener('storage', handleStorage)
  active.value = true
}
function stopObserving() {
  active.value = false
  generation++
  window.removeEventListener(ARCHIVE_DEPARTMENT_THEME_UPDATED_EVENT, handleDepartmentThemeUpdate)
  window.removeEventListener('storage', handleStorage)
}
onMounted(startObserving)
onActivated(startObserving)
onDeactivated(stopObserving)
onBeforeUnmount(stopObserving)
</script>

<template>
  <section v-if="loading || cases.length" class="archive-case-card" :class="{ 'case-history': history, 'case-embedded': embedded }" :aria-label="history ? '历史病案' : '身份证关联病案'">
    <header class="case-header">
      <strong v-if="history">历史病案</strong>
      <small v-else-if="maskedIdCard">{{ maskedIdCard }}</small>
      <MrrTooltip v-if="history" :content="historyCountHint" :popper-style="{ maxWidth: '15em' }" :enterable="false" :persistent="false">
        <span class="history-count" tabindex="0" :aria-description="historyCountHint">{{ cases.length }} 次住院</span>
      </MrrTooltip>
      <el-tag v-else size="small" effect="plain">
        {{ caseCountLabel }}
      </el-tag>
    </header>

    <AppLoading v-if="loading && !cases.length" type="text" :rows="3" />
    <div v-else ref="caseList" class="case-list archive-scroll-region" :class="{ 'history-scrollbar': history && visibleScrollbar }">
      <div v-if="history" class="history-columns" aria-hidden="true">
        <span>入院日期</span><span>科室</span><span>病案号</span><span>上架号</span>
      </div>
      <button
        v-for="item in cases"
        :key="`${item.patientRecordId || 'patient'}:${item.bah || ''}:${item.sjh || ''}`"
        type="button"
        class="case-item"
        :class="{ active: isActive(item) }"
        :style="departmentStyle(item.department)"
        :disabled="!selectable(item)"
        :aria-current="isActive(item) ? 'true' : undefined"
        @click="emit('select', item)"
      >
        <template v-if="history">
          <ArchiveAdmissionDate :value="admissionTimeText(item)" in-row />
          <span class="history-department" :title="inpatientLocation(item)">{{ item.department || item.bingqu || '—' }}</span>
          <span class="history-code"><span class="sr-only">病案号</span>{{ formatMedicalRecordCode(item.bah, '--') }}</span>
          <span class="history-code"><span class="sr-only">上架号</span>{{ formatMedicalRecordCode(item.sjh, '--') }}</span>
        </template>
        <span v-else class="case-main">
          <strong>{{ item.name || '未知患者' }}</strong>
          <small>{{ inpatientLocation(item) }}</small>
          <small v-if="!external">{{ !selectable(item) ? '待核实住院关系' : item.relationState === 'LINKED' ? '外键关联' : '低位编号候选' }}</small>
          <small>入院：<ArchiveAdmissionDate :value="admissionTimeText(item)" in-row persistent-hint /></small>
        </span>
        <span v-if="!history" class="case-codes">
          <span><small>病案号</small>{{ formatMedicalRecordCode(item.bah, '--') }}</span>
          <span><small>上架号</small>{{ formatMedicalRecordCode(item.sjh, '--') }}</span>
        </span>
      </button>
    </div>
  </section>
</template>

<style scoped>
.archive-case-card {
  display: grid;
  gap: var(--mrr-space-3);
  padding: var(--mrr-card-inset-compact);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
}

.case-header {
  display: flex;
  gap: var(--mrr-space-3);
  align-items: center;
  justify-content: space-between;
}

.case-main,
.case-codes span {
  display: flex;
  flex-direction: column;
}

.case-header small,
.case-main small,
.case-codes small {
  color: var(--mrr-muted-foreground);
}

.case-header small {
  margin-top: 2px;
  font-size: var(--mrr-font-size-xs);
}

.case-list {
  display: grid;
  gap: var(--mrr-space-2);
  max-height: 260px;
  overflow: auto;
}

.case-item {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: var(--mrr-space-3);
  width: 100%;
  padding: var(--mrr-space-3);
  color: var(--text-primary);
  text-align: left;
  cursor: pointer;
  background: var(--folder-tint, var(--surface-muted));
  border: 1px solid transparent;
  border-radius: var(--mrr-radius-md);
  transition: border-color var(--mrr-motion-feedback) var(--mrr-ease-out), background-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.case-item:disabled {
  cursor: default;
  opacity: 0.75;
}

.case-item:not(:disabled):hover {
  border-color: var(--mrr-navigation-active-border);
}

.case-item:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: -2px;
}

.case-item.active {
  color: var(--mrr-navigation-active-foreground);
  background: var(--mrr-navigation-active);
  border-color: var(--mrr-navigation-active-border);
}

.case-main {
  gap: var(--mrr-space-1);
  min-width: 0;
}

.case-main strong,
.case-main small {
  overflow-wrap: anywhere;
}

.case-main small,
.case-codes {
  font-size: var(--mrr-font-size-xs);
}

.case-codes {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, auto));
  gap: var(--mrr-space-3);
  font-variant-numeric: tabular-nums;
}

.case-codes span {
  gap: var(--mrr-space-1);
  min-width: 0;
  overflow-wrap: anywhere;
}

@media (max-width: 480px) {
  .case-item {
    grid-template-columns: 1fr;
  }

  .case-codes {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

.archive-case-card.case-embedded {
  padding: 0;
  border: 0;
}

.case-history {
  grid-template-rows: auto minmax(0, 1fr);
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-1);
  min-width: 0;
  padding: var(--mrr-space-2);
}

.case-history .case-header {
  gap: var(--mrr-space-2);
  align-items: baseline;
  justify-content: flex-start;
  padding-inline: calc(var(--mrr-space-2) + 1px);
  font-size: var(--mrr-font-size-md);
  line-height: 1.5;
  white-space: nowrap;
}

.case-history .case-header strong {
  font-weight: var(--mrr-font-weight-heading);
}

.history-count {
  padding-inline: var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  line-height: 1.5;
  color: var(--mrr-muted-foreground);
  cursor: help;
  background: var(--surface-alt);
  border-radius: var(--mrr-radius-pill);
}

.history-count:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 1px;
}

.history-columns {
  color: var(--mrr-muted-foreground);
}

.case-history .case-list {
  grid-template-columns: minmax(0, 1fr);
  gap: 2px;
  min-height: 0;
  overscroll-behavior: contain;
  scroll-padding-top: 24px;
}

/* 表头与正文共享 2px 间距，尽量让列表底部停在完整住院行。 */
@supports (height: round(down, 40px, 10px)) {
  .case-history:not(.case-embedded) .case-list {
    height: min(100%, calc(22px + round(down, 100% - 21px, var(--history-row-height, 40px) + 2px)));
  }
}

.history-columns,
.case-history .case-item {
  display: grid;
  grid-template-columns: minmax(6.4em, 1.1fr) minmax(0, 1.18fr) repeat(2, minmax(5em, 1fr));
  gap: var(--mrr-space-1);
  align-items: center;
  padding-inline: var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  font-variant-numeric: tabular-nums;
  text-align: left;
}

.history-columns {
  position: sticky;
  top: 0;
  z-index: 1;
  min-height: 22px;
  padding-block: 2px;
  background: var(--mrr-card);
  border-inline: 1px solid transparent;
}

.case-history .case-item {
  min-height: var(--history-row-height, 40px);
  padding-block: 6px;
  overflow-wrap: anywhere;
  background: var(--folder-tint, transparent);
}

.case-history .case-item:not(.active):not(:disabled):hover {
  background: var(--mrr-navigation-rail-hover);
}

.case-history .case-item.active {
  font-weight: 400;
  color: var(--mrr-tone-primary-ink);
  background: var(--mrr-navigation-active);
  border-color: transparent;
}

.history-code {
  font-family: var(--mrr-font-mono);
  font-weight: 400;
}

.history-department {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 默认让有更多住院的目录显露滚动条。手动设置过滚动条时沿用个人偏好。 */
.case-history .history-scrollbar {
  --archive-scroll-thumb: var(--mrr-scroll-thumb);
  --archive-scroll-thumb-hover: var(--mrr-scroll-thumb-hover);

  scrollbar-color: var(--archive-scroll-thumb) transparent;
}

@supports selector(::-webkit-scrollbar) {
  .case-history .history-scrollbar {
    scrollbar-color: auto;
    scrollbar-width: auto;
  }

  .history-scrollbar::-webkit-scrollbar {
    width: 5px;
  }

  .history-scrollbar::-webkit-scrollbar-thumb {
    background: var(--mrr-scroll-thumb);
    border-radius: var(--mrr-radius-pill);
  }
}
</style>
