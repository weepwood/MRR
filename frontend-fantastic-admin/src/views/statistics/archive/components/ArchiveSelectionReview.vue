<script setup lang="ts">
import type { GalleryImage } from '../types'
import { computed, nextTick, ref, watch } from 'vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import { getTypeLabel } from '../constants'
import { focusReadingSurface } from '../utils/reader-focus'

const props = defineProps<{
  images: GalleryImage[]
  isSelected: (image: GalleryImage) => boolean
  selectedType: number | 'all'
  showTypeCode: boolean
  exportRunning: boolean
}>()
const emit = defineEmits<{ jump: [image: GalleryImage], remove: [image: GalleryImage] }>()
const open = defineModel<boolean>({ required: true })
const list = ref<HTMLElement>()
const page = ref(1)
const pageSize = 20
const rows = computed(() => props.images
  .map((image, index) => ({ image, position: index + 1 }))
  .filter(row => props.isSelected(row.image)))
const visible = computed(() => rows.value.slice((page.value - 1) * pageSize, page.value * pageSize))
let returnToReader = false

watch(open, (value) => {
  if (value) {
    returnToReader = false
    page.value = 1
  }
})
watch(page, () => { if (list.value) { list.value.scrollTop = 0 } })

function locate(image: GalleryImage) {
  returnToReader = true
  emit('jump', image)
  open.value = false
}

async function remove(image: GalleryImage, index: number) {
  emit('remove', image)
  await nextTick()
  if (!rows.value.length) {
    returnToReader = true
    open.value = false
    return
  }
  page.value = Math.min(page.value, Math.ceil(rows.value.length / pageSize))
  await nextTick()
  const buttons = list.value?.querySelectorAll<HTMLButtonElement>('.remove-selection')
  buttons?.[Math.min(index, buttons.length - 1)]?.focus()
}

function onClosed() {
  if (!returnToReader) { return }
  const reader = document.querySelector<HTMLElement>('.archive-page .preview-panel, .archive-page .archive-wall')
  if (reader) { focusReadingSurface(reader) }
}
</script>

<template>
  <MrrDialog v-model="open" title="已选影像" width="min(480px, 94vw)" :footer="false" @closed="onClosed">
    <p class="review-summary" role="status">
      共 {{ rows.length }} 张，按原档顺序排列。点击定位，跨分类时显示全部。
    </p>
    <p v-if="exportRunning" class="review-summary" role="status">
      修改选页将停止本次导出
    </p>
    <ol ref="list" class="review-items archive-scroll-region" :start="(page - 1) * pageSize + 1">
      <li v-for="({ image, position }, index) in visible" :key="position">
        <button type="button" class="review-jump" :aria-label="`定位原档第 ${position} 张`" @click="locate(image)">
          <strong>第 {{ position }} 张</strong>
          <span v-if="image.pages != null">P{{ image.pages }}</span>
          <span>{{ getTypeLabel(image.btype, showTypeCode) }}</span>
          <span v-if="selectedType !== 'all' && Number(image.btype) !== selectedType" class="other-type">其他分类</span>
        </button>
        <el-button text size="small" class="remove-selection" :aria-label="`取消勾选原档第 ${position} 张`" @click="remove(image, index)">
          取消勾选
        </el-button>
      </li>
    </ol>
    <el-pagination v-if="rows.length > pageSize" v-model:current-page="page" size="small" layout="prev, pager, next" :pager-count="5" :page-size="pageSize" :total="rows.length" />
  </MrrDialog>
</template>

<style scoped>
.review-summary {
  margin: 0 0 var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}

.review-items {
  max-height: min(52vh, 440px);
  padding: 0;
  margin: 0 0 var(--mrr-space-2);
  overflow-y: auto;
  list-style: none;
}

.review-items li,
.review-jump {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
}

.review-items li {
  border-bottom: 1px solid var(--divider);
}

.review-jump {
  flex: 1;
  flex-wrap: wrap;
  min-width: 0;
  padding: var(--mrr-space-3) var(--mrr-space-1);
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
  color: var(--text-primary);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-radius-md);
}

.review-jump:hover,
.review-jump:focus-visible {
  outline-offset: -2px;
  background: var(--surface-muted);
}

.review-jump strong {
  color: var(--el-color-primary);
}

.other-type {
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}
</style>
