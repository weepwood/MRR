<script setup lang="ts">
import type { IdCardArchiveCase } from '@/api/modules/search'
import type { ArchiveDepartmentTheme } from '@/utils/archive-department-theme'
import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import { getSystemSettings } from '@/api/modules/settings'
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

const props = defineProps<{
  cases: IdCardArchiveCase[]
  activeBah?: string
  activeSjh?: string
  maskedIdCard?: string
  loading?: boolean
  external?: boolean
  departmentColorsEnabled?: boolean
}>()

const emit = defineEmits<{
  select: [archiveCase: IdCardArchiveCase]
}>()

const caseCountLabel = computed(() => `${props.cases.length} 条记录`)
const departmentThemes = ref<ArchiveDepartmentTheme[]>([])

function normalizeDate(value: unknown) {
  const text = String(value ?? '').trim()
  return text ? text.replace(/\//g, '-').split(/[ T]/)[0] : '日期未知'
}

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
  <section v-if="loading || cases.length" class="archive-case-card" aria-label="身份证关联病案">
    <header class="case-header">
      <small v-if="maskedIdCard">{{ maskedIdCard }}</small>
      <el-tag size="small" effect="plain">
        {{ caseCountLabel }}
      </el-tag>
    </header>

    <AppLoading v-if="loading && !cases.length" type="text" :rows="3" />
    <div v-else class="case-list archive-scroll-region">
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
        <span class="case-main">
          <strong>{{ item.name || '未知患者' }}</strong>
          <small>{{ inpatientLocation(item) }}</small>
          <small v-if="!external">{{ !selectable(item) ? '待核实住院关系' : item.relationState === 'LINKED' ? '外键关联' : '低位编号候选' }}</small>
          <small>入院：{{ normalizeDate(item.ruyuan || item.admissionTime) }}</small>
        </span>
        <span class="case-codes">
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
</style>
