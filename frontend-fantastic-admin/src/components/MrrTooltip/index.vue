<script setup lang="ts">
import type { ElTooltipProps, TooltipInstance } from 'element-plus'

defineOptions({ name: 'MrrTooltip', inheritAttrs: false })

withDefaults(defineProps<{
  content?: string
  placement?: ElTooltipProps['placement']
  showAfter?: number
  disabled?: boolean
  ariaLabel?: string
}>(), {
  placement: 'top',
  showAfter: 300,
})

const tooltip = ref<TooltipInstance>()

let shown = false

function dismiss(event: KeyboardEvent) {
  // Do not consume Escape: an enclosing dialog may also need it.
  // onClose cancels the pending delayed onOpen as well as the visible tip.
  if (event.key === 'Escape') {
    tooltip.value?.onClose(event)
    unlisten()
  }
}
function listen() {
  document.addEventListener('keydown', dismiss)
}
function unlisten() {
  document.removeEventListener('keydown', dismiss)
}
function beforeShow() {
  shown = true
  listen()
}
function beforeHide() {
  shown = false
  unlisten()
}
function leavePending() {
  if (!shown) { unlisten() }
}

// Register only when an actual trigger is active, including the show delay.
// Avoid installing a document listener for every idle table action.
watch(() => tooltip.value?.popperRef?.triggerRef, (trigger, _, onCleanup) => {
  if (!(trigger instanceof HTMLElement)) { return }
  trigger.addEventListener('mouseenter', listen)
  trigger.addEventListener('focus', listen)
  trigger.addEventListener('mouseleave', leavePending)
  trigger.addEventListener('blur', leavePending)
  onCleanup(() => {
    trigger.removeEventListener('mouseenter', listen)
    trigger.removeEventListener('focus', listen)
    trigger.removeEventListener('mouseleave', leavePending)
    trigger.removeEventListener('blur', leavePending)
    beforeHide()
  })
}, { flush: 'post' })
onDeactivated(() => {
  tooltip.value?.onClose()
  beforeHide()
})
onBeforeUnmount(unlisten)
</script>

<template>
  <el-tooltip
    v-if="!disabled"
    ref="tooltip"
    v-bind="$attrs"
    :content="content"
    :placement="placement"
    :show-after="showAfter"
    :hide-after="0"
    :aria-label="ariaLabel"
    :trigger="['hover', 'focus']"
    :trigger-keys="[]"
    :show-arrow="false"
    :offset="4"
    effect="light"
    popper-class="mrr-tooltip"
    @before-show="beforeShow"
    @before-hide="beforeHide"
  >
    <slot />
    <template v-if="$slots.content" #content>
      <slot name="content" />
    </template>
  </el-tooltip>
  <slot v-else />
</template>
