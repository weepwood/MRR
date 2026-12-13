<script setup lang="ts">
import type { DropdownInstance } from 'element-plus'
import { onBeforeUnmount, onDeactivated, ref } from 'vue'

defineOptions({ name: 'MrrCommandMenu', inheritAttrs: false })

const props = defineProps<{ popperClass?: string }>()
const dropdown = ref<DropdownInstance>()
let open = false
let anchor: HTMLElement | undefined

function detach() {
  open = false
  document.removeEventListener('keydown', dismiss, true)
}

function dismiss(event: KeyboardEvent) {
  if (!open || event.key !== 'Escape' || !anchor?.isConnected) { return }
  const target = event.target
  // The parent dialog may reclaim focus while the teleported menu is entering.
  // Do not consume Escape in a different dialog or an unrelated control.
  const content = dropdown.value?.contentRef
  const dialog = anchor.closest('[role="dialog"]')
  if (target instanceof Node && target !== document.body
    && !anchor.contains(target) && !content?.contains(target) && !dialog?.contains(target)) { return }
  event.preventDefault()
  event.stopImmediatePropagation()
  detach()
  dropdown.value?.handleClose()
  anchor.focus({ preventScroll: true })
}

function onVisibleChange(visible: boolean) {
  if (!visible) {
    detach()
    anchor = undefined
    return
  }
  const root = dropdown.value?.$el
  anchor = root instanceof HTMLElement ? root.querySelector<HTMLElement>('[aria-haspopup="menu"]') ?? undefined : undefined
  if (!anchor) { return }
  open = true
  document.addEventListener('keydown', dismiss, true)
}

onDeactivated(() => {
  detach()
  dropdown.value?.handleClose()
  anchor = undefined
})
onBeforeUnmount(detach)
</script>

<template>
  <el-dropdown
    ref="dropdown"
    v-bind="$attrs"
    trigger="click"
    placement="bottom-end"
    :show-arrow="false"
    :popper-class="['mrr-command-menu', props.popperClass || '']"
    @visible-change="onVisibleChange"
  >
    <slot />
    <template #dropdown>
      <slot name="dropdown" />
    </template>
  </el-dropdown>
</template>
