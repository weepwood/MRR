<script setup lang="ts">
import type { EffectiveSystemSettings } from '@/utils/system-settings'
import { computed } from 'vue'
import { ARCHIVE_LAYOUT_PDF_MAX_IMAGES, ARCHIVE_PRINT_MAX_IMAGES } from '@/utils/archive-export-budget'
import { printGrid, printTemplateLayout, printTemplates } from '@/utils/archive-print-template'

const settings = defineModel<EffectiveSystemSettings>({ required: true })
const previews = computed(() => printTemplates.map((fields) => {
  const layout = printTemplateLayout(settings.value, fields.id)
  const landscape = layout.orientation === 'landscape'
  const width = landscape ? 297 : 210
  const height = landscape ? 210 : 297
  const margin = layout.margins.top
  const grid = printGrid(width, height, layout)
  const cells = Array.from({ length: layout.perPage }, (_, index) => ({
    x: margin + (index % grid.columns) * (grid.cellWidth + grid.gap),
    y: margin + Math.floor(index / grid.columns) * (grid.cellHeight + grid.gap),
  }))
  const rotate = layout.autoRotate && grid.cellWidth > grid.cellHeight
  const scale = Math.min(grid.cellWidth / (rotate ? 96 : 72), grid.cellHeight / (rotate ? 72 : 96))
  const sample = `translate(${grid.cellWidth / 2} ${grid.cellHeight / 2}) rotate(${rotate ? 90 : 0}) scale(${scale})`
  return { fields, width, height, margin, grid, cells, sample }
}))
</script>

<template>
  <section class="setting-section print-section">
    <div class="setting-group">
      <div class="group-heading">
        <strong data-settings-search-target="archive-print" tabindex="-1">默认打印模板</strong>
        <p>打印本页和多选打印共用。核对两套排版示意后保存，已打开的预览保持不变。</p>
      </div>
      <el-segmented v-model="settings.archivePrintTemplate" aria-label="默认打印模板" :options="printTemplates.map(item => ({ label: item.title, value: item.id }))" />
      <div class="templates">
        <section v-for="{ fields, width, height, margin, grid, cells, sample } in previews" :key="fields.id" :aria-label="fields.title" class="layout" :class="{ active: settings.archivePrintTemplate === fields.id }">
          <header>
            <strong>{{ fields.title }}</strong>
            <MrrStatusTag v-if="settings.archivePrintTemplate === fields.id" label="全院默认" tone="info" />
          </header>
          <div class="paper-preview">
            <svg v-if="Number.isInteger(margin)" :viewBox="`0 0 ${width} ${height}`" role="img" :aria-label="`${fields.title}排版示意，${width} × ${height} 毫米`">
              <rect width="100%" height="100%" fill="white" />
              <g v-for="(cell, index) in cells" :key="index" :transform="`translate(${cell.x}, ${cell.y})`">
                <rect :width="grid.cellWidth" :height="grid.cellHeight" fill="currentColor" fill-opacity=".08" stroke="currentColor" stroke-opacity=".5" />
                <g :transform="sample" fill="currentColor">
                  <rect x="-26" y="-37" width="52" height="74" rx="2" fill="white" />
                  <rect x="-19" y="-29" width="22" height="4" rx="1" fill-opacity=".65" />
                  <path d="M-19 -19 H19 M-19 -14 H10 M-19 17 H19 M-19 22 H19 M-19 27 H4" stroke="currentColor" stroke-width="2" stroke-opacity=".32" />
                  <rect x="-19" y="-8" width="38" height="19" rx="1" fill-opacity=".12" />
                  <path v-if="index === 0" d="M-17 7 L-8 -3 L-2 3 L4 -1 L16 7 Z" fill-opacity=".4" />
                  <path v-else d="M-15 -3 H14 M-15 1 H14 M-15 5 H6" stroke="currentColor" stroke-width="1.6" stroke-opacity=".4" />
                </g>
              </g>
              <path v-if="settings[fields.pages]" :transform="`translate(${width - margin - 6} ${height - margin - 2})`" d="M-6 -3 L-4 -4 V0 M-1 0 L1 -4 M3 -3 L5 -4 V0" stroke="#334155" fill="none" />
            </svg>
            <span v-else>请填写页边距</span>
          </div>
          <div class="parameter">
            <span>方向</span>
            <el-segmented v-model="settings[fields.orientation]" :aria-label="`${fields.title}方向`" :options="[{ label: '纵向', value: 'portrait' }, { label: '横向', value: 'landscape' }]" />
          </div>
          <div class="parameter">
            <span>四边页边距</span>
            <el-input-number v-model="settings[fields.margin]" :aria-label="`${fields.title}页边距`" :min="0" :max="50" :precision="0" controls-position="right">
              <template #suffix>
                mm
              </template>
            </el-input-number>
          </div>
          <label class="parameter">自动旋转影像<el-switch v-model="settings[fields.rotate]" :aria-label="`${fields.title}自动旋转`" /></label>
          <label class="parameter">显示页码<el-switch v-model="settings[fields.pages]" :aria-label="`${fields.title}页码`" /></label>
        </section>
      </div>
      <p>四图、分边调整和本机预设在打印预览中选择。模板不包含显示增强、页脚文字、患者资料或水印。打印机、份数和双面请在系统打印对话框确认。</p>
    </div>
    <div class="setting-group">
      <div class="group-heading">
        <strong>打印与排版 PDF 上限</strong>
        <p>一次最多打印 {{ ARCHIVE_PRINT_MAX_IMAGES }} 张，按排版导出 PDF 最多 {{ ARCHIVE_LAYOUT_PDF_MAX_IMAGES }} 张，还需符合导出计划。普通选中 PDF 单独按服务端计划生成。</p>
      </div>
      <div class="group-heading">
        <strong data-settings-search-target="archive-export" tabindex="-1">ZIP 与 PDF 导出进度</strong>
        <p>在档案袋左下角查看进度。「病案阅读设置」可切换紧凑提示。进度中断时点「重新查询进度」查看原任务，避免重复创建。</p>
      </div>
    </div>
  </section>
</template>

<style scoped>
.setting-group,
.layout { padding: var(--mrr-space-4); background: var(--mrr-card); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-card); }
.group-heading + .group-heading { margin-top: var(--mrr-space-4); }
p { margin: var(--mrr-space-2) 0; font-size: var(--mrr-font-size-sm); line-height: 1.65; color: var(--mrr-muted-foreground); }
.templates { display: flex; flex-wrap: wrap; gap: var(--mrr-space-4); margin: var(--mrr-space-4) 0; }
.layout { flex: 1 1 272px; min-width: 0; }
.layout.active { border-color: var(--el-color-primary); }

.layout header,
.parameter { display: flex; flex-wrap: wrap; gap: var(--mrr-space-2); align-items: center; justify-content: space-between; min-height: 32px; font-size: var(--mrr-font-size-sm); }
.parameter + .parameter { margin-top: var(--mrr-space-2); }
.parameter .el-input-number { width: 124px; }
.paper-preview { display: grid; place-items: center; height: 164px; margin: var(--mrr-space-3) 0; background: var(--mrr-muted); border-radius: var(--mrr-radius-md); }
.paper-preview svg { width: 92%; height: 140px; color: var(--el-color-primary-dark-2); filter: drop-shadow(0 2px 3px rgb(0 0 0 / 12%)); }
</style>
