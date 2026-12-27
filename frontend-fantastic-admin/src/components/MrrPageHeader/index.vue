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

    <div v-if="$slots.workspace" class="mrr-page-header__aside mrr-page-header__workspace">
      <slot name="workspace" />
    </div>
    <div v-if="$slots.actions" class="mrr-page-header__aside">
      <slot name="actions" />
    </div>
  </header>
</template>
