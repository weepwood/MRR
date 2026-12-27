<script setup lang="ts">
import type { OcrFact } from '@/api/modules/ocr'
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { cancelOcrJob, createOcrJob, getOcrFact, getOcrJobs } from '@/api/modules/ocr'
import MrrDrawer from '@/components/MrrDrawer/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { Z_INDEX } from '@/constants/z-index'
import { focusOverlayTrigger } from '@/ui/provider/overlay-trigger'
import { hasPermission as auth } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import ClassificationReview from './ClassificationReview.vue'
import { useOcrJob } from './useOcrJob'

const props = defineProps<{ scanId: number, imageUrl?: string, unclassified: boolean, expectedArchiveId?: number, inline?: boolean, externalTrigger?: boolean }>()
const emit = defineEmits<{ openChange: [open: boolean] }>()
const userStore = useUserStore()
const { job, error: pollingError, tracking, follow, stop } = useOcrJob(clearSession)
const open = ref(false)
const fact = ref<OcrFact | null>(null)
const busy = ref(false)
const loading = ref(false)
const cancelBusy = ref(false)
const canRead = computed(() => auth('record:read') && auth('ocr:read'))
const canText = computed(() => auth('ocr:text-read'))
const loadError = ref('')
const actionError = ref('')
// 同一影像的刷新可替换成功结果，不能让迟到的权限拒绝失效。
let imageScope = 0
let generation = 0
let readController: AbortController | undefined
function invalidateRead() {
  generation++
  const old = readController
  readController = undefined
  old?.abort()
}
let actionGeneration = 0
const running = computed(() => !!job.value && ['PENDING', 'RUNNING', 'CANCEL_REQUESTED'].includes(job.value.status))
const canStart = computed(() => !!fact.value && !loading.value && !busy.value && !tracking.value && !running.value && !cancelBusy.value && !loadError.value && !actionError.value && !pollingError.value)
const statusLabels: Record<string, string> = {
  PENDING: '待识别',
  PROCESSING: '识别中',
  SUCCEEDED: '识别完成',
  LOW_CONFIDENCE: '文字质量较低',
  FAILED: '识别失败',
  SKIPPED: '已跳过',
  STALE: '源文件已变化',
  INTERRUPTED: '已中断',
}

const factStatus = computed<{ label: string, tone: 'info' | 'success' | 'warning' | 'danger' | 'neutral' }>(() => {
  if (loading.value) { return { label: '正在读取', tone: 'info' } }
  if (loadError.value) {
    return fact.value ? { label: '结果待核对', tone: 'warning' } : { label: '读取失败', tone: 'danger' }
  }
  const status = fact.value?.status
  if (!status) { return { label: '暂无结果', tone: 'neutral' } }
  const label = statusLabels[status] || status
  if (status === 'SUCCEEDED') { return { label, tone: 'success' } }
  if (status === 'PROCESSING') { return { label, tone: 'info' } }
  if (status === 'FAILED') { return { label, tone: 'danger' } }
  if (['PENDING', 'LOW_CONFIDENCE', 'STALE', 'INTERRUPTED'].includes(status)) { return { label, tone: 'warning' } }
  return { label, tone: 'neutral' }
})

async function load(resume = false) {
  if (!open.value || !canRead.value) { return }
  invalidateRead()
  const version = generation
  const scope = imageScope
  const request = new AbortController()
  readController = request
  loading.value = true
  if (resume) { stop(); job.value = null; pollingError.value = '' }
  fact.value = null
  loadError.value = ''
  try {
    const result = await getOcrFact(props.scanId, canText.value, request.signal)
    if (version !== generation) { return }
    if (result.data && (result.data.scanId !== props.scanId || (props.expectedArchiveId != null && result.data.archiveId !== props.expectedArchiveId))) {
      throw new Error('OCR identity mismatch')
    }
    fact.value = result.data ? { ...result.data, text: canText.value ? result.data.text : null } : null
    if (resume && fact.value) {
      const jobs = await getOcrJobs(fact.value.archiveId, request.signal)
      if (version !== generation) { return }
      if (!Array.isArray(jobs.data)) { throw new Error('Invalid OCR job list') }
      if (jobs.data[0]) {
        if (!jobs.data[0].id || jobs.data[0].archiveId !== fact.value.archiveId) { throw new Error('OCR job identity mismatch') }
        follow(jobs.data[0].id, fact.value.archiveId)
      }
    }
  }
  catch (error) {
    if (scope === imageScope && isSessionAccessDenied(error)) { clearSession(); return }
    if (version !== generation) { return }
    loadError.value = '无法读取文字识别结果'
  }
  finally { if (version === generation) { loading.value = false; readController = undefined } }
}

