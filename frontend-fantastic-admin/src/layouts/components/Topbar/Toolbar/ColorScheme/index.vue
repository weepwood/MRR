<script setup lang="ts">
import { switchTiming } from '@/utils/motion-preference'

defineOptions({
  name: 'ColorScheme',
})

const settingsStore = useSettingsStore()

function toggleColorScheme(event: MouseEvent) {
  const timing = switchTiming(document.documentElement, 'overlay')
  if (!document.startViewTransition || !timing) {
    settingsStore.currentColorScheme && settingsStore.setColorScheme(settingsStore.currentColorScheme === 'dark' ? 'light' : 'dark')
    return
  }
  const target = event.currentTarget as HTMLElement
  const { left, top, width, height } = target.getBoundingClientRect()
  const x = left + width / 2
  const y = top + height / 2
  const endRadius = Math.hypot(
    Math.max(x, innerWidth - x),
    Math.max(y, innerHeight - y),
  )
  const ratioX = (100 * x) / innerWidth
  const ratioY = (100 * y) / innerHeight
  const referR = Math.hypot(innerWidth, innerHeight) / Math.SQRT2
  const ratioR = (100 * endRadius) / referR
  const transition = document.startViewTransition(async () => {
    settingsStore.currentColorScheme && settingsStore.setColorScheme(settingsStore.currentColorScheme === 'dark' ? 'light' : 'dark')
    await nextTick()
  })
  transition.ready.then(() => {
    const clipPath = [
      `circle(0% at ${ratioX}% ${ratioY}%)`,
      `circle(${ratioR}% at ${ratioX}% ${ratioY}%)`,
    ]
    document.documentElement.animate(
      {
        clipPath: settingsStore.currentColorScheme === 'light' ? clipPath : clipPath.reverse(),
      },
      {
        ...timing,
        fill: 'both',
        pseudoElement: settingsStore.currentColorScheme === 'light' ? '::view-transition-new(root)' : '::view-transition-old(root)',
      },
    )
  }, (error: unknown) => {
    // 连续切换时，浏览器会取消上一轮截图，主题更新本身仍会完成。
    if (!(error instanceof DOMException && error.name === 'AbortError')) { throw error }
  })
}
</script>

<template>
  <el-button
    class="mrr-migrated-toolbar mrr-toolbar-icon"
    text

    :aria-label="settingsStore.currentColorScheme === 'dark' ? '切换为亮色主题' : '切换为暗色主题'"
    :title="settingsStore.currentColorScheme === 'dark' ? '切换为亮色主题' : '切换为暗色主题'"
    @click="toggleColorScheme"
  >
    <FaIcon
      :name="{
        light: 'i-lucide:sun',
        dark: 'i-lucide:moon',
      }[settingsStore.currentColorScheme!]" class="size-4"
    />
  </el-button>
</template>
