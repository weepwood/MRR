<script setup lang="ts">
import type { MrrTableAction } from './types'
import { computed, inject } from 'vue'
import { mrrDataTablePanelLoadingKey } from '../MrrDataTablePanel/context'
import MrrTooltip from '../MrrTooltip/index.vue'

const props = withDefaults(defineProps<{
  actions: MrrTableAction[]
  maxInline?: number
  moreLabel?: string
  appearance?: 'quiet' | 'default'
  permissionChecker?: (permission: string | string[]) => boolean
}>(), {
  maxInline: 2,
  moreLabel: '更多操作',
  appearance: 'quiet',
})

const emit = defineEmits<{
  select: [key: string]
}>()

const panelLoading = inject(mrrDataTablePanelLoadingKey, computed(() => false))

const availableActions = computed(() => props.actions.filter((action) => {
  if (action.visible === false) {
    return false
  }
  if (!action.permission) {
    return true
  }
  return Boolean(props.permissionChecker?.(action.permission))
}))

const orderedActions = computed(() => {
  const inline = availableActions.value.filter(action => action.placement === 'inline')
  const automatic = availableActions.value.filter(action => !action.placement || action.placement === 'auto')
  const overflow = availableActions.value.filter(action => action.placement === 'overflow')
  return [...inline, ...automatic, ...overflow]
})

const inlineActions = computed(() => orderedActions.value
  .slice(0, Math.max(0, props.maxInline)))

const inlineKeys = computed(() => new Set(inlineActions.value.map(action => action.key)))
const overflowActions = computed(() => orderedActions.value.filter(action => !inlineKeys.value.has(action.key)))

function actionTooltip(action: MrrTableAction) {
  return action.disabled && action.disabledReason ? action.disabledReason : action.label
}

function handleAction(action: MrrTableAction) {
  if (panelLoading.value || action.disabled || action.loading) {
    return
  }
  emit('select', action.key)
}

function handleOverflowCommand(key: string) {
  const action = overflowActions.value.find(item => item.key === key)
  if (action) {
    handleAction(action)
  }
}

defineExpose({ availableActions, inlineActions, overflowActions })
</script>

<template>
  <div v-if="availableActions.length" class="mrr-table-actions" :class="{ 'mrr-table-actions--quiet': props.appearance === 'quiet' }" @click.stop>
    <MrrTooltip
      v-for="action in inlineActions"
      :key="action.key"
      :content="actionTooltip(action)"
      placement="top"
    >
      <span
        v-if="panelLoading || action.disabled || action.loading"
        class="mrr-table-actions__button-wrap"
        :tabindex="action.disabled && action.disabledReason ? 0 : undefined"
        :role="action.disabled && action.disabledReason ? 'group' : undefined"
        :aria-label="action.disabled && action.disabledReason ? `${action.label}：${action.disabledReason}` : undefined"
      >
        <el-button
          text
          circle
          :aria-label="action.label"
          :aria-busy="action.loading ? 'true' : 'false'"
          disabled
          :loading="action.loading"
          class="mrr-table-actions__button"
          :class="`mrr-table-actions__button--${action.tone || 'default'}`"
          @click="handleAction(action)"
        >
          <FaIcon v-if="!action.loading" :name="action.icon" />
        </el-button>
      </span>
      <el-button
        v-else
        text
        circle
        :aria-label="action.label"
        aria-busy="false"
        class="mrr-table-actions__button"
        :class="`mrr-table-actions__button--${action.tone || 'default'}`"
        @click="handleAction(action)"
      >
        <FaIcon :name="action.icon" />
      </el-button>
    </MrrTooltip>

    <el-dropdown
      v-if="overflowActions.length"
      trigger="click"
      placement="bottom-end"
      :teleported="true"
      :popper-class="props.appearance === 'quiet' ? 'mrr-table-action-menu--quiet' : undefined"
      :show-arrow="props.appearance !== 'quiet'"
      :disabled="panelLoading"
      :hide-on-click="true"
      @command="handleOverflowCommand"
    >
      <el-button
        text
        circle
        :aria-label="moreLabel"
        :disabled="panelLoading"
        class="mrr-table-actions__button mrr-table-actions__button--more"
        @click.stop
      >
        <FaIcon name="i-lucide:ellipsis" />
      </el-button>

      <template #dropdown>
        <el-dropdown-menu class="mrr-table-actions__menu">
          <el-dropdown-item
            v-for="action in overflowActions"
            :key="action.key"
            :command="action.key"
            :disabled="panelLoading || action.disabled || action.loading"
            :title="action.disabledReason || action.label"
            :class="[`mrr-table-actions__menu-item--${action.tone || 'default'}`]"
          >
            <FaIcon :name="action.icon" class="mrr-table-actions__menu-icon" />
            <span>{{ action.label }}</span>
            <FaIcon v-if="action.loading" name="i-lucide:loader-circle" class="mrr-table-actions__menu-loading animate-spin" />
          </el-dropdown-item>
        </el-dropdown-menu>
      </template>
    </el-dropdown>
  </div>
