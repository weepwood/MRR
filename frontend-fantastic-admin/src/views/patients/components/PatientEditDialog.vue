<script setup lang="ts">
import type { FormInstance, FormRules } from 'element-plus'
import type { PatientRecord, PatientUpdatePayload } from '@/api/modules/patients'
import { ElMessage } from 'element-plus'
import { computed, onScopeDispose, reactive, ref, watch } from 'vue'
import { updatePatient } from '@/api/modules/patients'
import MrrDialog from '@/components/MrrDialog/index.vue'
import { useUserStore } from '@/store/modules/user'
import useAuth from '@/utils/composables/useAuth'
import { admissionTimeError, patientSourceHint } from '@/utils/patient-source'

interface PatientEditForm {
  bah: string
  sjh: string
  name: string
  idCard: string
  ruyuan: string | null
  admissiontime: string | null
  department: string
  bingqu: string
  chuangwei: string
}

const props = defineProps<{
  modelValue: boolean
  patient?: PatientRecord
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  'saved': [patient: PatientRecord]
}>()

const formRef = ref<FormInstance>()
const saving = ref(false)
const userStore = useUserStore()
const { auth } = useAuth()
const allowed = () => userStore.isSessionVerified && auth('record:read') && auth('record:edit')
let generation = 0
let editEpoch: number | undefined

function invalidate(resetSaving = true) {
  generation++
  editEpoch = undefined
  if (resetSaving) { saving.value = false }
}
const form = reactive<PatientEditForm>({
  bah: '',
  sjh: '',
  name: '',
  idCard: '',
  ruyuan: '',
  admissiontime: '',
  department: '',
  bingqu: '',
  chuangwei: '',
})

const sourceHint = computed(() => patientSourceHint(form.ruyuan, form.admissiontime, form.sjh))
// Keep the input stable while editing a legacy clock, including fractional seconds.
const clockOnly = computed(() => /^\d{1,2}:/.test(props.patient?.admissiontime?.trim() ?? ''))

const rules: FormRules<PatientEditForm> = {
  bah: [
    { required: true, message: '请输入病案号', trigger: 'blur' },
    { max: 2000, message: '病案号长度不能超过 2000 个字符', trigger: 'blur' },
  ],
  admissiontime: [
    {
      validator: (_rule, value, done) => {
        const error = admissionTimeError(form.ruyuan, value)
        if (error) { done(new Error(error)) }
        else { done() }
      },
      trigger: 'blur',
    },
  ],
}

function fillForm(patient?: PatientRecord) {
  form.bah = patient?.bah ?? ''
  form.sjh = patient?.sjh ?? ''
  form.name = patient?.name ?? ''
  form.idCard = patient?.idCard ?? ''
  form.ruyuan = patient?.ruyuan ?? ''
  form.admissiontime = patient?.admissiontime ?? ''
  form.department = patient?.department ?? ''
  form.bingqu = patient?.bingqu ?? ''
  form.chuangwei = patient?.chuangwei ?? ''
  formRef.value?.clearValidate()
}

function normalizeOptional(value: string | null) {
  const normalized = value?.trim()
  return normalized || null
}

function closeDialog() {
  // Invalidate writes immediately, but do not repaint the departing form.
  invalidate(false)
  emit('update:modelValue', false)
}

function afterDialogClosed() {
  // A cancelled leave must never clear a newly opened draft.
  if (props.modelValue) { return }
  invalidate()
  fillForm()
}

async function submit() {
  if (saving.value || !props.modelValue || !allowed() || editEpoch !== userStore.sessionEpoch) { return }
  const id = props.patient?.id
  if (!id) {
    ElMessage.error('患者记录缺少 ID，无法保存')
    return
  }
  const token = generation
  const epoch = editEpoch
  const isCurrent = () => generation === token && userStore.sessionEpoch === epoch
    && props.modelValue && props.patient?.id === id && allowed()

  // Lock the entire validation + write sequence, not just the HTTP request.
  saving.value = true
  try {
    const valid = await formRef.value?.validate().catch(() => false)
    if (!valid || !isCurrent()) { return }

    const payload: PatientUpdatePayload = {
      expectedVersion: props.patient?.editVersion,
      bah: form.bah.trim(),
      // Do not clear a value that an older API did not return.
      sjh: props.patient?.sjh === undefined && !form.sjh.trim() ? undefined : form.sjh.trim(),
      name: normalizeOptional(form.name),
      idCard: normalizeOptional(form.idCard),
      ruyuan: normalizeOptional(form.ruyuan),
      admissiontime: normalizeOptional(form.admissiontime),
      department: normalizeOptional(form.department),
      bingqu: normalizeOptional(form.bingqu),
      chuangwei: normalizeOptional(form.chuangwei),
    }

    const response = await updatePatient(id, payload)
    if (!isCurrent()) { return }
    if (response.data?.id !== id) {
      ElMessage.error('无法确认保存结果，请重新查询并核对患者记录')
      return
    }
    ElMessage.success('患者信息保存成功')
    emit('saved', response.data)
    closeDialog()
  }
  catch {
    // The existing API layer reports current request failures. Keep the draft for retry.
  }
  finally {
    if (isCurrent()) { saving.value = false }
  }
}

