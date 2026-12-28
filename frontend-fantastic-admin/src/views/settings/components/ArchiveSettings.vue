<script setup lang="ts">
import type { EffectiveSystemSettings } from '@/utils/system-settings'
import { ref } from 'vue'
import { ARCHIVE_LAYOUT_PDF_MAX_IMAGES, ARCHIVE_PRINT_MAX_IMAGES } from '@/utils/archive-export-budget'
import ImageDirectoryRoutingSettings from './ImageDirectoryRoutingSettings.vue'

const settings = defineModel<EffectiveSystemSettings>({ required: true })
const routing = ref<InstanceType<typeof ImageDirectoryRoutingSettings>>()
defineExpose({ routing })
</script>

<template>
  <section class="setting-section">
    <div class="setting-group">
      <div class="group-heading">
        <strong data-settings-search-target="image-source" tabindex="-1">默认图片来源</strong><p>设置影像档案袋优先从本地图片服务器或 OSS 读取。</p>
      </div>
      <el-segmented v-model="settings.imageSource" :options="[{ label: '本地图片', value: 'local' }, { label: 'OSS 图片', value: 'oss' }]" block class="full-width image-source-select" />
      <el-alert class="image-source-hint" type="info" :closable="false" show-icon :title="settings.imageSource === 'local' ? '默认从本地图片服务器读取。' : '已迁移的影像优先使用 OSS。指定 NAS 或 HTTP 节点的影像仍按指定来源读取。'" />
    </div>
    <div class="setting-group">
      <div class="group-heading">
        <strong data-settings-search-target="archive-view" tabindex="-1">默认浏览方式</strong><p>下次进入档案袋时应用。本机设置过的列表、预览和缩略图宽度优先。</p>
      </div>
      <div class="control-grid">
        <el-form-item label="影像列表">
          <el-segmented v-model="settings.archiveDefaultView" :options="[{ label: '缩略图', value: 'thumb' }, { label: '列表', value: 'list' }]" block class="full-width" />
        </el-form-item>
        <el-form-item label="预览模式">
          <el-segmented v-model="settings.archivePreviewMode" :options="[{ label: '单页', value: 'single' }, { label: '连续滚动', value: 'scroll' }]" block class="full-width" />
        </el-form-item>
        <el-form-item label="缩略图宽度">
          <div class="mrr-settings-slider-control">
            <el-slider
              v-model="settings.archiveThumbnailSize"
              :min="160"
              :max="320"
              :step="20"
              aria-label="缩略图宽度"
            />
            <span class="slider-value">{{ settings.archiveThumbnailSize }} px</span>
          </div>
        </el-form-item>
        <el-form-item label="首批渲染数量">
          <div class="number-control">
            <el-input-number v-model="settings.archivePreloadCount" :min="10" :max="100" :step="10" controls-position="right" /><span>张</span>
          </div>
        </el-form-item>
      </div>
    </div>
    <ImageDirectoryRoutingSettings ref="routing" />
    <div class="switch-list">
      <div class="switch-row">
        <div><strong data-settings-search-target="archive-auto-fit" tabindex="-1">单页小图缩放</strong><p>普通单页适应窗口。开启后小图最多显示到原始大小，关闭后允许放大。要按 100% 查看，请在阅读器选择「原始尺寸」。</p></div>
        <el-switch v-model="settings.archiveAutoFit" aria-label="不放大小图" active-text="不放大小图" />
      </div>
      <div class="switch-row">
        <div><strong data-settings-search-target="archive-selection" tabindex="-1">记住选择状态</strong><p>再次进入同一档案时恢复已选影像页。</p></div><el-switch v-model="settings.archiveRememberSelection" aria-label="记住选择状态" />
      </div>
    </div>
    <div class="setting-group archive-guidance">
      <div class="group-heading">
        <strong data-settings-search-target="archive-tools" tabindex="-1">影像工具栏与阅读偏好</strong>
        <p>在「影像档案袋 → 病案阅读设置」调整自动隐藏、按钮顺序、全景平铺与全屏长图。这些偏好仅保存在当前浏览器。</p>
      </div>
      <div class="group-heading">
        <strong data-settings-search-target="archive-print" tabindex="-1">打印预设与排版 PDF</strong>
        <p>在打印预览中管理本机预设。每次打印最多 {{ ARCHIVE_PRINT_MAX_IMAGES }} 张，排版 PDF 最多 {{ ARCHIVE_LAYOUT_PDF_MAX_IMAGES }} 张，还需符合导出计划。阅读器的显示增强不会自动用于打印。</p>
      </div>
      <div class="group-heading">
        <strong data-settings-search-target="archive-export" tabindex="-1">ZIP 与 PDF 导出进度</strong>
        <p>在档案袋左下角核对任务。进度中断时点「重新查询进度」查看原任务，避免重复创建。普通选中 PDF 按导出计划生成。</p>
      </div>
    </div>
  </section>
</template>

<style scoped>
.setting-group,
.switch-list { padding: var(--mrr-space-5); background: var(--mrr-card); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-card); }
.group-heading { margin-bottom: var(--mrr-space-4); }
.image-source-select { max-width: 360px; }
.archive-guidance .group-heading:last-child { margin-bottom: 0; }
.image-source-hint { margin-top: var(--mrr-space-3); }
.control-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--mrr-space-4); }
.full-width { width: 100%; }

.slider-value { min-width: 52px; font-size: 12px; color: var(--mrr-muted-foreground); text-align: right; white-space: nowrap; }
.number-control { display: flex; gap: var(--mrr-space-2); align-items: center; }
.switch-list { display: grid; gap: 0; padding-top: 0; padding-bottom: 0; }

@media (max-width: 680px) {
  .control-grid { grid-template-columns: 1fr; }
}
</style>
