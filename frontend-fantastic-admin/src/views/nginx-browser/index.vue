<script setup lang="ts">
import type { NginxBrowserEntry, NginxBrowserPage, NginxBrowserServer } from '@/api/modules/nginx-browser'
import type { PreviewKind } from '@/components/MrrStorageBrowser/inline-preview'
import { ElMessage } from 'element-plus'
import { Download, ExternalLink, Eye, FolderOpen, Server } from 'lucide-vue-next'
import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from 'vue'
import { browseNginxDirectory, fetchNginxBrowserFile, getNginxBrowserServers } from '@/api/modules/nginx-browser'
import MrrPageHeader from '@/components/MrrPageHeader/index.vue'
import MrrPageShell from '@/components/MrrPageShell/index.vue'
import MrrStorageBrowser from '@/components/MrrStorageBrowser/index.vue'
import { decodePreviewText, inlinePreviewLimit } from '@/components/MrrStorageBrowser/inline-preview'
import MrrStorageInlinePreview from '@/components/MrrStorageBrowser/InlinePreview.vue'
import { locateDirectoryEntry } from '@/components/MrrStorageBrowser/locate-entry'
import { accessDenied, isImage } from '@/components/MrrStorageBrowser/presentation'
import MrrStoragePreview from '@/components/MrrStorageBrowser/Preview.vue'
import MrrWorkspaceSwitch from '@/components/MrrWorkspaceSwitch/index.vue'
import { useMenuStore } from '@/store/modules/menu'
import { formatFileSize } from '@/utils/display-format'
import { availableFileTabBytes, FILE_LIMIT_MESSAGE, NGINX_BROWSER_MAX_FILE_BYTES, showFileInTab } from './opened-files'

defineOptions({ name: 'NginxBrowserPage' })
const menu = useMenuStore()

interface DirectoryLocation {
  server: string
  path: string
  offset: number
}

const PAGE_SIZE = 200
const inlineTypes = new Set(['image/jpeg', 'image/png', 'image/gif', 'image/webp', 'image/bmp', 'image/tiff', 'application/pdf', 'text/plain'])
const servers = ref<NginxBrowserServer[]>([])
const page = ref<NginxBrowserPage>()
const loading = ref(false)
const error = ref('')
const canContinueLookup = ref(false)
const addressInput = ref('')
const localFilter = ref('')
const selectedEntry = ref<NginxBrowserEntry>()
const history = ref<DirectoryLocation[]>([])
let directoryRequest: AbortController | undefined
let retryDirectory: (() => void) | undefined
let resumeDirectory: (() => void) | undefined

const fileLoading = ref(false)
const previewLoading = ref(false)
const previewVisible = ref(false)
const previewFailed = ref(false)
const previewEntry = ref<NginxBrowserEntry>()
const previewUrl = ref('')
let fileRequest: AbortController | undefined
let previewRequest: AbortController | undefined

const currentServer = computed(() => servers.value.find(server => server.key === page.value?.server))
const currentPath = computed(() => page.value?.path ?? '')
const canNextPage = computed(() => Boolean(page.value && page.value.offset + page.value.entries.length < page.value.totalEntries))
const breadcrumbs = computed(() => {
  const crumbs = [{ label: currentServer.value?.name || '根目录', path: '' }]
  let path = ''
  for (const segment of currentPath.value.split('/').filter(Boolean)) {
    path += `${segment}/`
    crumbs.push({ label: segment, path })
  }
  return crumbs
})

function entryLocation(entry: NginxBrowserEntry) {
  return entry.path
}

async function loadInlinePreview(entry: NginxBrowserEntry, kind: PreviewKind, signal: AbortSignal) {
  const server = currentServer.value
  if (!server) {
    throw new Error('No server selected')
  }
  const blob = await fetchNginxBrowserFile(server.key, entry.path, signal, inlinePreviewLimit[kind])
  return kind === 'image' ? blob : decodePreviewText(new Uint8Array(await blob.arrayBuffer()))
}

function beginDirectoryRequest(retry: () => void) {
  directoryRequest?.abort()
  const request = new AbortController()
  directoryRequest = request
  retryDirectory = retry
  loading.value = true
  error.value = ''
  canContinueLookup.value = false
  return request
}

function endDirectoryRequest(request: AbortController) {
  if (directoryRequest === request) {
    directoryRequest = undefined
    loading.value = false
  }
}

