<script setup lang="ts">
import { useSlots } from '@/slots'
import AppSetting from '../../AppSetting/index.vue'
import ColorScheme from './ColorScheme/index.vue'
import Fullscreen from './Fullscreen/index.vue'
import NavSearch from './NavSearch/index.vue'
import PageReload from './PageReload/index.vue'

defineOptions({
  name: 'ToolbarRightSide',
})

const settingsStore = useSettingsStore()
</script>

<template>
  <div class="toolbar-action-group">
    <NavSearch v-if="settingsStore.settings.toolbar.navSearch" />
    <Fullscreen v-if="settingsStore.settings.toolbar.fullscreen" />
    <PageReload v-if="settingsStore.settings.toolbar.pageReload" />
    <ColorScheme v-if="settingsStore.settings.toolbar.colorScheme" />
    <AppSetting />
    <component :is="useSlots('toolbar-end')" />
  </div>
</template>

<style scoped>
.toolbar-action-group {
  display: flex;
  gap: var(--mrr-space-1);
  align-items: center;
}

.toolbar-action-group :deep(.mrr-toolbar-search) {
  margin-inline: 0;
}
</style>
