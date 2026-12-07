<script setup lang="ts">
import type { GalleryImage } from '../types'
import { ArrowLeft, ArrowRight } from 'lucide-vue-next'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { actionDialog } from '@/ui/components/ActionDialog'
import { getTypeLabel, TYPE_OPTIONS } from '../constants'
import { businessToolbarLift } from '../utils/floating-toolbar'
import { restoreReaderFocusAfterPointer } from '../utils/reader-focus'

defineOptions({ name: 'PreviewActionBar' })

const props = withDefaults(defineProps<{
  image: GalleryImage | null
  index: number
  total: number
  isSelected?: boolean
  showSelectionStatus?: boolean
  savingType?: boolean
  showTypeCode?: boolean
}>(), {
  showTypeCode: false,
  isSelected: false,
  showSelectionStatus: true,
  savingType: false,
})

const emit = defineEmits<{
  saveType: [image: GalleryImage, type: number]
  navigate: [delta: number]
  toggle: []
}>()

function navigate(delta: number, event: MouseEvent) {
  emit('navigate', delta)
  restoreReaderFocusAfterPointer(event)
}

function toggle(event: MouseEvent) {
  emit('toggle')
  restoreReaderFocusAfterPointer(event)
}

const businessBar = ref<HTMLElement | null>(null)
const toolbarLift = ref(0)
let sizeObserver: ResizeObserver | undefined
function updateToolbarLift() {
  const el = businessBar.value
  const reader = document.querySelector<HTMLElement>('.el-image-viewer__wrapper .mrr-floating-viewer-toolbar')
  if (!el || !reader) { toolbarLift.value = 0; return }
  const host = reader.closest<HTMLElement>('.el-image-viewer__wrapper')
  if (!host) { toolbarLift.value = 0; return }
  const inset = window.innerWidth <= 720 ? 8 : 16
  const rect = el.getBoundingClientRect()
  const bottom = window.innerHeight - inset
  toolbarLift.value = businessToolbarLift({
    left: reader.offsetLeft,
    right: reader.offsetLeft + reader.offsetWidth,
    top: reader.offsetTop,
    bottom: reader.offsetTop + reader.offsetHeight,
  }, {
    left: rect.left,
    right: rect.right,
    top: bottom - el.offsetHeight,
    bottom,
  }, inset)
}
onMounted(() => {
  document.addEventListener('mrr-toolbar-position', updateToolbarLift)
  window.addEventListener('resize', updateToolbarLift)
  if (typeof ResizeObserver !== 'undefined' && businessBar.value) {
    sizeObserver = new ResizeObserver(updateToolbarLift)
    sizeObserver.observe(businessBar.value)
  }
  updateToolbarLift()
})
onBeforeUnmount(() => {
  document.removeEventListener('mrr-toolbar-position', updateToolbarLift)
  window.removeEventListener('resize', updateToolbarLift)
  sizeObserver?.disconnect()
})

const pendingType = ref(0)

const currentType = computed(() => Number(props.image?.btype || 0))

async function confirmType() {
  const image = props.image
  const type = pendingType.value
  if (!image || type === currentType.value) {
    return
  }
  const label = getTypeLabel(type, props.showTypeCode)
  try {
    await actionDialog.confirm(
      `确认将第 ${props.index + 1} 张影像的分类切换为“${label}”吗？`,
      '确认分类变更',
      { confirmButtonText: '确认切换', cancelButtonText: '取消', type: 'warning' },
    )
    emit('saveType', image, type)
  }
  catch {
    pendingType.value = currentType.value
  }
}

watch(() => props.image, () => {
  pendingType.value = currentType.value
}, { immediate: true })
</script>

<template>
  <div ref="businessBar" class="preview-toolbar" :style="{ '--viewer-toolbar-lift': `${toolbarLift}px` }" :class="{ 'preview-toolbar--navigation-only': !props.showSelectionStatus }">
    <el-select
      v-model="pendingType"
      class="preview-type-select"
      popper-class="preview-type-popper"
      aria-label="影像分类"
      :loading="props.savingType"
      size="small"
      @change="confirmType"
    >
      <el-option v-for="item in TYPE_OPTIONS" :key="item.value" :label="getTypeLabel(item.value, props.showTypeCode)" :value="item.value" />
    </el-select>

    <div
      class="preview-controls"
      :class="{ 'preview-controls--navigation-only': !props.showSelectionStatus }"
    >
      <div class="page-navigation" aria-label="影像翻页">
        <el-button circle size="small" :icon="ArrowLeft" :disabled="props.index === 0" aria-label="上一张影像" @click="navigate(-1, $event)" />
        <el-button circle size="small" :icon="ArrowRight" :disabled="props.index >= props.total - 1" aria-label="下一张影像" @click="navigate(1, $event)" />
      </div>
      <el-button v-if="props.showSelectionStatus" size="small" type="primary" :plain="!props.isSelected" @click="toggle">
        P{{ props.image?.pages ?? '-' }} {{ props.isSelected ? '已选' : '选中' }}
      </el-button>
    </div>
  </div>
</template>

<style scoped>
/* 分类下拉挂在 body 上，默认 z-index 只有 2000 出头；工具条是 fixed 且 z-index 3001，
 * 全屏时下拉向上展开会被工具条盖住、下半截点不动。这里抬到工具条之上。
 * 层级梯度：影像查看器 3000 < 预览工具条 3001 < 下拉 3002 < 确认弹窗 3200（ActionDialog）< 提示条 3300 < 水印 4000。 */
:global(.preview-type-popper) {
  z-index: calc(var(--mrr-z-viewer) + 2) !important;
}

/* 全屏影像之上留一层悬浮工具条：边看大图边改分类。层级梯度见上方说明。 */
.preview-toolbar {
  position: fixed;
  right: 16px;
  bottom: calc(16px + var(--viewer-toolbar-lift, 0px));
  z-index: calc(var(--mrr-z-viewer) + 1);
  display: grid;
  gap: var(--mrr-space-2);
  width: min(180px, calc(100vw - 32px));
  min-width: 0;
  padding: 8px;
  background: var(--mrr-popover);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-md);
  box-shadow: var(--mrr-shadow-md);
}

.preview-controls,
.page-navigation {
  display: flex;
  align-items: center;
}

.preview-controls {
  gap: var(--mrr-space-2);
  justify-content: space-between;
  width: 100%;
}

.preview-controls--navigation-only {
  justify-content: flex-start;
}

.preview-toolbar--navigation-only {
  width: auto;
}

.preview-toolbar--navigation-only .preview-controls {
  width: auto;
}

.page-navigation {
  flex: none;
  gap: var(--mrr-space-1);
}

.page-navigation :deep(.el-button) {
  margin: 0;
}

.preview-type-select {
  width: 100%;
}

.preview-type-select :deep(.el-select__wrapper) {
  min-height: var(--mrr-input-height);
}

@media (max-width: 720px) {
  .preview-toolbar {
    right: 8px;
    bottom: calc(8px + var(--viewer-toolbar-lift, 0px));
    width: min(180px, calc(100vw - 16px));
  }

  .preview-controls {
    gap: 4px;
  }
}
</style>
