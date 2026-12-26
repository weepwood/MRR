<script setup lang="ts">
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrWorkspaceSwitch from '@/components/MrrWorkspaceSwitch/index.vue'
import OssCapabilityDialog from '@/features/storage/OssCapabilityDialog.vue'
import OssFileExplorer from '@/features/storage/OssFileExplorer.vue'
import { useMenuStore } from '@/store/modules/menu'
import { isAdminUser } from '@/utils/session'
import OssCredentialDialog from './OssCredentialDialog.vue'

defineOptions({ name: 'OssBrowserPage' })
const menu = useMenuStore()
const credentialDialog = ref<InstanceType<typeof OssCredentialDialog>>()
const capabilityDialog = ref<InstanceType<typeof OssCapabilityDialog>>()
</script>

<template>
  <MrrPageShell compact>
    <MrrPageHeader
      class="mrr-workspace-header"
      title="OSS 文件浏览"
      description="浏览受管 Bucket 中的目录与对象。"
    >
      <template #badge>
        <el-tag effect="plain" type="info" size="small">
          只读
        </el-tag>
      </template>
      <template v-if="menu.hasWorkspaceSwitch('/oss-browser')" #actions>
        <MrrWorkspaceSwitch workspace="storage" current="/oss-browser" />
      </template>
    </MrrPageHeader>
    <OssCapabilityDialog v-if="isAdminUser()" ref="capabilityDialog" />
    <OssCredentialDialog v-if="isAdminUser()" ref="credentialDialog" />
    <OssFileExplorer>
      <template v-if="isAdminUser()" #source-actions>
        <el-button @click="capabilityDialog?.open()">
          存储能力检测
        </el-button>
        <el-button @click="credentialDialog?.open()">
          配置 OSS 存储
        </el-button>
      </template>
    </OssFileExplorer>
  </MrrPageShell>
</template>