async function loadServers() {
  const request = beginDirectoryRequest(() => void loadServers())
  try {
    const response = await getNginxBrowserServers(request.signal)
    if (request.signal.aborted) {
      return
    }
    servers.value = response.data ?? []
    const preferred = servers.value.find(server => server.configured && server.key === 'default')
      ?? servers.value.find(server => server.configured)
    if (preferred) {
      await loadDirectory({ server: preferred.key, path: '', offset: 0 }, [])
    }
  }
  catch (failure) {
    if (!request.signal.aborted) {
      error.value = accessDenied(failure) ? '当前账号没有文件浏览权限。' : '无法读取 Nginx 节点，请重试。'
    }
  }
  finally {
    endDirectoryRequest(request)
  }
}

async function loadDirectory(target: DirectoryLocation, nextHistory: DirectoryLocation[], selectPath?: string) {
  const request = beginDirectoryRequest(() => void loadDirectory(target, nextHistory, selectPath))
  previewVisible.value = false
  fileRequest?.abort()
  try {
    const result = await locateDirectoryEntry(
      target.offset,
      async (offset) => {
        const response = await browseNginxDirectory({ ...target, offset, limit: PAGE_SIZE }, request.signal)
        if (!response.data) {
          throw new Error('目录响应为空')
        }
        return response.data
      },
      directory => selectPath
        ? directory.entries.find(entry =>
            entry.path === selectPath || (entry.directory && entry.path === `${selectPath}/`),
          )
        : undefined,
      (directory) => {
        const nextOffset = directory.offset + directory.entries.length
        return selectPath && directory.entries.length > 0 && nextOffset < directory.totalEntries ? nextOffset : undefined
      },
      request.signal,
    )
    if (!result || request.signal.aborted) {
      return
    }
    const previous = page.value
    page.value = result.page
    history.value = nextHistory
    addressInput.value = result.page.path
    localFilter.value = ''
    selectedEntry.value = undefined
    if (selectPath) {
      const match = result.entry
      if (match?.directory) {
        // 末段带点也可能是目录（如版本号 v1.2）：继续进入它，而不是当文件选中。
        const folderHistory = previous && previous.server === target.server && previous.path === target.path
          ? [...nextHistory, { server: previous.server, path: previous.path, offset: previous.offset }]
          : nextHistory
        await loadDirectory({ server: target.server, path: match.path, offset: 0 }, folderHistory)
        return
      }
      if (!match) {
        const { nextCursor } = result
        if (nextCursor === undefined) {
          ElMessage.warning('未在当前目录中找到该文件，已打开所在目录。')
        }
        else {
          error.value = '已检查一批目录页，还有后续页面可继续定位。'
          canContinueLookup.value = true
          retryDirectory = () => void loadDirectory({ ...target, offset: nextCursor }, nextHistory, selectPath)
        }
      }
      selectedEntry.value = match
    }
  }
  catch (failure) {
    if (!request.signal.aborted) {
      if (accessDenied(failure)) {
        page.value = undefined
        history.value = []
        selectedEntry.value = undefined
        localFilter.value = ''
        error.value = '当前账号没有文件浏览权限。'
      }
      else {
        error.value = page.value
          ? '目录读取失败，仍显示上次成功读取的内容。'
          : '无法读取 Nginx 目录，请重试。'
      }
      addressInput.value = currentPath.value
    }
  }
  finally {
    endDirectoryRequest(request)
  }
}

function refresh() {
  if (page.value) {
    const { server, path, offset } = page.value
    void loadDirectory({ server, path, offset }, history.value)
  }
  else if (error.value && retryDirectory) {
    retryDirectory()
  }
  else {
    void loadServers()
  }
}

function changeServer(server: string) {
  if (servers.value.some(item => item.key === server && item.configured)) {
    void loadDirectory({ server, path: '', offset: 0 }, [])
  }
}

function normalizePath(input: string) {
  const path = input.trim().replace(/^\/+/, '')
  return path && !path.endsWith('/') ? `${path}/` : path
}

// 详情里的「复制路径」给的是文件相对路径（末尾没有斜杠）。若路径栏一律当目录补斜杠，
// 会去请求「…/示例图标.png/」这种不存在的目录，现场表现为「复制了却打不开」。
function looksLikeFile(input: string) {
  if (!input || input.endsWith('/')) {
    return false
  }
  const name = input.slice(input.lastIndexOf('/') + 1)
  return name.includes('.') && !name.startsWith('.')
}

