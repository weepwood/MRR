<script setup lang="ts">
import type { EffectiveSystemSettings } from '@/utils/system-settings'
import { isAllowedDocumentationUrl } from '@/utils/system-settings'

const settings = defineModel<EffectiveSystemSettings>({ required: true })

const documentationItems = computed(() => [
  {
    key: 'documentationUserGuideUrl' as const,
    label: '用户使用手册',
    description: '面向普通业务用户的病案查询、影像浏览和系统操作说明。',
    placeholder: '例如 /docs/ 或 https://docs.example.com/user/',
  },
  {
    key: 'documentationDeveloperUrl' as const,
    label: '开发文档',
    description: '面向开发人员的架构、接口、数据库和开发流程说明。',
    placeholder: '例如 /docs/internal/ 或 https://docs.example.com/development/',
  },
  {
    key: 'documentationOperationsUrl' as const,
    label: '运维指南',
    description: '面向部署和运维人员的安装、备份、监控与故障处理说明。',
    placeholder: '例如 /docs/internal/deployment.html',
  },
])

function canOpen(value: string): boolean {
  return Boolean(value.trim()) && isAllowedDocumentationUrl(value)
}

function openPreview(value: string) {
  if (!canOpen(value)) { return }
  window.open(value.trim(), '_blank', 'noopener')
}
</script>

<template>
  <section class="setting-section">
    <div class="setting-group">
      <div class="group-heading">
        <strong data-settings-search-target="help-links" tabindex="-1">帮助中心文档入口</strong>
        <p>文档不再强制打包进单体 JAR。可以填写独立文档服务器、Nginx 路径或其他 HTTP(S) 地址。</p>
      </div>

      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="支持 http://、https:// 和以单个 / 开头的站内路径；留空后帮助中心会显示“未配置”。"
      />

      <div class="documentation-list">
        <div v-for="item in documentationItems" :key="item.key" class="documentation-item">
          <div class="item-heading">
            <div>
              <strong>{{ item.label }}</strong>
              <p>{{ item.description }}</p>
            </div>
          </div>
          <el-form-item
            :prop="item.key"
            :error="settings[item.key] && !isAllowedDocumentationUrl(settings[item.key]) ? '仅允许 HTTP(S) 地址或以 / 开头的站内路径' : ''"
          >
            <el-input
              v-model="settings[item.key]"
              :aria-label="item.label"
              clearable
              maxlength="2048"
              :placeholder="item.placeholder"
            />
          </el-form-item>
          <el-button
            plain
            :disabled="!canOpen(settings[item.key])"
            @click="openPreview(settings[item.key])"
          >
            <FaIcon name="i-lucide:external-link" />
            测试访问
          </el-button>
        </div>
      </div>
    </div>

    <div class="setting-group deployment-note">
      <div class="group-heading">
        <strong>部署关系</strong>
        <p>单体 JAR 只提供管理端和后端服务；文档可由 Windows 离线包中的 Nginx、独立 VitePress 服务或其他文档平台提供。</p>
      </div>
      <div class="route-example">
        <span>站内路径示例</span>
        <code>/docs/</code>
        <small>浏览器会按当前系统域名和端口打开。</small>
      </div>
      <div class="route-example">
        <span>独立服务器示例</span>
        <code>http://192.168.1.20:8080/user-guide/</code>
        <small>适合将帮助文档部署在独立 Nginx 或文档服务器。</small>
      </div>
    </div>
  </section>
</template>

<style scoped>
.setting-section {
  display: grid;
  gap: var(--mrr-page-gap);
}

.setting-group {
  padding: var(--mrr-card-inset);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
}

.group-heading {
  margin-bottom: var(--mrr-space-4);
}

.documentation-item {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: var(--mrr-space-4);
  align-items: center;
  min-width: 0;
  padding: var(--mrr-space-4) 0;
  border-top: 1px solid var(--mrr-border);
}

.documentation-item :deep(.el-form-item__error) { position: static; }

.documentation-list {
  display: grid;
  gap: 0;
  margin-top: var(--mrr-space-4);
}

.documentation-item:last-child {
  padding-bottom: 0;
}

.item-heading { grid-column: 1 / -1; min-width: 0; }

.item-heading strong {
  font-size: var(--mrr-font-size-sm);
  font-weight: 600;
}

.item-heading p {
  margin: var(--mrr-space-1) 0 0;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.6;
  color: var(--mrr-muted-foreground);
}

.documentation-item :deep(.el-form-item) {
  margin-bottom: 0;
}

.deployment-note {
  display: grid;
  gap: 0;
}

.deployment-note .group-heading {
  margin-bottom: var(--mrr-space-2);
}

.route-example {
  display: grid;
  grid-template-columns: 120px minmax(0, 1fr);
  gap: var(--mrr-space-1) var(--mrr-space-3);
  align-items: baseline;
  padding: var(--mrr-space-3) 0;
  border-top: 1px solid var(--mrr-border);
}

.route-example span {
  font-size: var(--mrr-font-size-xs);
  line-height: 1.6;
  color: var(--mrr-muted-foreground);
}

.route-example:last-child {
  padding-bottom: 0;
}

.route-example code {
  min-width: 0;
  font-family: var(--mrr-font-mono);
  font-size: var(--mrr-font-size-sm);
  overflow-wrap: anywhere;
}

.route-example small {
  grid-column: 2;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.6;
  color: var(--mrr-muted-foreground);
}

@media (max-width: 680px) {
  .documentation-item { grid-template-columns: minmax(0, 1fr); gap: var(--mrr-space-2); }
  .documentation-item > .el-button { justify-self: start; }

  .route-example {
    grid-template-columns: 1fr;
  }

  .route-example small {
    grid-column: 1;
  }
}
</style>
