<script setup lang="ts">
import type { PatientInfo } from '../types'

defineOptions({ name: 'PatientCard' })

const props = defineProps<{
  patient?: PatientInfo
  sjh?: string
  loading?: boolean
}>()

const showShelfNumber = ref(false)

const fields = computed(() => [
  { key: 'name', label: '姓名', value: props.patient?.name || '-' },
  {
    key: 'record-number',
    label: showShelfNumber.value ? '上架号' : '病案号',
    value: showShelfNumber.value ? props.sjh || '-' : props.patient?.bah || '-',
    switchable: true,
  },
  { key: 'department', label: '科室', value: props.patient?.department || '-' },
  { key: 'admission-time', label: '入院时间', value: props.patient?.admissionTime || '-' },
])

function toggleRecordNumber() {
  showShelfNumber.value = !showShelfNumber.value
}
</script>

<template>
  <section v-if="props.patient || loading" v-loading="loading" class="patient-card">
    <div class="patient-card-body">
      <div v-for="field in fields" :key="field.key" class="patient-field" :class="`patient-field--${field.key}`">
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
        <span
          :key="field.switchable ? (showShelfNumber ? 'sjh' : 'bah') : field.key"
          class="field-value"
          :class="{ 'mrr-content-enter': field.switchable }"
          :title="field.value"
        >
          {{ field.value }}
        </span>
      </div>
    </div>
  </section>
</template>

<style scoped>
.patient-card {
  padding: var(--mrr-space-3);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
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

.field-label {
  font-size: var(--mrr-font-size-xs);
  font-weight: 500;
  line-height: 1.5;
  color: var(--mrr-muted-foreground);
}

.field-label--switchable {
  display: inline-flex;
  gap: 3px;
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
  color: var(--el-color-primary);
}

.field-label--switchable:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 2px;
}

.field-switch-icon {
  transform-origin: center;
  transition: transform var(--mrr-motion-move) var(--mrr-ease-out);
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
  overflow: hidden;
  text-overflow: ellipsis;
  font-size: var(--mrr-font-size-md);
  font-weight: 400;
  line-height: 1.5;
  color: var(--text-primary);
  overflow-wrap: anywhere;
  white-space: normal;
}

.patient-field--name .field-value {
  font-weight: var(--mrr-font-weight-heading);
}

.patient-field--record-number .field-value {
  font-family: var(--mrr-font-mono);
  font-variant-numeric: tabular-nums;
}

.patient-field--admission-time .field-value {
  font-variant-numeric: tabular-nums;
}
</style>