async function run(wholeArchive = false) {
  if (!open.value || !canRead.value || !auth('ocr:run') || !canStart.value || !fact.value || (!wholeArchive && !props.unclassified)) { return }
  busy.value = true
  const archiveId = fact.value.archiveId
  const action = ++actionGeneration
  try {
    const result = await createOcrJob(archiveId, wholeArchive ? undefined : props.scanId)
    if (action === actionGeneration) {
      if (!result.data || !result.data.id || result.data.archiveId !== archiveId) { throw new Error('OCR job identity mismatch') }
      follow(result.data.id, result.data.archiveId)
    }
  }
  catch (error) {
    if (action !== actionGeneration) { return }
    if (isSessionAccessDenied(error)) { clearSession(); return }
    actionError.value = '创建识别任务未确认，请刷新核对实际状态'
  }
  finally {
    if (action === actionGeneration) { busy.value = false }
  }
}

async function cancel() {
  if (!open.value || !canRead.value || !auth('ocr:run') || !job.value || !running.value || job.value.cancelRequested || job.value.status === 'CANCEL_REQUESTED' || cancelBusy.value || actionError.value) { return }
  const action = actionGeneration
  const id = job.value.id
  cancelBusy.value = true
  const archiveId = job.value.archiveId
  try {
    const result = await cancelOcrJob(id)
    if (action !== actionGeneration || job.value?.id !== id || !running.value) { return }
    if (result.data?.id !== id || result.data.archiveId !== archiveId
      || !['CANCEL_REQUESTED', 'CANCELLED', 'SUCCESS', 'PARTIAL_SUCCESS', 'FAILED', 'INTERRUPTED'].includes(result.data.status)) {
      throw new Error('Invalid OCR cancellation response')
    }
    if (result.data.status !== 'CANCEL_REQUESTED') { stop() }
    job.value = result.data
  }
  catch (error) {
    if (action !== actionGeneration) { return }
    if (isSessionAccessDenied(error)) { clearSession(); return }
    actionError.value = '取消请求未确认，请刷新核对实际状态'
  }
  finally { if (action === actionGeneration) { cancelBusy.value = false } }
}

function refresh() {
  if (busy.value || cancelBusy.value || loading.value) { return }
  actionError.value = ''
  void load(true)
}

function togglePanel() {
  if (canRead.value) { open.value = !open.value }
}
defineExpose({ togglePanel })
watch(open, (value) => {
  emit('openChange', value)
  if (value) {
    if (auth('ocr:read')) { void load(true) }
  }
  else { invalidateRead(); actionGeneration++; stop(); fact.value = null; job.value = null; busy.value = false; loading.value = false; cancelBusy.value = false; pollingError.value = ''; loadError.value = ''; actionError.value = '' }
}, { flush: 'sync' })
watch(() => [props.scanId, props.expectedArchiveId], () => {
  imageScope++
  invalidateRead()
  actionGeneration++
  stop()
  job.value = null
  fact.value = null
  busy.value = false
  cancelBusy.value = false
  loading.value = false
  pollingError.value = ''
  actionError.value = ''
  if (open.value && auth('ocr:read')) { void load(true) }
})
function clearSession() {
  imageScope++
  invalidateRead()
  actionGeneration++
  stop()
  open.value = false
  fact.value = null
  job.value = null
  busy.value = false
  loading.value = false
  cancelBusy.value = false
  pollingError.value = ''
  loadError.value = ''
  actionError.value = ''
}
watch(canRead, (allowed) => { if (!allowed) { clearSession() } }, { flush: 'sync' })
watch(canText, () => { if (open.value && canRead.value) { void load(!busy.value && !cancelBusy.value) } }, { flush: 'sync' })
watch([() => userStore.token, () => userStore.sessionEpoch], clearSession, { flush: 'sync' })
onBeforeUnmount(clearSession)
watch(() => job.value?.status, (status) => {
  if (status && !['PENDING', 'RUNNING', 'CANCEL_REQUESTED'].includes(status) && open.value) { void load() }
})
</script>

