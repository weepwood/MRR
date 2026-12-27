<script setup lang="ts">
import type { ClassificationSuggestion, OcrItem } from '@/api/modules/classification'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { getClassificationSuggestions, getOcrItems, getRecordTypes, reviewClassification } from '@/api/modules/classification'
import { updateImageType } from '@/api/modules/image'
import MrrScanContentDialog from '@/components/MrrScanContentDialog/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { focusOverlayTrigger } from '@/ui/provider/overlay-trigger'
import { hasPermission as auth } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'
import { tableSequenceColumn } from '@/utils/table-sequence'

const props = defineProps<{ jobId: string }>()
const userStore = useUserStore()
const suggestions = ref<ClassificationSuggestion[]>([])
const unresolved = ref<OcrItem[]>([])
const types = ref<{ value: number, label: string }[]>([])
const after = ref(0)
const itemAfter = ref(0)
const nextItemAfter = ref(0)
const loadError = ref('')
const actionError = ref('')
const manualTypes = ref<Record<number, number>>({})
const busy = ref(false)
const loading = ref(false)
const previewScan = ref<number | null>(null)
const canRead = computed(() => auth('classification:read') && auth('record:read'))
const blocked = computed(() => busy.value || loading.value || !!loadError.value || !!actionError.value)
let generation = 0
let actionGeneration = 0
let controller: AbortController | undefined
const sessionInvalidated = ref(false)
function showImage(scanId: number) {
  if (!sessionInvalidated.value && canRead.value && (suggestions.value.some(row => row.scanId === scanId) || unresolved.value.some(row => row.scanId === scanId))) {
    previewScan.value = scanId
  }
}
function clear() {
  generation++
  actionGeneration++
  controller?.abort()
  controller = undefined
  previewScan.value = null
  suggestions.value = []
  unresolved.value = []
  types.value = []
  manualTypes.value = {}
  after.value = 0
  itemAfter.value = 0
  nextItemAfter.value = 0
  busy.value = false
  loading.value = false
  loadError.value = ''
  actionError.value = ''
}
onBeforeUnmount(() => { sessionInvalidated.value = true; clear() })
watch([() => userStore.token, () => userStore.sessionEpoch], () => {
  sessionInvalidated.value = true
  clear()
}, { flush: 'sync' })
watch(canRead, (allowed) => {
  if (!allowed) { clear() }
  else if (!sessionInvalidated.value) { void load(true) }
}, { flush: 'sync' })

watch([() => auth('classification:review'), () => auth('classification:override'), () => auth('record:edit')], (current, previous) => {
  if (!previous.some((allowed, index) => allowed && !current[index])) { return }
  manualTypes.value = {}
  if (busy.value) {
    actionGeneration++
    busy.value = false
    actionError.value = '权限已变化，请刷新核对实际状态'
  }
}, { flush: 'sync' })

function failAction(version: number, error: unknown, message: string) {
  if (version !== actionGeneration) { return }
  if (isSessionAccessDenied(error)) {
    clear()
    actionError.value = '访问权限已失效，请重新确认权限'
    return
  }
  actionError.value = message
}

async function load(reset = false, next?: { after: number, itemAfter: number }) {
  if (sessionInvalidated.value || !canRead.value || !props.jobId) { return }
  const target = reset ? { after: 0, itemAfter: 0 } : next ?? { after: after.value, itemAfter: itemAfter.value }
  const jobId = props.jobId
  const version = ++generation
  controller?.abort()
  const request = new AbortController()
  controller = request
  loading.value = true
  try {
    const [list, items, dictionary] = await Promise.all([
      getClassificationSuggestions(props.jobId, target.after, request.signal),
      getOcrItems(props.jobId, target.itemAfter, request.signal),
      getRecordTypes(request.signal),
    ])
    if (version !== generation) { return }
    if (!Array.isArray(list.data) || !Array.isArray(items.data) || !Array.isArray(dictionary.data)) {
      throw new Error('Invalid review list')
    }
    suggestions.value = list.data
    unresolved.value = items.data.filter(item => ['NO_MATCH', 'LOW_CONFIDENCE', 'FAILED'].includes(item.status) && !item.suggestedType)
    types.value = dictionary.data
    after.value = target.after
    itemAfter.value = target.itemAfter
    nextItemAfter.value = items.data.at(-1)?.scanId || target.itemAfter
    manualTypes.value = {}
    loadError.value = ''
    actionError.value = ''
  }
  catch (error) {
    const denied = isSessionAccessDenied(error)
    if (sessionInvalidated.value || jobId !== props.jobId || (version !== generation && !denied)) { return }
    request.abort()
    if (denied) { clear() }
    loadError.value = '审核队列读取失败，请刷新核对'
  }
  finally {
    if (version === generation) { loading.value = false; controller = undefined }
  }
}
function refresh() {
  if (!busy.value && !loading.value) { void load(true) }
}
async function review(row: ClassificationSuggestion, action: 'ACCEPT' | 'REJECT' | 'OVERRIDE') {
  if (sessionInvalidated.value || !canRead.value || !auth('classification:review') || blocked.value
    || !suggestions.value.includes(row) || row.reviewStatus !== 'PENDING') { return }
  const type = manualTypes.value[row.scanId]
  if (action === 'OVERRIDE' && (!auth('classification:override') || !types.value.some(item => item.value === type))) { return }
  const current = ++actionGeneration
  busy.value = true
  try {
    await reviewClassification(row.id, action, action === 'OVERRIDE' ? type : undefined)
    if (current === actionGeneration) { await load() }
  }
  catch (error) {
    failAction(current, error, '审核结果未确认，请刷新核对实际状态')
  }
  finally { if (current === actionGeneration) { busy.value = false } }
}
async function manual(row: OcrItem) {
  if (sessionInvalidated.value || !canRead.value || !auth('record:edit') || blocked.value || !unresolved.value.includes(row)) { return }
  const type = manualTypes.value[row.scanId]
  if (!types.value.some(item => item.value === type)) { return }
  const current = ++actionGeneration
  busy.value = true
  try {
    await updateImageType(row.scanId, { btype: type! }, true)
    if (current === actionGeneration) { unresolved.value = unresolved.value.filter(item => item.scanId !== row.scanId) }
  }
  catch (error) {
    failAction(current, error, '人工分类结果未确认，请刷新核对实际状态')
  }
  finally { if (current === actionGeneration) { busy.value = false } }
}
function nextPage() {
  if (blocked.value) { return }
  const target = { after: suggestions.value.at(-1)?.id || after.value, itemAfter: nextItemAfter.value }
  if (target.after === after.value && target.itemAfter === itemAfter.value) { return }
  void load(false, target)
}
function reviewStatus(row: ClassificationSuggestion) {
  if (row.autoStatus === 'APPLIED') { return { label: '已自动归类', tone: 'success' as const } }
  switch (row.reviewStatus) {
    case 'PENDING': return { label: '待审核', tone: 'warning' as const }
    case 'ACCEPTED': return { label: '已确认', tone: 'success' as const }
    case 'OVERRIDDEN': return { label: '已人工改类', tone: 'success' as const }
    case 'REJECTED': return { label: '已拒绝', tone: 'neutral' as const }
    case 'SUPERSEDED': return { label: '已被替代', tone: 'neutral' as const }
    default: return { label: row.reviewStatus || '未知', tone: 'neutral' as const }
  }
}
onMounted(() => void load(true))
watch(() => props.jobId, () => { clear(); void load(true) })
</script>

