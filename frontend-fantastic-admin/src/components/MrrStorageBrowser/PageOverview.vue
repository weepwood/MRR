<script setup lang="ts">
import type { StorageEntry } from './presentation'
import { File, FileImage, Folder } from 'lucide-vue-next'
import { computed } from 'vue'
import { isImage } from './presentation'

const props = defineProps<{ entries: readonly StorageEntry[], filtered: boolean }>()
const groups = computed(() => {
  let folders = 0
  let images = 0
  for (const entry of props.entries) {
    if (entry.directory) { folders++ }
    else if (isImage(entry)) { images++ }
  }
  return [
    { label: '目录', icon: Folder, count: folders, tone: 'folder' },
    { label: '图片', icon: FileImage, count: images, tone: 'image' },
    { label: '其他文件', icon: File, count: props.entries.length - folders - images, tone: 'other' },
  ]
})
</script>

<template>
  <section class="page-overview" aria-label="本页概览">
    <h3>
      本页概览
      <span aria-live="polite">{{ filtered ? '匹配' : '共' }} {{ entries.length }} 项</span>
    </h3>
    <div v-if="entries.length" class="distribution" aria-hidden="true">
      <span v-for="item in groups" v-show="item.count" :key="item.tone" :class="item.tone" :style="{ flexGrow: item.count }" />
    </div>
    <dl>
      <div v-for="item in groups" :key="item.tone" :class="item.tone">
        <dt><component :is="item.icon" :size="16" aria-hidden="true" />{{ item.label }}</dt>
        <dd>{{ item.count }}</dd>
      </div>
    </dl>
    <p>选择条目查看详情，双击或按 <kbd>Enter</kbd> 打开。</p>
  </section>
</template>

<style scoped>
.page-overview {
  font-size: var(--mrr-font-size-sm);
  font-variant-numeric: tabular-nums;
}

h3,
dl > div,
dt {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
}

h3,
dl > div {
  justify-content: space-between;
}

h3 {
  margin: 0;
  font-size: var(--mrr-font-size-md);
}

h3 span,
p {
  font-size: var(--mrr-font-size-xs);
  font-weight: 400;
  color: var(--mrr-muted-foreground);
}

.folder { --category: var(--mrr-tone-warning-ink); }
.image { --category: var(--mrr-tone-primary-ink); }
.other { --category: var(--mrr-muted-foreground); }

.distribution {
  display: flex;
  gap: 2px;
  height: 6px;
  margin-top: var(--mrr-space-4);
  overflow: hidden;
  border-radius: var(--mrr-radius-pill);
}

.distribution span {
  min-width: 2px;
  background: var(--category);
}

dl {
  display: grid;
  gap: var(--mrr-space-3);
  margin: var(--mrr-space-5) 0;
}

dt svg { color: var(--category); }
dd { margin: 0; font-weight: 600; }

p {
  padding-top: var(--mrr-space-4);
  margin: 0;
  line-height: 1.8;
  border-top: 1px solid var(--mrr-border);
}

kbd {
  padding: 1px var(--mrr-space-1);
  font-family: var(--mrr-font-mono);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-sm);
}

@media (max-width: 1100px) {
  dl {
    display: flex;
    flex-wrap: wrap;
    gap: var(--mrr-space-2) var(--mrr-space-4);
    margin: var(--mrr-space-2) 0 0;
    font-size: var(--mrr-font-size-xs);
  }

  dl > div,
  dt { gap: var(--mrr-space-1); }

  p,
  .distribution { display: none; }
}
</style>
