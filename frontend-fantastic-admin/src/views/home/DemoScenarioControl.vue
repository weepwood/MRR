<script setup lang="ts">
import type { DemoScenario } from '@/mock-support/scenarios'
import { ElMessage } from 'element-plus'
import { ref } from 'vue'
import { DEMO_SCENARIOS, pagesScenarioStorage, readScenario, writeScenario } from '@/mock-support/scenarios'
import { actionDialog, ActionDialogCancelled } from '@/ui/components/ActionDialog'

const selected = ref<DemoScenario>(readScenario(pagesScenarioStorage()))
const busy = ref(false)

async function applyScenario(value: DemoScenario, restore = false) {
  if (busy.value) { return }
  busy.value = true
  try {
    const label = DEMO_SCENARIOS.find(item => item.value === value)?.label ?? value
    await actionDialog.confirm(
      `将${restore ? '恢复为' : '切换为'}「${label}」。重新加载后，当前演示业务修改和任务进度会丢失。不会影响生产数据或其他浏览器设置。`,
      restore ? '恢复默认场景' : '切换演示场景',
      { confirmButtonText: '确认重新加载', cancelButtonText: '取消', type: 'warning' },
    )
    if (!writeScenario(pagesScenarioStorage(), value)) {
      ElMessage.error('浏览器存储不可用，未切换演示场景')
      return
    }
    window.location.reload()
  }
  catch (error) {
    if (!(error instanceof ActionDialogCancelled)) {
      ElMessage.error('演示场景操作未能完成，请重试。')
    }
  }
  finally {
    busy.value = false
  }
}
</script>

<template>
  <section class="demo-scenario" aria-label="演示场景控制">
    <div class="demo-scenario__info">
      <div class="demo-scenario__heading">
        <FaIcon name="i-lucide:flask-conical" aria-hidden="true" />
        <span>演示场景</span>
      </div>
      <p class="demo-scenario__note">
        仅使用合成数据；刷新保留场景，业务修改不跨会话保存。
      </p>
      <p class="demo-scenario__description" aria-live="polite">
        {{ DEMO_SCENARIOS.find(item => item.value === selected)?.description }}
      </p>
    </div>
    <div class="demo-scenario__actions">
      <el-select v-model="selected" aria-label="选择演示场景" class="demo-scenario__select" :disabled="busy">
        <el-option v-for="item in DEMO_SCENARIOS" :key="item.value" :label="item.label" :value="item.value" />
      </el-select>
      <div class="demo-scenario__buttons">
        <el-button type="primary" :disabled="busy" @click="applyScenario(selected)">
          应用场景
        </el-button>
        <el-button :disabled="busy" @click="applyScenario('standard', true)">
          恢复默认
        </el-button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.demo-scenario {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-3) var(--mrr-space-5);
  align-items: center;
  justify-content: space-between;
  padding: var(--mrr-card-inset-compact) var(--mrr-card-inset);
  color: var(--mrr-foreground);
  background: var(--mrr-card);
  border: 1px solid var(--mrr-border);
  border-radius: var(--mrr-radius-card);
}

.demo-scenario__info {
  flex: 1 1 280px;
  min-width: 0;
}

.demo-scenario__heading {
  display: flex;
  gap: var(--mrr-space-2);
  align-items: center;
  font-size: var(--mrr-font-size-md);
  font-weight: 600;
  line-height: 1.5;
}

.demo-scenario__note,
.demo-scenario__description {
  margin: var(--mrr-space-1) 0 0;
  font-size: var(--mrr-font-size-xs);
  line-height: 1.5;
  color: var(--mrr-muted-foreground);
}

.demo-scenario__actions {
  display: flex;
  flex: 0 1 auto;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  align-items: center;
  min-width: 0;
  max-width: 100%;
}

.demo-scenario__select {
  flex: 1 1 200px;
  width: 220px;
  min-width: 0;
  max-width: 100%;
}

.demo-scenario__buttons {
  display: flex;
  flex-wrap: wrap;
  gap: var(--mrr-space-2);
  max-width: 100%;
}

.demo-scenario__buttons :deep(.el-button + .el-button) {
  margin-left: 0;
}

@media (max-width: 760px) {
  .demo-scenario__actions {
    flex-basis: 100%;
  }
}
</style>