<template>
  <section v-if="canRead && !sessionInvalidated" v-loading="busy || loading">
    <h3>分类建议与待处理页面</h3>
    <el-alert v-if="loadError || actionError" :title="loadError || actionError" type="error" :closable="false" />
    <el-table :data="suggestions">
      <el-table-column v-bind="tableSequenceColumn()" />
      <el-table-column prop="scanId" label="影像 ID" />
      <el-table-column label="建议">
        <template #default="{ row }">
          {{ types.find(type => type.value === row.suggestedType)?.label || row.suggestedType }}
        </template>
      </el-table-column>
      <el-table-column prop="reasonCode" label="分类依据" />
      <el-table-column prop="ruleScore" label="规则分数" />
      <el-table-column label="状态">
        <template #default="{ row }">
          <MrrStatusTag v-bind="reviewStatus(row as ClassificationSuggestion)" />
        </template>
      </el-table-column>
      <el-table-column label="原图">
        <template #default="{ row }">
          <el-button link @click="focusOverlayTrigger($event); showImage(row.scanId)">
            核对原图
          </el-button>
        </template>
      </el-table-column>
      <el-table-column label="审核" min-width="210">
        <template #default="{ row }">
          <template v-if="row.reviewStatus === 'PENDING' && auth('classification:review')">
            <el-button :disabled="blocked" @click="review(row as ClassificationSuggestion, 'ACCEPT')">
              确认
            </el-button><el-button :disabled="blocked" @click="review(row as ClassificationSuggestion, 'REJECT')">
              拒绝
            </el-button><template v-if="auth('classification:override')">
              <el-select v-model="manualTypes[row.scanId]" :disabled="blocked" placeholder="人工类型">
                <el-option v-for="type in types" :key="type.value" :value="type.value" :label="type.label" />
              </el-select><el-button :disabled="blocked || manualTypes[row.scanId] === undefined" @click="review(row as ClassificationSuggestion, 'OVERRIDE')">
                人工改类
              </el-button>
            </template>
          </template>
        </template>
      </el-table-column>
    </el-table>
    <el-table :data="unresolved">
      <el-table-column v-bind="tableSequenceColumn()" />
      <el-table-column prop="scanId" label="需人工处理的影像 ID" />
      <el-table-column prop="status" label="原因" />
      <el-table-column label="原图">
        <template #default="{ row }">
          <el-button link @click="focusOverlayTrigger($event); showImage(row.scanId)">
            核对原图
          </el-button>
        </template>
      </el-table-column>
      <el-table-column label="人工分类">
        <template #default="{ row }">
          <template v-if="auth('record:edit')">
            <el-select v-model="manualTypes[row.scanId]" :disabled="blocked" placeholder="选择正式类型">
              <el-option v-for="type in types" :key="type.value" :value="type.value" :label="type.label" />
            </el-select><el-button :disabled="blocked || manualTypes[row.scanId] === undefined" @click="manual(row as OcrItem)">
              保存
            </el-button>
          </template>
        </template>
      </el-table-column>
    </el-table>
    <el-button :disabled="busy || loading" @click="refresh">
      返回首批 / 刷新
    </el-button>
    <el-button :disabled="blocked || (!suggestions.length && nextItemAfter === itemAfter)" @click="nextPage">
      下一批（最多 50 页）
    </el-button>
    <MrrScanContentDialog v-if="previewScan !== null" :scan-id="previewScan" @close="previewScan = null" />
  </section>
</template>
