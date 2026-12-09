<script setup lang="ts">
import { onBeforeUnmount } from 'vue'
import { cancelActionDialogs, currentActionDialog } from './index'
import Panel from './Panel.vue'

// Each request owns its input, transition and closed callback. Cancelling the
// queue removes the old panel instead of reusing it for another request.
onBeforeUnmount(cancelActionDialogs)
</script>

<template>
  <Panel v-if="currentActionDialog" :key="currentActionDialog.id" :request="currentActionDialog" />
</template>
