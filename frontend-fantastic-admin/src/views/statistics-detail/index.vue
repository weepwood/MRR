<script setup lang="ts">
import type { ArchiveDepartmentTheme } from '@/utils/archive-department-theme'
import { computed, nextTick, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import { getSystemSettings } from '@/api/modules/settings'
import { useUserStore } from '@/store/modules/user'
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
import useAuth from '@/utils/composables/useAuth'
import { hasPermission } from '@/utils/session'
import ArchiveDetailContent from './ArchiveDetailContent.vue'

defineOptions({ name: 'StatisticsDetailThemePage' })

const rootRef = ref<HTMLElement | null>(null)
const userStore = useUserStore()
const { auth } = useAuth()
const pageSessionEpoch = userStore.sessionEpoch
const canRead = computed(() => userStore.sessionEpoch === pageSessionEpoch && userStore.isSessionVerified && auth('statistics:read'))
let active = false
let generation = 0
function isCurrent() { return active && canRead.value }
let departmentThemes: ArchiveDepartmentTheme[] = loadArchiveDepartmentThemesFromLocal()
let observer: MutationObserver | null = null
let animationFrame = 0

/** 卡片在 data-department-name 上声明科室；不再按字段标签文字反查 DOM，改版卡片结构不会让配色失效。 */
function findDepartment(card: HTMLElement) {
  return card.dataset.departmentName?.trim()
}

function applyDepartmentThemes() {
  animationFrame = 0
  if (!isCurrent()) { return }
  const cards = Array.from(rootRef.value?.querySelectorAll<HTMLElement>('.archive-folder-card') ?? [])
  cards.forEach((card) => {
    const theme = resolveArchiveDepartmentTheme(findDepartment(card), departmentThemes)
    const variables = archiveDepartmentThemeCssVariables(theme)
    Object.entries(variables).forEach(([name, value]) => card.style.setProperty(name, value))
    card.dataset.department = theme.department
  })
}

function scheduleDepartmentThemeApply() {
  if (!isCurrent() || animationFrame) {
    return
  }
  animationFrame = window.requestAnimationFrame(applyDepartmentThemes)
}

async function loadDepartmentThemes() {
  if (!isCurrent()) { return }
  const requestId = ++generation
  const current = () => isCurrent() && requestId === generation
  let nextThemes = loadArchiveDepartmentThemesFromLocal()
  try {
    const response = hasPermission('system:read') ? await getSystemSettings() : undefined
    if (!current()) { return }
    const value = response?.data?.[ARCHIVE_DEPARTMENT_THEME_SETTING_KEY]
    if (value !== undefined) {
      nextThemes = parseArchiveDepartmentThemeJson(value)
      departmentThemes = nextThemes
      saveArchiveDepartmentThemesToLocal(nextThemes)
      scheduleDepartmentThemeApply()
      return
    }
  }
  catch {
    // 后端不可用时继续使用本地缓存，不影响档案列表加载。
  }

  if (!current()) { return }
  departmentThemes = nextThemes
  await nextTick()
  if (current()) { scheduleDepartmentThemeApply() }
}

function handleThemeUpdate(event: Event) {
  if (!isCurrent()) { return }
  generation++
  const detail = event instanceof CustomEvent ? event.detail : null
  departmentThemes = detail ? normalizeArchiveDepartmentThemes(detail) : loadArchiveDepartmentThemesFromLocal()
  scheduleDepartmentThemeApply()
}

function handleStorage(event: StorageEvent) {
  if (!isCurrent() || (event.key !== ARCHIVE_DEPARTMENT_THEME_LOCAL_KEY && event.key !== null)) {
    return
  }
  generation++
  departmentThemes = loadArchiveDepartmentThemesFromLocal()
  scheduleDepartmentThemeApply()
}

function startObserving() {
  if (!isCurrent() || observer) { return }
  departmentThemes = loadArchiveDepartmentThemesFromLocal()
  observer = new MutationObserver(scheduleDepartmentThemeApply)
  if (rootRef.value) {
    observer.observe(rootRef.value, { childList: true, subtree: true, characterData: true })
  }
  window.addEventListener(ARCHIVE_DEPARTMENT_THEME_UPDATED_EVENT, handleThemeUpdate)
  window.addEventListener('storage', handleStorage)
  scheduleDepartmentThemeApply()
  void loadDepartmentThemes()
}

function stopObserving() {
  generation++
  observer?.disconnect()
  observer = null
  if (animationFrame) {
    window.cancelAnimationFrame(animationFrame)
    animationFrame = 0
  }
  window.removeEventListener(ARCHIVE_DEPARTMENT_THEME_UPDATED_EVENT, handleThemeUpdate)
  window.removeEventListener('storage', handleStorage)
}

function activate() {
  if (active) { return }
  active = true
  startObserving()
}
function deactivate() {
  active = false
  stopObserving()
}
watch(canRead, (allowed) => {
  if (allowed) { startObserving() }
  else { stopObserving() }
}, { flush: 'sync' })
onMounted(activate)
onActivated(activate)
onDeactivated(deactivate)
onBeforeUnmount(deactivate)
</script>

<template>
  <div ref="rootRef" class="department-themed-archive">
    <ArchiveDetailContent />
  </div>
</template>
