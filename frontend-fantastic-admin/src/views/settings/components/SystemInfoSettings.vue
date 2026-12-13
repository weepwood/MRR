<script setup lang="ts">
import type { EffectiveSystemSettings } from '@/utils/system-settings'

const settings = defineModel<EffectiveSystemSettings>({ required: true })
</script>

<template>
  <section class="setting-section">
    <div class="setting-group">
      <div class="group-heading">
        <strong data-settings-search-target="identity" tabindex="-1">系统标识</strong>
        <p>系统名称会用于浏览器标题、登录页和主要品牌区域。</p>
      </div>
      <div class="control-grid identity-grid">
        <el-form-item label="系统名称">
          <el-input v-model="settings.systemName" maxlength="60" show-word-limit placeholder="例如 MRR 病案文件管理系统" />
        </el-form-item>
        <el-form-item label="系统简称">
          <el-input v-model="settings.systemShortName" maxlength="20" show-word-limit placeholder="例如 MRR" />
        </el-form-item>
        <el-form-item label="系统英文名称">
          <el-input v-model="settings.systemEnglishName" maxlength="100" show-word-limit />
        </el-form-item>
        <el-form-item label="所属医院或机构">
          <el-input v-model="settings.organizationName" maxlength="80" show-word-limit placeholder="可选" />
        </el-form-item>
      </div>
      <el-form-item label="系统简介">
        <el-input v-model="settings.systemDescription" type="textarea" :rows="3" maxlength="200" show-word-limit word-limit-position="outside" />
      </el-form-item>
    </div>
    <el-alert type="info" :closable="false" show-icon title="登录页主标题、英文标题和“登录 + 系统简称”会自动使用以上系统标识，无需重复维护。" />
  </section>
</template>

<style scoped>
.setting-section { display: grid; gap: var(--mrr-space-5); }
.setting-group { padding: var(--mrr-space-5); background: var(--mrr-card); border: 1px solid var(--mrr-border); border-radius: var(--mrr-radius-card); }
.group-heading { margin-bottom: var(--mrr-space-4); }
.identity-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, max(220px, calc((100% - var(--mrr-space-4)) / 2))), 1fr)); gap: var(--mrr-space-3) var(--mrr-space-4); }
.identity-grid :deep(.el-form-item) { margin-bottom: 0; }
.setting-group > .el-form-item { margin-top: var(--mrr-space-4); margin-bottom: 0; }

@media (max-width: 680px) { .control-grid { grid-template-columns: 1fr; } }
</style>
