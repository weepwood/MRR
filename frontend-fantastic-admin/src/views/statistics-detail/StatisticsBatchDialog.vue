<script setup lang="ts">
import type { InputInstance } from 'element-plus'
import type { BatchField } from './batch-query'
import type { StatisticsBatchItem } from '@/api/modules/statistics'
import { computed, ref, watch } from 'vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import { batchField, detectBatchField, parseStatisticsBatch } from './batch-query'

const props = defineProps<{ batch?: StatisticsBatchItem[] }>()
const emit = defineEmits<{ apply: [items: StatisticsBatchItem[]] }>()
const open = defineModel<boolean>({ required: true })
const input = ref<InputInstance>()
const field = ref<BatchField>('sjh')
const text = ref('')
const options = [
  { label: '上架号', value: 'sjh' },
  { label: '病案号', value: 'bah' },
  { label: '两列配对', value: 'pair' },
]
const examples = {
  sjh: '90000001\n90000002',
  bah: '26070000\n26070001',
  pair: '26070000\t90000001\n26070001\t90000003',
}

watch(open, (visible) => {
  const items = visible ? props.batch : undefined
  field.value = batchField(items?.[0])
  text.value = items?.map(item => [item.bah, item.sjh].filter(Boolean).join('\t')).join('\n') ?? ''
}, { flush: 'sync' })

function detectColumns(value: string) {
  field.value = detectBatchField(value) ?? field.value
}

const parsed = computed(() => {
  try {
    return { ...parseStatisticsBatch(text.value, field.value), error: '' }
  }
  catch (error) {
    return { items: [], duplicates: 0, error: (error as Error).message }
  }
})

function apply() {
  if (!parsed.value.items.length || !open.value) { return }
  emit('apply', parsed.value.items)
  open.value = false
}
</script>

<template>
  <MrrDialog
    v-model="open" title="批量查询" width="min(540px, calc(100% - 24px))"
    :close-on-click-overlay="false" @opened="input?.focus()"
  >
    <div class="batch-input">
      <el-segmented v-model="field" block :options="options" aria-label="查询方式" />
      <label for="detail-batch-codes">
        {{ field === 'pair' ? '从 Excel 粘贴两列，左边病案号，右边上架号' : '每行一个编号，可直接从 Excel 粘贴' }}
      </label>
      <el-input
        id="detail-batch-codes" ref="input" v-model="text" type="textarea" :rows="6" resize="none"
        autocomplete="off" aria-label="查档编号" :spellcheck="false" :placeholder="examples[field]"
        @input="detectColumns" @keydown.ctrl.enter.prevent="apply" @keydown.meta.enter.prevent="apply"
      />
      <span v-if="parsed.error" role="alert" class="batch-error">{{ parsed.error }}</span>
      <span v-else role="status" class="batch-count">
        {{ parsed.items.length ? `已识别 ${parsed.items.length} 项` : '最多 200 项' }}
        <template v-if="parsed.duplicates"> · 已合并 {{ parsed.duplicates }} 行重复编号</template>
        · 精确匹配，保留前导零
      </span>
    </div>
    <template #footer>
      <el-button @click="open = false">
        取消
      </el-button>
      <el-button type="primary" :disabled="!parsed.items.length" :auto-insert-space="false" @click="apply">
        查询
      </el-button>
    </template>
  </MrrDialog>
</template>

<style scoped>
.batch-input {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-3);
}

.batch-count {
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.batch-error {
  color: var(--el-color-danger);
}
</style>
