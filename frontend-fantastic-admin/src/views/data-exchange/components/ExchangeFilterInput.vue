<script setup lang="ts">
import { useId } from 'vue'

defineProps<{
  label: string
  searchPlaceholder?: string
}>()
const value = defineModel<string>()
const id = useId()
</script>

<template>
  <el-input
    :id="id"
    v-model="value"
    :class="searchPlaceholder ? 'mrr-filter-field--keyword' : 'mrr-filter-field--code'"
    :aria-label="label"
    :placeholder="searchPlaceholder"
    clearable
  >
    <template #prefix>
      <FaIcon v-if="searchPlaceholder" name="i-lucide:search" aria-hidden="true" />
      <label v-else :for="id" class="mrr-filter-prefix">{{ label }}</label>
    </template>
  </el-input>
</template>