watch(
  () => [props.modelValue, props.patient] as const,
  ([visible, patient], previous) => {
    if (visible && allowed()) {
      invalidate()
      editEpoch = userStore.sessionEpoch
      fillForm(patient)
    }
    else if (!allowed() || patient !== previous?.[1]) {
      // Authorization/identity changes are not visual close requests.
      invalidate()
      fillForm()
    }
    else {
      invalidate(false)
    }
  },
  { immediate: true, flush: 'sync' },
)

watch([() => userStore.sessionEpoch, allowed], () => {
  invalidate()
  fillForm()
}, { flush: 'sync' })

onScopeDispose(() => { invalidate(); fillForm() })
</script>

<template>
  <MrrDialog
    align-center
    :model-value="modelValue"
    title="编辑患者信息"
    width="min(720px, 92vw)"
    destroy-on-close
    :close-on-click-overlay="false"
    :close-on-press-escape="!saving"
    :closable="!saving"
    @close="closeDialog"
    @closed="afterDialogClosed"
  >
    <el-alert
      title="保存仅更新来源记录，不自动建立病案关联；已关联记录请通过数据治理修改。"
      type="info"
      show-icon
      :closable="false"
      class="edit-alert"
    />

    <el-alert v-if="sourceHint" :title="sourceHint" type="warning" :closable="false" show-icon class="edit-alert" />

    <el-form ref="formRef" :model="form" :rules="rules" :disabled="saving" label-position="top" class="mrr-edit-form mrr-edit-form--paired">
      <h3 class="mrr-edit-form__section">
        患者基本信息
      </h3>
      <el-form-item label="病案号" prop="bah">
        <el-input v-model="form.bah" clearable autocomplete="off" />
      </el-form-item>
      <el-form-item label="来源上架号（选填）" prop="sjh">
        <el-input v-model="form.sjh" clearable autocomplete="off" placeholder="仅填写实际来源编号" />
      </el-form-item>
      <el-form-item label="姓名" prop="name">
        <el-input v-model="form.name" clearable autocomplete="off" />
      </el-form-item>
      <el-form-item label="身份证号" prop="idCard" class="mrr-edit-form__full">
        <el-input v-model="form.idCard" clearable autocomplete="off" />
      </el-form-item>
      <h3 class="mrr-edit-form__section">
        入院信息
      </h3>
      <el-form-item label="入院日期" prop="ruyuan">
        <el-date-picker
          v-model="form.ruyuan"
          type="date"
          value-format="YYYY-MM-DD"
          placeholder="选择入院日期"
          clearable
        />
      </el-form-item>
      <el-form-item label="入院时间" prop="admissiontime">
        <el-input v-if="clockOnly" v-model="form.admissiontime" clearable placeholder="时:分，可含秒" />
        <el-date-picker
          v-else
          v-model="form.admissiontime"
          type="datetime"
          value-format="YYYY-MM-DD HH:mm:ss"
          placeholder="选择入院时间"
          clearable
        />
      </el-form-item>
      <h3 class="mrr-edit-form__section">
        科室与床位
      </h3>
      <el-form-item label="科室" prop="department">
        <el-input v-model="form.department" clearable autocomplete="off" />
      </el-form-item>
      <el-form-item label="病区" prop="bingqu">
        <el-input v-model="form.bingqu" clearable autocomplete="off" />
      </el-form-item>
      <el-form-item label="床位" prop="chuangwei">
        <el-input v-model="form.chuangwei" clearable autocomplete="off" />
      </el-form-item>
    </el-form>

    <template #footer>
      <el-button :disabled="saving" @click="closeDialog">
        取消
      </el-button>
      <el-button type="primary" :loading="saving" @click="submit">
        保存修改
      </el-button>
    </template>
  </MrrDialog>
</template>

<style scoped>
.edit-alert {
  margin-bottom: var(--mrr-space-4);
}
</style>