</template>

<style scoped>
.mrr-table-actions {
  display: inline-flex;
  gap: 4px;
  align-items: center;
  justify-content: center;
  min-width: 0;
  margin-inline: -10px;
  white-space: nowrap;
}

.mrr-table-actions__button-wrap {
  display: inline-flex;
}

.mrr-table-actions__button-wrap:focus-visible {
  outline: 2px solid var(--mrr-ring);
  outline-offset: 2px;
  border-radius: var(--mrr-radius-sm);
}

.mrr-table-actions__button {
  width: var(--mrr-control-height);
  height: var(--mrr-control-height);
  padding: 0;
  margin: 0;
  font-size: 16px;
  color: var(--mrr-muted-foreground);
  background: color-mix(in srgb, var(--mrr-muted) 68%, transparent);
  border-radius: var(--mrr-radius-md);
}

.mrr-table-actions__button:hover,
.mrr-table-actions__button:focus-visible {
  color: var(--mrr-foreground);
  background: var(--mrr-muted);
}

.mrr-table-actions__button--primary {
  color: var(--mrr-primary);
  background: color-mix(in srgb, var(--mrr-primary) 9%, var(--mrr-card));
}

.mrr-table-actions__button--success {
  color: var(--el-color-success);
  background: color-mix(in srgb, var(--el-color-success) 10%, var(--mrr-card));
}

.mrr-table-actions__button--warning {
  color: var(--el-color-warning-dark-2);
  background: color-mix(in srgb, var(--el-color-warning) 12%, var(--mrr-card));
}

.mrr-table-actions__button--danger {
  color: var(--mrr-destructive);
  background: color-mix(in srgb, var(--mrr-destructive) 10%, var(--mrr-card));
}

.mrr-table-actions__button--more {
  color: var(--mrr-muted-foreground);
  background: transparent;
}

.mrr-table-actions__button--more:hover,
.mrr-table-actions__button--more:focus-visible {
  background: var(--mrr-muted);
}

.mrr-table-actions__button:focus-visible {
  /* --mrr-ring 在 browser-compatibility.css 里已被重设为 var(--color-primary)，
   * 这里不能再自算 color-mix，否则 86 上整条 outline 失效、键盘焦点完全不可见。 */
  outline: 2px solid var(--mrr-ring);
  outline-offset: 2px;
}

.mrr-table-actions__button.is-disabled {
  opacity: 0.48;
}

:global(.mrr-table-actions__menu) {
  min-width: 168px;
  padding: 8px;
}

:global(.mrr-table-actions__menu .el-dropdown-menu__item) {
  gap: var(--mrr-space-2);
}

:global(.mrr-table-actions__menu-item--danger) {
  color: var(--mrr-destructive) !important;
}

:global(.mrr-table-actions__menu-item--warning) {
  color: var(--el-color-warning-dark-2) !important;
}

:global(.mrr-table-actions__menu-item--success) {
  color: var(--el-color-success) !important;
}

.mrr-table-actions__menu-icon {
  flex: 0 0 auto;
  font-size: 17px;
}

.mrr-table-actions__menu-loading {
  margin-left: auto;
  animation: mrr-table-actions-spin var(--mrr-motion-loop) linear infinite;
}

@keyframes mrr-table-actions-spin {
  to { transform: rotate(360deg); }
}

/* Chrome 86 回退：4 个 tone 变体的底色在 86 上会整条失效，行内按钮只剩 16px 图标，
 * 可点区域与操作类型都不再可辨。复用 tones.css 的 tone-soft（已有静态定义）。 */
@supports not (color: color-mix(in srgb, #000 50%, #fff)) {
  .mrr-table-actions__button {
    background: var(--mrr-muted);
  }

  .mrr-table-actions__button--primary {
    background: var(--mrr-tone-primary-soft);
  }

  .mrr-table-actions__button--success {
    background: var(--mrr-tone-success-soft);
  }

  .mrr-table-actions__button--warning {
    background: var(--mrr-tone-warning-soft);
  }

  .mrr-table-actions__button--danger {
    background: var(--mrr-tone-danger-soft);
  }
}

/* Quiet rows: same footprint and icon weight; destructive/approval colors remain semantic. */
.mrr-table-actions--quiet .mrr-table-actions__button {
  background: transparent;
  border-radius: var(--mrr-radius-sm);
}

.mrr-table-actions--quiet .mrr-table-actions__button--primary {
  color: var(--mrr-muted-foreground);
}

.mrr-table-actions--quiet .mrr-table-actions__button:not(.is-disabled):hover,
.mrr-table-actions--quiet .mrr-table-actions__button:not(.is-disabled):focus-visible {
  background: var(--mrr-muted);
}
</style>
