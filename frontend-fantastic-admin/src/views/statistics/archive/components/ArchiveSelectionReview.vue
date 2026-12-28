<script setup lang="ts">
import type { GalleryImage } from '../types'
import { CircleMinus } from 'lucide-vue-next'
import { computed, nextTick, ref, useId, watch } from 'vue'
import MrrDialog from '@/components/MrrDialog/index.vue'
import MrrTooltip from '@/components/MrrTooltip/index.vue'
import { getTypeLabel } from '../constants'

const props = defineProps<{
  images: GalleryImage[]
  currentImage: GalleryImage | null
  isSelected: (image: GalleryImage) => boolean
  selectedType: number | 'all'
  showTypeCode: boolean
  exportRunning: boolean
}>()
const emit = defineEmits<{ jump: [image: GalleryImage], remove: [image: GalleryImage], returnToReader: [] }>()
const open = defineModel<boolean>({ required: true })
const list = ref<HTMLElement>()
const detailId = useId()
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
    const index = rows.value.findIndex(row => row.image === props.currentImage)
    page.value = index < 0 ? 1 : Math.floor(index / pageSize) + 1
  }
})
watch(page, () => { if (list.value) { list.value.scrollTop = 0 } })

function revealCurrent() {
  const container = list.value
  if (!container) { return }
  const current = container.querySelector('.is-current')
  container.scrollTop = current
    ? container.scrollTop + current.getBoundingClientRect().top - container.getBoundingClientRect().top
    : 0
}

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
  if (returnToReader) { emit('returnToReader') }
}
</script>

<template>
  <MrrDialog v-model="open" title="已选影像" width="min(480px, 94vw)" :footer="false" @opened="revealCurrent" @closed="onClosed">
    <template #header>
      <div class="review-heading">
        <h2 class="mrr-overlay-title">
          已选影像
        </h2>
        <span class="review-count" role="status">{{ rows.length }} 张</span>
      </div>
    </template>
    <p class="review-summary">
      按原档顺序排列，点击条目定位<span v-if="selectedType !== 'all'">。跨分类定位时显示全部影像</span>
    </p>
    <p v-if="exportRunning" class="review-summary review-warning" role="status">
      修改选页将停止本次导出
    </p>
    <ol ref="list" class="review-items archive-scroll-region" :start="(page - 1) * pageSize + 1">
      <li v-for="({ image, position }, index) in visible" :key="position" :class="{ 'is-current': image === currentImage }">
        <button
          type="button" class="review-jump" :aria-label="`定位原档第 ${position} 张`"
          :aria-current="image === currentImage ? 'true' : undefined"
          :aria-describedby="`${detailId}-${position}`" @click="locate(image)"
        >
          <span class="review-position">第 {{ position }} 张</span>
          <span :id="`${detailId}-${position}`" class="review-detail">
            <strong>{{ getTypeLabel(image.btype, showTypeCode) }}</strong>
            <span v-if="image.pages != null" class="review-page">P{{ image.pages }}</span>
            <span v-if="image === currentImage" class="review-current">当前</span>
            <span v-else-if="selectedType !== 'all' && Number(image.btype) !== selectedType" class="sr-only">其他分类，定位后显示全部影像</span>
          </span>
        </button>
        <MrrTooltip content="取消勾选" placement="left" :enterable="false">
          <button type="button" class="remove-selection" :aria-label="`取消勾选原档第 ${position} 张`" @click="remove(image, index)">
            <CircleMinus :size="17" aria-hidden="true" />
          </button>
        </MrrTooltip>
      </li>
    </ol>
    <el-pagination v-if="rows.length > pageSize" v-model:current-page="page" size="small" layout="prev, pager, next" :pager-count="5" :page-size="pageSize" :total="rows.length" />
  </MrrDialog>
</template>

<style scoped>
.review-heading,
.review-items li,
.review-jump,
.review-detail {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
}

.review-count,
.review-current {
  padding: 0 var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  line-height: var(--mrr-space-5);
  color: var(--mrr-tone-primary-ink);
  white-space: nowrap;
  background: var(--mrr-tone-primary-soft);
  border-radius: var(--mrr-radius-sm);
}

.review-summary {
  margin: 0 0 var(--mrr-space-2);
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}

.review-warning {
  color: var(--mrr-tone-warning-ink);
}

.review-items {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: var(--mrr-space-2);
  max-height: min(58vh, 440px);
  padding: 0;
  margin: 0;
  overflow-y: auto;
  list-style: none;
}

.review-items + .el-pagination {
  margin-top: var(--mrr-space-3);
}

.review-items li {
  padding-right: var(--mrr-space-1);
  border-radius: var(--mrr-radius-md);
}

.review-items li:hover {
  background: var(--mrr-muted);
}

.review-items li.is-current {
  background: var(--mrr-tone-primary-soft);
}

.review-jump {
  flex: 1;
  min-width: 0;
  min-height: 44px;
  padding: var(--mrr-space-2) 0 var(--mrr-space-2) var(--mrr-space-3);
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
  color: var(--text-primary);
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-radius-md);
}

.review-jump:focus-visible,
.remove-selection:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: -2px;
}

.review-jump:hover strong,
.is-current .review-position {
  color: var(--mrr-tone-primary-ink);
}

.review-position,
.review-page {
  font-size: var(--mrr-font-size-xs);
  color: var(--text-secondary);
}

.review-position {
  flex: none;
  min-width: 5em;
  white-space: nowrap;
}

.review-detail {
  flex-wrap: wrap;
  row-gap: var(--mrr-space-1);
  min-width: 0;
  overflow-wrap: anywhere;
}

.review-detail strong {
  font-weight: 600;
}

.review-current {
  background: var(--mrr-card);
}

.remove-selection {
  display: inline-grid;
  flex: none;
  place-items: center;
  width: var(--mrr-space-8);
  height: var(--mrr-space-8);
  padding: 0;
  color: var(--mrr-muted-foreground);
  cursor: pointer;
  background: transparent;
  border: 0;
  border-radius: var(--mrr-control-radius);
  transition: color var(--mrr-motion-feedback) var(--mrr-ease-out), background-color var(--mrr-motion-feedback) var(--mrr-ease-out);
}

.remove-selection:hover,
.remove-selection:focus-visible {
  color: var(--mrr-tone-primary-ink);
  background: var(--mrr-card);
}
</style>
