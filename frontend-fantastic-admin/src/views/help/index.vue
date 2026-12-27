<script setup lang="ts">
import type { Component } from 'vue'
import type { DocumentationSettings } from '@/api/modules/documentation-settings'
import { Network as Connection, FileText as Document, BookOpen as Reading, Settings as Setting } from 'lucide-vue-next'
import { createDocumentationSession } from '@/api/modules/documentation'
import { getPublicDocumentationSettings } from '@/api/modules/documentation-settings'
import AppError from '@/components/AppError/index.vue'
import AppLoading from '@/components/AppLoading/index.vue'
import { notify } from '@/utils/notification'

defineOptions({ name: 'HelpCenter' })

interface DocumentationEntry {
  key: keyof DocumentationSettings | 'api'
  title: string
  description: string
  target: string
  icon: Component
  tone: string
}

const loading = ref(true)
const documentationSettings = ref<DocumentationSettings>()
const feedback = ref<HTMLElement>()
const grid = ref<HTMLElement>()

const entries = computed<DocumentationEntry[]>(() => [
  {
    key: 'documentationUserGuideUrl',
    title: '用户使用手册',
    description: '查看病案管理、影像浏览、统计分析和系统操作说明。',
    target: documentationSettings.value?.documentationUserGuideUrl ?? '',
    icon: Reading,
    tone: 'primary',
  },
  {
    key: 'documentationDeveloperUrl',
    title: '开发文档',
    description: '查看前后端架构、开发流程、接口约定和数据库设计。',
    target: documentationSettings.value?.documentationDeveloperUrl ?? '',
    icon: Document,
    tone: 'success',
  },
  {
    key: 'documentationOperationsUrl',
    title: '运维指南',
    description: '查看部署、日志、备份恢复、监控和故障处理说明。',
    target: documentationSettings.value?.documentationOperationsUrl ?? '',
    icon: Setting,
    tone: 'warning',
  },
  {
    key: 'api',
    title: '实时 API 文档',
    description: '打开由 Springdoc OpenAPI 实时生成的 Swagger UI。',
    target: '/swagger-ui/index.html#/',
    icon: Connection,
    tone: 'info',
  },
])

const visibleEntries = computed(() => documentationSettings.value ? entries.value : entries.value.filter(entry => entry.key === 'api'))

/**
 * 判断入口是否由后端直接提供。
 * 这些路径受后端文档访问拦截器保护，必须先建立短期文档会话。
 */
function isBackendServedDocument(target: string): boolean {
  return target.startsWith('/swagger-ui') || target.startsWith('/v3/api-docs')
}

async function openDocumentation(entry: DocumentationEntry) {
  if (!entry.target) { return }

  if (!isBackendServedDocument(entry.target)) {
    window.open(entry.target, '_blank', 'noopener')
    return
  }

  // 弹窗必须在用户手势内同步打开，否则 await 之后会被浏览器拦截。
  const popup = window.open('', '_blank')
  try {
    await createDocumentationSession(entry.target)
    if (popup) {
      popup.opener = null
      popup.location.replace(entry.target)
    }
    else {
      window.open(entry.target, '_blank', 'noopener')
    }
  }
  catch {
    popup?.close()
    notify.error('打开实时 API 文档失败，请确认当前账号具备系统查看权限')
  }
}

async function loadDocumentation(retry = false) {
  if (retry && loading.value) { return }
  loading.value = true
  try {
    documentationSettings.value = await getPublicDocumentationSettings()
  }
  catch {
    documentationSettings.value = undefined
  }
  finally {
    loading.value = false
  }

  if (!retry) { return }
  await nextTick()
  // 重试按钮已卸载。等待期间若用户已转到其他控件，不抢回焦点。
  if (document.activeElement !== document.body) { return }
  const target = feedback.value ?? grid.value
  target?.querySelector<HTMLButtonElement>('button:enabled')?.focus()
}

onMounted(() => loadDocumentation())
</script>

