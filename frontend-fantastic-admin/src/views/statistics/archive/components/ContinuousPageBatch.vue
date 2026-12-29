<script setup lang="ts">
import type { ComponentPublicInstance } from 'vue'
import type { ArchiveFitMode } from '../composables/useArchiveLocalPreferences'

const props = defineProps<{
  pages: { imageUrl: string, pageIndex: number }[]
  windowed: boolean
  fitMode: ArchiveFitMode
  ratios: Record<string, number>
  failedUrls: ReadonlySet<string>
  setPageRef: (index: number, element: Element | ComponentPublicInstance | null) => void
  shouldMount: (index: number) => boolean
}>()
const emit = defineEmits<{
  loaded: [event: Event]
  failed: [url: string]
  retry: [url: string]
}>()

function pageSizeStyle(url: string) {
  if (!props.windowed) { return undefined }
  const ratio = props.ratios[url] || 0.75
  return { '--reader-page-ratio': String(ratio), '--reader-page-padding': `${100 / ratio}%` }
}
</script>

<template>
  <article
    v-for="{ imageUrl, pageIndex } in pages"
    :key="`${pageIndex}:${imageUrl}`"
    :ref="(element: Element | ComponentPublicInstance | null) => setPageRef(pageIndex, element)"
    class="continuous-page"
    :class="[`is-fit-${fitMode}`, { 'is-resource-windowed': windowed }]"
    :style="pageSizeStyle(imageUrl)"
    :data-index="pageIndex"
  >
    <div v-if="!imageUrl || failedUrls.has(imageUrl)" class="preview-image-placeholder continuous-placeholder" role="group" :aria-label="`第 ${pageIndex + 1} 张影像加载失败`">
      <svg viewBox="0 0 48 48" aria-hidden="true">
        <path d="M8 11a3 3 0 0 1 3-3h26a3 3 0 0 1 3 3v19.76l-6.06-6.06a2 2 0 0 0-2.82 0l-2.4 2.4-6.68-6.68a2 2 0 0 0-2.82 0L8 31.64V11Zm0 26.28 12.64-12.64 6.68 6.68a2 2 0 0 0 2.82 0l2.4-2.4L40 36.4v.6a3 3 0 0 1-3 3H11a3 3 0 0 1-3-3v.28ZM31 18a3 3 0 1 0 0-6 3 3 0 0 0 0 6Z" fill="currentColor" />
      </svg>
      <strong>P{{ pageIndex + 1 }} 加载失败</strong>
      <span>当前图片暂不可用</span>
      <el-button v-if="imageUrl" size="small" @click="emit('retry', imageUrl)">
        重试当前影像
      </el-button>
    </div>
    <img
      v-else-if="shouldMount(pageIndex)"
      class="preview-image fit-scroll-image"
      :class="`fit-${fitMode}`"
      :src="imageUrl"
      :alt="`第 ${pageIndex + 1} 张影像`"
      loading="lazy"
      decoding="async"
      @load="emit('loaded', $event)"
      @error="emit('failed', imageUrl)"
    >
    <div v-else class="continuous-resource-slot" aria-hidden="true" />
    <span class="img-loading-tip" aria-hidden="true">P{{ pageIndex + 1 }} 加载中…</span>
  </article>
</template>

<style scoped>
/* Keep the loading surface still during rapid page navigation. */
.preview-image:not(.is-loaded) {
  background-color: var(--surface-alt);
}

/* 加载提示与 img 相邻，img 完成加载（is-loaded）后相邻选择器自动失效隐藏 */
.img-loading-tip {
  position: absolute;
  top: 50%;
  left: 50%;
  display: none;
  font-size: 12px;
  color: var(--text-secondary);
  letter-spacing: 0.04em;
  white-space: nowrap;
  pointer-events: none;
  transform: translate(-50%, -50%);
}

.preview-image:not(.is-loaded) + .img-loading-tip {
  display: block;
}

.preview-image {
  display: block;
  height: auto;
  margin: 0 auto;
  background: var(--el-bg-color);
}

/* 滚动模式：每页图片按容器最大宽度显示（乘以缩放设置），高度随比例自适应——不裁切不变形 */
.fit-scroll-image.fit-width,
.fit-scroll-image.fit-height {
  width: calc(100% * var(--scroll-preview-scale));
  height: auto;
}

/* 图片按容器宽定宽后，页容器统一占满滚动宽度（不再按内容收缩，避免百分比宽度在 max-content 盒里循环解析） */
.continuous-page {
  position: relative;
  box-sizing: border-box;
  width: 100%;
  min-width: 0;

  /* 慢速网络下图片未就绪时给页容器保底高度，避免内容随加载逐页塌陷跳动 */
  min-height: 200px;
  padding: 8px;
  margin-bottom: 16px;
}

/* Keep unloaded and loaded pages the same width and intrinsic ratio. */
.continuous-resource-slot,
.is-resource-windowed .fit-scroll-image {
  width: calc(100% * var(--scroll-preview-scale));
  aspect-ratio: var(--reader-page-ratio, 3 / 4);
  margin-inline: auto;
}

.continuous-resource-slot {
  background: var(--surface);
}

.is-resource-windowed .fit-scroll-image {
  object-fit: contain;
}

@supports not (aspect-ratio: 1 / 1) {
  .continuous-resource-slot {
    height: 0;
    padding-top: calc(var(--reader-page-padding, 133.3333%) * var(--scroll-preview-scale));
  }
}
</style>
