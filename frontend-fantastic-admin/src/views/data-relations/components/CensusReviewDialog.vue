<script setup lang="ts">
import type { CensusReviewAction, CensusReviewContext, CensusReviewEvent, CensusReviewTarget } from '@/api/modules/census'
import { decideCensusReview, getCensusReview } from '@/api/modules/census'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrStatusTag from '@/components/MrrStatusTag/index.vue'
import { formatDateTime } from '@/utils/display-format'
import { getRequestErrorMessage } from '@/utils/request-error-message'
import { hasPermission } from '@/utils/session'
import { isSessionAccessDenied } from '@/utils/session-access-denied'

const props = defineProps<{ target: CensusReviewTarget }>()
const emit = defineEmits<{ close: [], denied: [] }>()
const open = computed({ get: () => true, set: (value: boolean) => { if (!value) { emit('close') } } })
const allowed = computed(() => hasPermission('system:manage') && hasPermission('record:manage'))
const context = ref<CensusReviewContext>()
const events = ref<CensusReviewEvent[]>([])
const loading = ref(false)
const saving = ref(false)
const errorText = ref('')
const labels = { OPEN: '待核实', CONFIRMED: '已确认历史观测', DEFERRED: '已暂缓' }
const tone = computed(() => context.value?.status === 'CONFIRMED' ? 'info' : context.value?.status === 'DEFERRED' ? 'warning' : 'neutral')
const writable = computed(() => allowed.value && context.value?.writable && context.value.reviewable && !loading.value && !saving.value)
let generation = 0
let controller: AbortController | undefined

function invalidate() {
  generation++
  controller?.abort()
  context.value = undefined
  events.value = []
  loading.value = false
  saving.value = false
  errorText.value = ''
}
function failure(error: unknown) {
  if (isSessionAccessDenied(error)) {
    invalidate()
    emit('denied')
    return
  }
  errorText.value = getRequestErrorMessage(error)
}
async function load(append = false, preserveError = false) {
  if (!allowed.value || loading.value) { return }
  const before = append ? context.value?.nextBefore : 0
  if (before == null) { return }
  const current = ++generation
  controller?.abort()
  controller = new AbortController()
  loading.value = true
  if (!preserveError) { errorText.value = '' }
  if (!append) { context.value = undefined; events.value = [] }
  try {
    const { data } = await getCensusReview(props.target, before, controller.signal)
    if (current !== generation || !allowed.value) { return }
    if (!data || !Array.isArray(data.events)) { throw new Error('复核结果不可用') }
    if (append && context.value?.revision !== data.revision) {
      // A new event arrived while browsing old history; reload the first page.
      loading.value = false
      await load(false)
      return
    }
    context.value = data
    events.value = append ? [...events.value, ...data.events] : data.events
  }
  catch (error) {
    if (current !== generation) { return }
    context.value = undefined
    events.value = []
    failure(error)
  }
  finally { if (current === generation) { loading.value = false } }
}
async function decide(action: CensusReviewAction) {
  if (!writable.value || !context.value) { return }
  const current = generation
  const revision = context.value.revision
  saving.value = true
  errorText.value = ''
  try {
    const { data } = await decideCensusReview(props.target, revision, action)
    if (current !== generation || !allowed.value) { return }
    if (!data) { throw new Error('复核结果不可用') }
  }
  catch (error) {
    if (current !== generation) { return }
    failure(error)
  }
  finally {
    if (current === generation && allowed.value) {
      // Always read the committed state, even after a conflict or uncertain response.
      await load(false, true)
      saving.value = false
    }
  }
}
watch([allowed, () => useUserStore().token], () => { invalidate(); emit('close') }, { flush: 'sync' })
onMounted(() => { void load() })
onBeforeUnmount(invalidate)
</script>

<template>
  <MrrDialog v-model="open" title="历史异常复核" sizing="detail" width="620px" :closable="!saving" :close-on-click-overlay="false" :close-on-press-escape="!saving">
    <div class="review-content">
      <div class="review-identity">
        <span>任务 #{{ target.job }}</span>
        <strong>{{ target.kind === 'SCAN' ? '影像 ID' : '上架号' }} {{ target.entity }}</strong>
      </div>
      <el-alert title="仅确认本次历史观测，不代表当前缺失、已修复或授权修改病案。" type="info" :closable="false" />
      <el-alert v-if="errorText" :title="errorText" type="error" :closable="false" />
      <div v-loading="loading" class="review-history" :aria-busy="loading">
        <template v-if="context">
          <div class="review-state">
            <MrrStatusTag :label="labels[context.status]" :tone="tone" />
            <span>版本 {{ context.revision }}</span>
          </div>
          <p v-if="!context.reviewable">
            此观测无待复核信号，不需要人工确认。
          </p>
          <p v-else-if="!context.writable">
            复核写入已关闭或系统只读，仍可查看历史。
          </p>
          <h3>复核历史</h3>
          <p v-if="!events.length">
            暂无人工决策
          </p>
          <el-timeline v-else>
            <el-timeline-item v-for="event in events" :key="event.revision" :timestamp="formatDateTime(event.occurredAt)">
              <strong>{{ labels[event.status] }}</strong>
              <div class="review-meta">
                版本 {{ event.revision }} · 操作者 ID {{ event.actorId }}
              </div>
            </el-timeline-item>
          </el-timeline>
          <el-button v-if="context.nextBefore != null" :disabled="loading || saving" @click="load(true)">
            更早记录
          </el-button>
        </template>
        <el-button v-else-if="!loading" :disabled="saving" @click="load()">
          重新读取
        </el-button>
      </div>
    </div>
    <template #footer>
      <el-button :disabled="saving" @click="emit('close')">
        关闭
      </el-button>
      <template v-if="context?.status === 'OPEN'">
        <el-button :disabled="!writable" @click="decide('DEFER')">
          暂缓处理
        </el-button>
        <el-button type="primary" :disabled="!writable" :loading="saving" @click="decide('CONFIRM')">
          确认历史异常
        </el-button>
      </template>
      <el-button v-else-if="context" type="primary" :disabled="!writable" :loading="saving" @click="decide('REOPEN')">
        重新核实
      </el-button>
    </template>
  </MrrDialog>
</template>

<style scoped>
.review-content,
.review-history {
  display: grid;
  gap: var(--mrr-space-3);
  min-width: 0;
}

.review-identity,
.review-state {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: center;
}

.review-meta,
.review-state > span {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>
