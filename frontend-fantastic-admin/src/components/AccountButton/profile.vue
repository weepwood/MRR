<script setup lang="ts">
import EditPasswordForm from '@/components/AccountForm/EditPasswordForm.vue'
import MrrDialog from '@/components/MrrDialog/index.vue'

const open = defineModel<boolean>({ default: false })
const formId = `profile-password-${useId()}`
const loading = ref(false)
</script>

<template>
  <MrrDialog v-model="open" title="个人设置" width="460px" align-center :close-on-click-overlay="false" :close-on-press-escape="false" class="mrr-profile-dialog">
    <EditPasswordForm v-model:loading="loading" :form-id="formId" />
    <template #footer>
      <el-button class="min-w-20" :auto-insert-space="false" :loading="loading" native-type="submit" type="primary" :form="formId">
        保存
      </el-button>
    </template>
  </MrrDialog>
</template>
