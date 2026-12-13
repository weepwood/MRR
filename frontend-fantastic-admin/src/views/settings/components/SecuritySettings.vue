<script setup lang="ts">
import type { EffectiveSystemSettings } from '@/utils/system-settings'

const settings = defineModel<EffectiveSystemSettings>({ required: true })
</script>

<template>
  <section class="setting-section">
    <div class="setting-group">
      <div class="group-heading">
        <strong>档案访问保护</strong>
      </div>
      <div class="switch-row">
        <div>
          <strong data-settings-search-target="watermark" tabindex="-1">显示访问水印</strong>
          <p>在档案页面显示用户 ID 与访问时间。</p>
        </div>
        <el-switch v-model="settings.archiveWatermarkEnabled" aria-label="显示访问水印" />
      </div>
      <div class="control-grid">
        <el-form-item label="水印透明度" data-settings-search-target="watermark-opacity" tabindex="-1">
          <div class="mrr-settings-slider-control">
            <el-slider
              v-model="settings.archiveWatermarkOpacity"
              :min="5"
              :max="35"
              aria-label="水印透明度"
            />
            <span class="slider-value">{{ settings.archiveWatermarkOpacity }}%</span>
          </div>
        </el-form-item>
        <el-form-item label="每日允许 IP 切换次数" data-settings-search-target="archive-ip-limit" tabindex="-1">
          <div class="number-control">
            <el-input-number v-model="settings.archiveIpMaxChanges" :min="0" :max="20" controls-position="right" /><span>次</span>
          </div>
        </el-form-item>
      </div>
    </div>
    <div class="switch-list">
      <div class="group-heading">
        <strong>身份证号展示与复制</strong>
      </div>
      <div class="switch-row">
        <div>
          <strong data-settings-search-target="id-card-display" tabindex="-1">允许显示完整身份证号</strong>
          <p>允许在患者管理表中查看完整身份证号；默认关闭。</p>
        </div>
        <el-switch v-model="settings.patientIdCardRevealEnabled" aria-label="允许显示完整身份证号" />
      </div>
      <div class="switch-row">
        <div>
          <strong data-settings-search-target="id-card-copy" tabindex="-1">允许复制身份证号</strong>
          <p>允许点击身份证号后复制完整号码；默认关闭。</p>
        </div>
        <el-switch v-model="settings.patientIdCardCopyEnabled" aria-label="允许复制身份证号" />
      </div>
    </div>
  </section>
</template>

<style scoped>
.setting-group,
.switch-list { padding: var(--settings-group-inset); background: var(--mrr-card); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-card); }
.switch-list { padding-bottom: var(--mrr-space-1); }
.group-heading { padding-bottom: var(--mrr-space-2); border-bottom: 1px solid var(--mrr-border); }
.control-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--mrr-space-4); margin-top: var(--mrr-space-3); }

.slider-value { min-width: 40px; font-size: var(--mrr-font-size-xs); color: var(--mrr-muted-foreground); text-align: right; white-space: nowrap; }
.number-control { display: flex; gap: var(--mrr-space-2); align-items: center; }

@media (max-width: 680px) {
  .control-grid { grid-template-columns: 1fr; }
}
</style>
