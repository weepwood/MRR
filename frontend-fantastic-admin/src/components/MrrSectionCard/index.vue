<script setup lang="ts">
import MrrInfoTip from '@/components/MrrInfoTip/index.vue'

defineOptions({ name: 'MrrSectionCard' })

const props = withDefaults(defineProps<{
  title?: string
  description?: string
  icon?: string
  bodyPadding?: BodyPadding
}>(), {
  bodyPadding: 'normal',
})

type BodyPadding = 'none' | 'compact' | 'normal'

const slots = useSlots()
const hasHeader = computed(() => Boolean(
  props.title || props.description || props.icon || slots.header || slots.actions,
))
</script>

<template>
  <el-card
    shadow="never"
    class="mrr-section-card"
    :class="`mrr-section-card--padding-${props.bodyPadding}`"
  >
    <template v-if="hasHeader" #header>
      <slot name="header">
        <div class="mrr-section-card__header">
          <div class="mrr-section-card__heading">
            <span v-if="props.icon" class="mrr-section-card__icon" aria-hidden="true">
              <FaIcon :name="props.icon" />
            </span>
            <div class="mrr-section-card__copy">
              <!-- 说明文字不占用表头下方一行，统一收进标题后的信息图标，悬浮/聚焦/点击查看。 -->
              <div v-if="props.title || props.description || slots['title-suffix']" class="mrr-section-card__title-row">
                <h2 v-if="props.title">
                  {{ props.title }}
                </h2>
                <MrrInfoTip
                  v-if="props.description"
                  class="mrr-section-card__info"
                  :label="props.title ? `查看${props.title}说明` : '查看说明'"
                  :content="props.description"
                  placement="top"
                />
                <slot name="title-suffix" />
              </div>
            </div>
          </div>
          <div v-if="slots.actions" class="mrr-section-card__actions">
            <slot name="actions" />
          </div>
        </div>
      </slot>
    </template>
    <slot />
  </el-card>
</template>

<style scoped>
.mrr-section-card {
  min-width: 0;
  overflow: hidden;
  color: var(--mrr-card-foreground);
  background: var(--mrr-card);
  border-color: var(--mrr-border);
  border-radius: var(--mrr-radius-card);
  box-shadow: var(--mrr-shadow-xs);
}

.mrr-section-card :deep(.el-card__header) {
  padding: var(--mrr-space-4) var(--mrr-card-inset);
  background: var(--mrr-section-heading-bg);
  border-bottom-color: var(--mrr-border);
}

.mrr-section-card--padding-none :deep(.el-card__body) {
  padding: 0;
}

.mrr-section-card--padding-compact :deep(.el-card__body) {
  padding: var(--mrr-space-3);
}

.mrr-section-card--padding-normal :deep(.el-card__body) {
  padding: var(--mrr-card-inset);
}

.mrr-section-card__header {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-4);
  align-items: center;
  justify-content: space-between;
  min-width: 0;
}

.mrr-section-card__heading {
  display: flex;
  flex: 1 1 260px;
  gap: var(--mrr-space-3);
  align-items: center;
  min-width: 0;
}

.mrr-section-card__copy {
  min-width: 0;
  overflow-wrap: anywhere;
}

.mrr-section-card__icon {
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

.mrr-section-card__title-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
}

.mrr-section-card h2 {
  margin: 0;
  font-size: var(--mrr-font-size-md);
  font-weight: var(--mrr-font-weight-heading);
  line-height: 1.4;
  color: var(--mrr-card-foreground);
  letter-spacing: -0.01em;
}

.mrr-section-card__info {
  flex: none;
}

.mrr-section-card__actions {
  display: flex;
  flex: 0 1 auto;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  justify-content: flex-end;
  min-width: 0;
  max-width: 100%;
}

.mrr-section-card__actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

/* 与 MrrDataTablePanel 同一断点收窄留白，避免 641–760px 区间卡头与表体错位。 */
@media (max-width: 760px) {
  .mrr-section-card :deep(.el-card__header) {
    padding: var(--mrr-space-3) var(--mrr-card-inset-compact);
  }

  .mrr-section-card--padding-normal :deep(.el-card__body) {
    padding: var(--mrr-card-inset-compact);
  }
}

@media (max-width: 640px) {
  .mrr-section-card__heading {
    flex-basis: auto;
  }

  .mrr-section-card__header {
    flex-direction: column;
    align-items: flex-start;
  }

  .mrr-section-card__actions {
    justify-content: flex-start;
    width: 100%;
  }
}

/* Header color is a static theme token; no color-mix fallback needed. */
</style>
