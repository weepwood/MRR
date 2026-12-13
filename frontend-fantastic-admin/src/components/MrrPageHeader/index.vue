<script setup lang="ts">
defineOptions({ name: 'MrrPageHeader' })

const props = defineProps<{
  title: string
  description?: string
  eyebrow?: string
  icon?: string
}>()
</script>

<template>
  <header class="mrr-page-header">
    <div class="mrr-page-header__main">
      <span v-if="props.icon" class="mrr-page-header__icon" aria-hidden="true">
        <FaIcon :name="props.icon" />
      </span>
      <div class="mrr-page-header__copy" :class="{ 'has-eyebrow': props.eyebrow }">
        <p v-if="props.eyebrow" class="mrr-page-header__eyebrow">
          {{ props.eyebrow }}
        </p>
        <div class="mrr-page-header__title-row">
          <h1>{{ props.title }}</h1>
          <slot name="badge" />
        </div>
        <p v-if="props.description" class="mrr-page-header__description">
          {{ props.description }}
        </p>
        <div v-if="$slots.meta" class="mrr-page-header__meta">
          <slot name="meta" />
        </div>
      </div>
    </div>

    <div v-if="$slots.actions" class="mrr-page-header__aside">
      <slot name="actions" />
    </div>
  </header>
</template>

<style scoped>
/* 结构由本组件负责，所有几何与排版统一由 page-header.css 持有。 */
.mrr-page-header__main {
  display: flex;
  flex: 1 1 auto;
  gap: var(--mrr-space-3);
  align-items: center;
  min-width: 0;
}

.mrr-page-header__icon {
  display: grid;
  flex: 0 0 32px;
  place-items: center;
  width: 32px;
  height: 32px;
  font-size: 16px;
  color: var(--mrr-tone-primary-ink);

  /* 非交互图标底座用淡色分组，不重复描边。 */
  background: var(--mrr-tone-primary-soft);
  border: 1px solid transparent;
  border-radius: var(--mrr-radius-md);
}

.mrr-page-header__copy {
  min-width: 0;
  overflow-wrap: anywhere;
}

.mrr-page-header__title-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
}

.mrr-page-header__meta {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  margin-top: var(--mrr-space-1);
  font-size: var(--mrr-font-size-xs);
  color: var(--mrr-muted-foreground);
}

.mrr-page-header__aside {
  display: flex;
  flex: 0 1 auto;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: flex-end;
  min-width: 0;
  max-width: 100%;
}

.mrr-page-header__aside :deep(.el-button + .el-button) {
  margin-left: 0;
}

/* 工作区切换锚定页头，不随不同视图的描述折行或工具栏数量移动。 */
.mrr-workspace-header .mrr-page-header__aside {
  align-self: flex-start;
}

@media (max-width: 760px) {
  .mrr-workspace-header .mrr-page-header__aside {
    order: -1;
  }
}
</style>
