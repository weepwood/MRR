<script setup lang="ts">
import MrrTooltip from '@/components/MrrTooltip/index.vue'
import { splitAdmissionTime } from '../utils/admission-time'

const props = defineProps<{
  value: string
  inRow?: boolean
  persistentHint?: boolean
}>()

const time = computed(() => splitAdmissionTime(props.value))
</script>

<template>
  <MrrTooltip v-if="time.detail" :key="time.detail" :content="time.detail" :placement="inRow ? 'top-start' : 'top'" :enterable="false" :persistent="false">
    <span class="admission-date has-time" :class="{ 'persistent-hint': persistentHint }" :aria-label="time.detail" :tabindex="inRow ? undefined : 0">{{ time.date }}</span>
  </MrrTooltip>
  <span v-else class="admission-date">{{ time.date || '日期未知' }}</span>
</template>

<style scoped>
.admission-date {
  white-space: nowrap;
}

.has-time {
  cursor: help;
}

.has-time:hover,
.persistent-hint {
  text-decoration: underline dashed;
  text-decoration-thickness: 1px;
  text-underline-offset: 3px;
}

.persistent-hint:not(:hover) {
  text-decoration-color: var(--mrr-border-strong);
}

@supports (color: color-mix(in srgb, white, black)) {
  .persistent-hint:not(:hover) {
    text-decoration-color: color-mix(in srgb, currentcolor 32%, transparent);
  }
}
</style>