<template>
  <MrrPageShell class="help-center">
    <MrrPageHeader title="帮助与文档" description="如需补充文档链接，请联系管理员在系统设置中配置。查看实时 API 文档需要系统查看权限。" />

    <div v-if="!documentationSettings" ref="feedback">
      <AppLoading v-if="loading" type="card" :cols="3" />
      <AppError v-else size="compact" message="用户手册、开发和运维文档链接加载失败，请重试。" @retry="loadDocumentation(true)" />
    </div>
    <section ref="grid" class="documentation-grid" aria-label="文档入口">
      <MrrSectionCard
        v-for="entry in visibleEntries"
        :key="entry.key"
        class="documentation-card"
        :class="`documentation-card--${entry.tone}`"
      >
        <div class="documentation-entry">
          <div class="card-icon" aria-hidden="true">
            <el-icon :size="22">
              <component :is="entry.icon" />
            </el-icon>
          </div>
          <div class="card-content">
            <h2>{{ entry.title }}</h2>
            <p>{{ entry.description }}</p>
          </div>
          <div class="card-actions">
            <el-button
              type="primary"
              plain
              class="documentation-button"
              :aria-label="entry.target ? `打开文档 · ${entry.title}` : undefined"
              :disabled="!entry.target"
              @click="openDocumentation(entry)"
            >
              {{ entry.target ? '打开文档' : '未配置' }}
              <FaIcon v-if="entry.target" name="i-lucide:arrow-up-right" />
            </el-button>
          </div>
        </div>
      </MrrSectionCard>
    </section>
  </MrrPageShell>
</template>

<style scoped>
/* 保持原先的双列阅读宽度，按钮仍在说明右侧。 */
.help-center {
  --mrr-content-fluid: 1720px;
}

.documentation-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--mrr-space-4);
}

.documentation-card:only-child {
  grid-column: 1 / -1;
}

.documentation-entry {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3);
  align-items: flex-start;
}

.documentation-card--primary {
  --card-accent: var(--mrr-tone-primary-ink);
  --card-icon-bg: var(--mrr-tone-primary-soft);
  --card-icon-border: var(--mrr-tone-primary-border);
}

.documentation-card--success {
  --card-accent: var(--mrr-tone-success-ink);
  --card-icon-bg: var(--mrr-tone-success-soft);
  --card-icon-border: var(--mrr-tone-success-border);
}

.documentation-card--warning {
  --card-accent: var(--mrr-tone-warning-ink);
  --card-icon-bg: var(--mrr-tone-warning-soft);
  --card-icon-border: var(--mrr-tone-warning-border);
}

.documentation-card--info {
  --card-accent: var(--mrr-tone-neutral-ink);
  --card-icon-bg: var(--mrr-tone-neutral-soft);
  --card-icon-border: var(--mrr-tone-neutral-border);
}

.card-icon {
  display: grid;
  flex: 0 0 44px;
  place-items: center;
  width: 44px;
  height: 44px;
  color: var(--card-accent);
  background: var(--card-icon-bg);
  border: 1px solid var(--card-icon-border);
  border-radius: var(--mrr-radius-lg);
}

.card-content {
  flex: 1 1 220px;
  min-width: 0;
}

.card-content h2 {
  margin: 0 0 var(--mrr-space-1);
  font-size: var(--mrr-font-size-lg);
  font-weight: 650;
  color: var(--mrr-card-foreground);
}

.card-content p {
  margin: 0 0 var(--mrr-space-2);
  font-size: var(--mrr-font-size-sm);
  line-height: 1.6;
  color: var(--mrr-muted-foreground);
}

.card-actions {
  display: flex;
  flex: 1 0 116px;
  align-self: center;
  justify-content: flex-end;
}

.documentation-button {
  min-width: 116px;
}

@media (max-width: 820px) {
  .documentation-grid {
    grid-template-columns: 1fr;
  }
}
</style>
