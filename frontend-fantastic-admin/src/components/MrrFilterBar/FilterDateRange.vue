<script setup lang="ts">
import { useId } from 'vue'
import { rangePickerPopperOptions } from '@/ui/provider/picker-options'

defineProps<{
  label: string
  withTime?: boolean
  hint?: string
}>()
const range = defineModel<string[] | null>({ required: true })
const base = useId()
const startId = `${base}-start`
const endId = `${base}-end`
const dateTimeFormat = 'YYYY-MM-DD HH:mm:ss'
</script>

<template>
  <el-date-picker
    :id="[startId, endId]"
    v-model="range"
    :class="withTime ? { 'has-time-range': range?.length === 2 } : 'mrr-filter-field--range'"
    :type="withTime ? 'datetimerange' : 'daterange'"
    :popper-options="rangePickerPopperOptions"
    :format="withTime ? dateTimeFormat : 'YYYY-MM-DD'"
    :value-format="withTime ? dateTimeFormat : 'YYYY-MM-DD'"
    :start-placeholder="withTime ? '开始时间' : '开始日期'"
    :end-placeholder="withTime ? '结束时间' : '结束日期'"
  >
    <!-- 范围模式会将同一个 aria-label 传给两端。用原生标签分别命名，保留组件自己的输入、定位与清除。 -->
    <template #range-separator>
      <label :for="startId" :class="withTime ? 'sr-only' : 'mrr-filter-prefix'">
        <template v-if="!withTime">{{ label }}</template>
        <span class="sr-only">开始{{ hint }}</span>
      </label>
      <span class="el-range-separator">至</span>
      <label :for="endId" class="sr-only">{{ label }}结束{{ hint }}</label>
    </template>
  </el-date-picker>
</template>