function navigate(input: string) {
  const current = page.value
  if (!current) {
    return
  }
  const raw = input.trim().replace(/^\/+/, '')
  const { server, offset } = current
  if (looksLikeFile(raw)) {
    const parent = raw.slice(0, raw.lastIndexOf('/') + 1)
    const nextHistory = parent === current.path ? history.value : [...history.value, { server, path: current.path, offset }]
    // 进入文件所在目录并选中它，相当于「打开到指定文件」。
    void loadDirectory({ server, path: parent, offset: 0 }, nextHistory, raw)
    return
  }
  const path = normalizePath(raw)
  const nextHistory = path === current.path ? history.value : [...history.value, { server, path: current.path, offset }]
  void loadDirectory({ server, path, offset: 0 }, nextHistory)
}

function goBack() {
  const target = history.value[history.value.length - 1]
  if (target && !loading.value) {
    void loadDirectory(target, history.value.slice(0, -1))
  }
}

function goUp() {
  const path = currentPath.value.replace(/\/$/, '')
  navigate(path.slice(0, path.lastIndexOf('/') + 1))
}

function jumpToPage(target: number) {
  const current = page.value
  if (!current || loading.value || !Number.isSafeInteger(target) || target < 1 || target > Math.max(1, Math.ceil(current.totalEntries / current.limit))) {
    return
  }
  const offset = (target - 1) * current.limit
  if (offset === current.offset) { return }
  void loadDirectory({ server: current.server, path: current.path, offset }, history.value)
}

function selectEntry(entry?: NginxBrowserEntry) {
  if (selectedEntry.value !== entry) {
    previewVisible.value = false
  }
  selectedEntry.value = entry
}

function openEntry(entry: NginxBrowserEntry) {
  if (entry.directory) {
    navigate(entry.path)
  }
  else if (isImage(entry)) {
    void previewFile(entry)
  }
  else {
    void readFile(entry, 'open')
  }
}

async function readFile(entry: NginxBrowserEntry, action: 'open' | 'download') {
  const server = currentServer.value
  if (!server || entry.directory || fileLoading.value) {
    return
  }
  const maxBytes = action === 'open' ? availableFileTabBytes() : NGINX_BROWSER_MAX_FILE_BYTES
  if (maxBytes <= 0 || entry.size > maxBytes) {
    ElMessage.warning(FILE_LIMIT_MESSAGE)
    return
  }
  const request = new AbortController()
  fileRequest = request
  fileLoading.value = true
  const target = action === 'open' ? window.open('about:blank', '_blank') : null
  if (target) {
    target.opener = null
  }
  try {
    const blob = await fetchNginxBrowserFile(server.key, entry.path, request.signal, maxBytes)
    if (request.signal.aborted) {
      target?.close()
      return
    }
    if (target && inlineTypes.has(blob.type.split(';')[0])) {
      showFileInTab(target, blob)
    }
    else {
      target?.close()
      const url = URL.createObjectURL(blob)
      const link = document.createElement('a')
      link.href = url
      link.download = entry.name
      link.click()
      // 下载在 click 时已启动，延迟回收只为兼容启动较慢的内核。
      window.setTimeout(() => URL.revokeObjectURL(url), 60_000)
    }
  }
  catch (failure) {
    target?.close()
    if (!request.signal.aborted) {
      ElMessage.error(failure instanceof RangeError ? FILE_LIMIT_MESSAGE : '文件读取失败，请重试。')
    }
  }
  finally {
    if (fileRequest === request) {
      fileRequest = undefined
      fileLoading.value = false
    }
  }
}

function clearPreview() {
  previewRequest?.abort()
  if (previewUrl.value) {
    URL.revokeObjectURL(previewUrl.value)
  }
  previewUrl.value = ''
  previewEntry.value = undefined
  previewLoading.value = false
  previewFailed.value = false
}

async function previewFile(entry: NginxBrowserEntry) {
  const server = currentServer.value
  if (!server || !isImage(entry)) {
    return
  }
  if (entry.size > NGINX_BROWSER_MAX_FILE_BYTES) {
    ElMessage.warning(FILE_LIMIT_MESSAGE)
    return
  }
  clearPreview()
  const request = new AbortController()
  previewRequest = request
  previewEntry.value = entry
  previewVisible.value = true
  previewLoading.value = true
  try {
    const blob = await fetchNginxBrowserFile(server.key, entry.path, request.signal, NGINX_BROWSER_MAX_FILE_BYTES)
    if (!request.signal.aborted) {
      previewUrl.value = URL.createObjectURL(blob)
    }
  }
  catch (failure) {
    if (!request.signal.aborted) {
      previewFailed.value = true
      if (failure instanceof RangeError) {
        ElMessage.warning(FILE_LIMIT_MESSAGE)
      }
    }
  }
  finally {
    if (!request.signal.aborted) {
      previewLoading.value = false
    }
  }
}

