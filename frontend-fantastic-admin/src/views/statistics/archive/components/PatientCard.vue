<script setup lang="ts">
import type { PatientInfo, PatientReadState } from '../types'
import { useResizeObserver } from '@vueuse/core'
import MrrInfoTip from '@/components/MrrInfoTip/index.vue'
import { admissionTimeText } from '../utils/admission-time'
import ArchiveAdmissionDate from './ArchiveAdmissionDate.vue'

defineOptions({ name: 'PatientCard' })

const props = defineProps<{
  patient?: PatientInfo
  sjh?: string
  loading?: boolean
  switching?: boolean
  compact?: boolean
  readState?: PatientReadState
}>()

const showShelfNumber = ref(false)

const stateMessage = computed(() => {
  if (props.loading) { return '' }
  switch (props.readState) {
    case 'legacy': return '历史病案号匹配，住院关联未确认'
    case 'unlinked': return '尚无患者外键关联'
    case 'review': return '住院关系待核实，暂不展示患者信息'
    case 'unavailable': return '患者信息暂不可用'
    case 'restricted': return '当前账号无患者信息读取权限'
    default: return ''
  }
})

const fields = computed(() => [
  { key: 'name', label: '姓名', value: props.patient?.name || '-' },
  {
    key: 'record-number',
    label: showShelfNumber.value ? '上架号' : '病案号',
    value: showShelfNumber.value ? props.sjh || '-' : props.patient?.bah || '-',
    switchable: true,
  },
  { key: 'department', label: '科室', value: props.patient?.department || '-' },
  { key: 'admission-time', label: '入院时间', value: admissionTimeText(props.patient) || '-' },
])

const fieldGrid = ref<HTMLElement>()
const clipped = shallowRef<string[]>([])

// 紧凑卡片按提示按钮出现前的可用宽度判断，避免切到较短内容后仍保留省略号。
function checkClipping() {
  if (!fieldGrid.value) { return }
  const values = fieldGrid.value.querySelectorAll<HTMLElement>('.field-value')
  clipped.value = Array.from(values)
    .filter((el) => {
      const width = props.compact && el.parentElement
        ? el.parentElement.getBoundingClientRect().right - el.getBoundingClientRect().left
        : el.clientWidth
      return el.scrollHeight > el.clientHeight + 1 || el.scrollWidth > width + 1
    })
    .map(el => el.dataset.field!)
}

useResizeObserver(fieldGrid, checkClipping)
watch([fields, () => props.compact], checkClipping, { flush: 'post' })

function toggleRecordNumber() {
  showShelfNumber.value = !showShelfNumber.value
}
</script>

<template>
  <section v-if="props.patient || loading || stateMessage || switching" v-loading="loading" class="patient-card" :class="{ 'patient-card--compact': compact }" :aria-busy="switching">
    <div v-if="props.patient || loading || switching" ref="fieldGrid" class="patient-card-body">
      <div v-for="field in fields" :key="field.key" class="patient-field" :class="`patient-field--${field.key}`">
        <div class="field-heading">
          <button
            v-if="field.switchable"
            type="button"
            class="field-label field-label--switchable"
            :title="`点击切换为${showShelfNumber ? '病案号' : '上架号'}`"
            @click="toggleRecordNumber"
          >
            {{ field.label }}
            <FaIcon
              name="i-lucide:repeat"
              class="field-switch-icon"
              :class="{ 'is-switched': showShelfNumber }"
            />
          </button>
          <span v-else class="field-label">{{ field.label }}</span>
          <MrrInfoTip
            v-if="clipped.includes(field.key)" :key="field.value"
            :label="`查看完整${field.label}`" :content="field.value" placement="top"
          />
        </div>
        <span
          :key="field.switchable ? (showShelfNumber ? 'sjh' : 'bah') : field.key"
          class="field-value"
          :data-field="field.key"
          :class="{ 'mrr-content-enter': field.switchable, 'is-clipped': clipped.includes(field.key) }"
          :title="field.key === 'admission-time' ? undefined : field.value"
        >
          <ArchiveAdmissionDate v-if="field.key === 'admission-time'" :value="field.value" />
          <template v-else>{{ field.value }}</template>
        </span>
      </div>
    </div>
    <p v-if="stateMessage" class="patient-read-note" :class="{ 'patient-read-note--with-fields': !!props.patient }" role="status">
      {{ stateMessage }}
    </p>
  </section>
</template>

<style scoped>
.patient-card {
  min-width: 0;
  padding: var(--mrr-space-3);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
}

.patient-read-note {
  margin: 0;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
  color: var(--mrr-muted-foreground);
}

.patient-read-note--with-fields {
  margin-top: var(--mrr-space-2);
}

.patient-card-body {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--mrr-space-3) var(--mrr-space-4);
}

.patient-field {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.field-heading {
  display: flex;
  gap: var(--mrr-space-1);
  align-items: center;
  height: 1.5em;
  font-size: var(--mrr-font-size-xs);
}

.field-label {
  font-size: var(--mrr-font-size-xs);
  font-weight: 500;
  line-height: 1.5;
  color: var(--mrr-muted-foreground);
}

.field-label--switchable {
  display: inline-flex;
  gap: var(--mrr-space-1);
  align-items: center;
  width: max-content;
  padding: 0;
  cursor: pointer;
  background: transparent;
  border: 0;
  transition: color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.field-label--switchable:hover,
.field-label--switchable:focus-visible {
  color: var(--mrr-tone-primary-ink);
}

.field-label--switchable:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 2px;
}

.field-switch-icon {
  transform-origin: center;
  transition: transform var(--mrr-motion-move) var(--mrr-ease-switch);
}

.field-switch-icon.is-switched {
  transform: rotate(180deg);
}

.field-label--switchable:active .field-switch-icon {
  transform: scale(0.9) rotate(180deg);
}

.field-label--switchable:active .field-switch-icon:not(.is-switched) {
  transform: var(--mrr-motion-decor, scale(0.9));
}

.field-value {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  overflow: hidden;
  text-overflow: ellipsis;
  -webkit-line-clamp: 2;
  font-size: var(--mrr-font-size-md);
  font-weight: 400;
  line-height: 1.5;
  color: var(--text-primary);
  overflow-wrap: anywhere;
  white-space: normal;
}

.patient-field--record-number .field-value {
  font-family: var(--mrr-font-mono);
  font-variant-numeric: tabular-nums;
  animation-timing-function: var(--mrr-ease-switch);
}

.patient-field--admission-time .field-value {
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
}

.patient-card--compact .patient-card-body {
  grid-template-columns: minmax(0, 1fr) minmax(0, 1.12fr);
  gap: var(--mrr-space-2) var(--mrr-space-3);
}

.patient-card--compact .patient-field {
  position: relative;
  flex-direction: row;
  gap: var(--mrr-space-2);
  align-items: center;
}

/* 切换图标前后平分标签间距，编号与下行的日期从同一位置起排。 */
.patient-card--compact .patient-field--record-number {
  gap: var(--mrr-space-1);
}

.patient-card--compact .field-heading {
  flex: none;
}

.patient-card--compact .field-heading :deep(.mrr-info-tip-wrap) {
  position: absolute;
  inset-inline-end: 0;
}

.patient-card--compact .field-value.is-clipped {
  margin-inline-end: var(--mrr-space-6);
}

.patient-card--compact .field-value {
  display: block;
  min-width: 0;
  font-size: var(--mrr-font-size-md);
  white-space: nowrap;
}
</style>