<template>
  <el-config-provider v-if="canRead" :z-index="Z_INDEX.ocrDrawer">
    <el-button v-if="auth('ocr:read') && (!inline || (!externalTrigger && !open))" size="small" @click="focusOverlayTrigger($event); open = true">
      识别文字
    </el-button>
    <component :is="inline ? 'section' : MrrDrawer" v-if="!inline || open" v-bind="inline ? { 'aria-label': '影像文字识别', 'class': 'ocr-inline' } : { modelValue: open, title: '影像文字识别', size: 'min(960px, 95vw)', footer: false, destroyOnClose: false }" @update:model-value="open = $event">
      <div v-if="inline" class="ocr-inline-heading">
        <strong>影像文字识别</strong>
        <el-button size="small" @click="open = false">
          收起识别
        </el-button>
      </div>
      <el-alert v-if="actionError || loadError || pollingError" :title="actionError || loadError || pollingError" type="error" :closable="false" />
      <p class="ocr-note">
        识别文字供病案整理参考，请对照原图核实。
      </p>
      <div class="ocr-actions">
        <MrrStatusTag v-bind="factStatus" />
        <el-button :disabled="loading || busy || cancelBusy" @click="refresh">
          刷新
        </el-button>
        <template v-if="auth('ocr:run')">
          <el-button :loading="busy" :disabled="!canStart || !unclassified" @click="run(false)">
            识别 / 重试本页
          </el-button>
          <el-button :disabled="!canStart" @click="run(true)">
            识别本病案未分类页
          </el-button>
          <el-button v-if="running" :disabled="job?.cancelRequested || job?.status === 'CANCEL_REQUESTED' || cancelBusy || !!actionError" :loading="cancelBusy" @click="cancel">
            取消任务
          </el-button>
        </template>
      </div>
      <p v-if="tracking && !job" class="ocr-note" role="status">
        正在核对任务进度
      </p>
      <div v-if="job" aria-live="polite">
        <p>{{ job.status }} · {{ job.processedCount }} / {{ job.plannedCount }} 页 · 失败 {{ job.failedCount }} 页</p>
        <el-progress :percentage="job.plannedCount ? Math.round(job.processedCount / job.plannedCount * 100) : 0" />
      </div>
      <div class="ocr-compare">
        <img v-if="imageUrl" :src="imageUrl" alt="当前影像原图" referrerpolicy="no-referrer">
        <div>
          <p v-if="fact?.confidence != null">
            文字置信度：{{ (fact.confidence * 100).toFixed(1) }}%
          </p>
          <p v-if="fact?.processedAt" class="ocr-note">
            识别时间：{{ fact.processedAt }}
          </p>
          <el-input v-if="canText" :model-value="fact?.text || ''" type="textarea" readonly resize="vertical" class="ocr-text mrr-readonly-field" aria-label="识别原文，可选择复制" />
          <p v-else>
            当前账号没有查看完整识别文字的权限。
          </p>
        </div>
      </div>
      <ClassificationReview v-if="job && auth('classification:read')" :job-id="job.id" />
    </component>
  </el-config-provider>
</template>

<style scoped>
.ocr-note { font-size: var(--mrr-font-size-xs); color: var(--el-text-color-secondary); }
.ocr-inline { min-width: 0; padding: 12px; border: 1px solid var(--el-border-color-light); border-radius: var(--el-border-radius-base); }
.ocr-inline-heading { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; justify-content: space-between; }
.ocr-inline .ocr-compare { grid-template-columns: 1fr; }
.ocr-inline .ocr-compare .ocr-text :deep(.el-textarea__inner) { height: clamp(240px, 42vh, 420px); min-height: 240px; resize: vertical; }
.ocr-actions { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; margin: 16px 0; }
.ocr-compare { display: grid; grid-template-columns: 1fr 1fr; gap: 16px; margin-top: 16px; }
.ocr-compare img { align-self: start; width: 100%; height: auto; object-fit: contain; }
.ocr-compare .ocr-text :deep(.el-textarea__inner) { box-sizing: border-box; width: 100%; min-height: 60vh; padding: 12px; color: var(--mrr-foreground); background: var(--mrr-card); border: 1px solid var(--mrr-border); box-shadow: none; }

@media (max-width: 700px) { .ocr-compare { grid-template-columns: 1fr; } }
</style>