watch(previewVisible, (visible) => {
  if (!visible) {
    clearPreview()
  }
}, { flush: 'sync' })

function cancelRequests() {
  directoryRequest?.abort()
  directoryRequest = undefined
  loading.value = false
  fileRequest?.abort()
  previewVisible.value = false
}

onMounted(() => void loadServers())
onDeactivated(() => {
  if (loading.value) {
    resumeDirectory = page.value ? refresh : retryDirectory
  }
  cancelRequests()
})
onActivated(() => {
  const resume = resumeDirectory
  resumeDirectory = undefined
  resume?.()
})
onBeforeUnmount(cancelRequests)
</script>

<template>
  <MrrPageShell compact>
    <MrrPageHeader
      class="mrr-workspace-header"
      title="Nginx 文件浏览"
      description="浏览已配置图片节点中的目录与文件。"
    >
      <template #badge>
        <el-tag effect="plain" type="info" size="small">
          只读
        </el-tag>
      </template>
      <template v-if="menu.hasWorkspaceSwitch('/nginx-browser')" #actions>
        <MrrWorkspaceSwitch workspace="storage" current="/nginx-browser" />
      </template>
    </MrrPageHeader>

    <MrrStorageBrowser
      v-model:address="addressInput"
      v-model:filter="localFilter"
      :entries="page?.entries ?? []"
      :location="entryLocation"
      :breadcrumbs="breadcrumbs"
      :selected="selectedEntry"
      :page-label="page ? `共 ${page.totalEntries} 项` : '目录内容'"
      :page-number="page ? Math.floor(page.offset / page.limit) + 1 : undefined"
      :max-reachable-page="page ? Math.max(1, Math.ceil(page.totalEntries / page.limit)) : undefined"
      :summary="page ? `${page.loadedDirectories} 个目录 · ${page.loadedFiles} 个文件 · ${formatFileSize(page.loadedBytes)}` : undefined"
      :source-detail="page?.baseUrl ? { label: '查看节点根地址', value: page.baseUrl } : undefined"
      :loading="loading"
      :available="Boolean(page)"
      :can-go-back="history.length > 0"
      :can-go-up="Boolean(currentPath)"
      :can-previous-page="Boolean(page?.offset)"
      :can-next-page="canNextPage"
      :error="error"
      :retry-label="canContinueLookup ? '继续定位' : undefined"
      unavailable-text="没有可用的 Nginx 节点"
      location-label="相对路径"
      @back="goBack"
      @up="goUp"
      @refresh="refresh"
      @retry="retryDirectory?.()"
      @navigate="navigate"
      @select="selectEntry"
      @open="openEntry"
      @jump="jumpToPage"
    >
      <template #source>
        <Server class="source-icon" :size="18" aria-hidden="true" />
        <strong>图片节点</strong>
        <el-select
          :model-value="currentServer?.key"
          class="node-select"
          aria-label="图片节点"
          :disabled="!servers.some(server => server.configured)"
          placeholder="选择节点"
          @change="changeServer"
        >
          <el-option
            v-for="server in servers"
            :key="server.key"
            :label="server.configured ? server.name : `${server.name}（未配置）`"
            :value="server.key"
            :disabled="!server.configured"
          />
        </el-select>
      </template>
      <template #preview="{ entry }">
        <MrrStorageInlinePreview :entry="entry" :paused="loading || previewVisible" :load="loadInlinePreview" @expand="previewFile(entry)" />
      </template>
      <template #actions="{ entry }">
        <el-button v-if="entry.directory" :icon="FolderOpen" type="primary" @click="navigate(entry.path)">
          打开文件夹
        </el-button>
        <template v-else>
          <el-button v-if="isImage(entry)" :icon="Eye" type="primary" @click="previewFile(entry)">
            预览
          </el-button>
          <el-button :icon="ExternalLink" :disabled="fileLoading" @click="readFile(entry, 'open')">
            打开
          </el-button>
          <el-button :icon="Download" :loading="fileLoading" @click="readFile(entry, 'download')">
            下载
          </el-button>
        </template>
      </template>
    </MrrStorageBrowser>

    <MrrStoragePreview
      v-model="previewVisible"
      :name="previewEntry?.name"
      :url="previewUrl"
      :loading="previewLoading"
      :failed="previewFailed"
      @retry="previewEntry && previewFile(previewEntry)"
    />
  </MrrPageShell>
</template>

<style scoped>
.node-select {
  width: 160px;
  max-width: 100%;
}
</style>
