<script setup lang="ts">
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import { isAdminUser } from '@/utils/session'
import OssFileExplorer from '@/views/oss-migration/components/OssFileExplorer.vue'
import OssCredentialDialog from './OssCredentialDialog.vue'

defineOptions({ name: 'OssBrowserPage' })
const credentialDialog = ref<InstanceType<typeof OssCredentialDialog>>()
</script>

<template>
  <MrrPageShell>
    <MrrPageHeader
      title="OSS 文件浏览"
      description="浏览受管 Bucket 中的目录与对象。"
    >
      <template #badge>
        <el-tag effect="plain" type="info" size="small">
          只读
        </el-tag>
      </template>
      <template #actions>
        <el-button v-if="isAdminUser()" @click="credentialDialog?.open()">
          配置 OSS 存储
        </el-button>
      </template>
    </MrrPageHeader>
    <OssCredentialDialog v-if="isAdminUser()" ref="credentialDialog" />
    <OssFileExplorer />
  </MrrPageShell>
</template>
