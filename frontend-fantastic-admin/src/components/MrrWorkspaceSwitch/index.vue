<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { useRouter } from 'vue-router'
import { workspaces } from '@/store/menu-workspaces'
import { useMenuStore } from '@/store/modules/menu'

const props = defineProps<{ workspace: keyof typeof workspaces, current: string }>()
const router = useRouter()
const menu = useMenuStore()
const workspace = computed(() => workspaces[props.workspace])
const options = computed(() => {
  const entry = menu.workspaceEntry[props.current]
  const paths = entry ? menu.workspacePaths[entry] : undefined
  return workspace.value.views.filter(view => paths?.includes(view.value))
})

// Element Plus 在 change 中会重置原生 radio；提交路由后还原本页状态，
// 防止 KeepAlive 复用离开前已取消选中的输入框。仅当前切换可接管焦点。
const pending = ref<string>()
async function switchView(path: string | number | boolean) {
  if (typeof path !== 'string' || !options.value.some(view => view.value === path)) { return }
  const group = `[data-workspace-switch="${props.workspace}"]`
  const hadFocus = !!document.activeElement?.closest(group)
  pending.value = path
  try {
    const failure = await router.push(path)
    if (failure || !hadFocus || pending.value !== path) { return }
    await nextTick()
    if (router.currentRoute.value.path === path && document.activeElement === document.body) {
      document.querySelector<HTMLInputElement>(`${group} input:checked`)?.focus({ preventScroll: true })
    }
  }
  finally {
    if (pending.value === path) { pending.value = undefined }
  }
}
</script>

<template>
  <el-segmented
    v-if="options.length > 1"
    :data-workspace-switch="props.workspace" :model-value="pending ?? current" :aria-label="workspace.label" :options="options"
    @update:model-value="switchView"
  />
</template>
