<script setup lang="ts">
import { computed } from 'vue'
import { admissionDifference } from '@/utils/patient-source'

const props = defineProps<{ date?: string | null, time?: string | null }>()
const difference = computed(() => admissionDifference(props.date, props.time))
</script>

<template>
  <span>{{ date }}</span>
  <MrrStatusTag
    v-if="difference"
    class="ml-1"
    tone="warning"
    :label="difference"
    title="入院日期与入院时间不同，统计按入院日期，请核对原始登记"
  />
</template>
