import { execFileSync } from 'node:child_process'
import fs from 'node:fs'
import path from 'node:path'
import process from 'node:process'
import { defineConfig, loadEnv } from 'vite'
import pkg from './package.json' with { type: 'json' }
import { browserBuildTargets } from './vite/browser-targets.ts'
import createVitePlugins from './vite/plugins.ts'

interface ReleaseBaseline {
  database: {
    minimumCompatibleMigration: string
    maximumCompatibleMigration: string
    backwardCompatibleWithPreviousApplication: boolean
  }
  applicationRollback: {
    allowed: boolean
    reason: string
  }
  configuration: {
    schemaVersion: number
  }
}

const repositoryRoot = path.resolve(import.meta.dirname, '..')

function readProductVersion(): string {
  const version = fs.readFileSync(path.join(repositoryRoot, 'VERSION'), 'utf8').trim()
  if (!version) {
    throw new Error('Repository root VERSION is empty')
  }
  return version
}

function readReleaseBaseline(): ReleaseBaseline {
  return JSON.parse(
    fs.readFileSync(path.join(repositoryRoot, 'release-baseline.json'), 'utf8'),
  ) as ReleaseBaseline
}

function resolveGitCommit(): string {
  const injectedCommit = process.env.MRR_GIT_COMMIT || process.env.GITHUB_SHA
  if (injectedCommit) {
    return injectedCommit
  }
  try {
    return execFileSync('git', ['rev-parse', 'HEAD'], {
      cwd: repositoryRoot,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    }).trim()
  }
  catch {
    return 'unknown'
  }
}

function resolveProxyOrigin(target: string): string | undefined {
  try {
    return new URL(target).origin
  }
  catch {
    return undefined
  }
}

function getVueFiles(directory: string): string[] {
  return fs.readdirSync(directory, { withFileTypes: true }).flatMap((entry) => {
    const entryPath = path.join(directory, entry.name)
    if (entry.isDirectory()) {
      return getVueFiles(entryPath)
    }
    return entry.isFile() && entry.name.endsWith('.vue') ? [entryPath] : []
  })
}

function getElementPlusStyleImports(): string[] {
  const componentNames = new Set<string>()
  const componentTag = /<\s*(?:el-([\da-z-]+)|El([A-Z]\w*))/g

  for (const file of getVueFiles(path.resolve(import.meta.dirname, 'src'))) {
    const source = fs.readFileSync(file, 'utf8')
    for (const [, kebabName, pascalName] of source.matchAll(componentTag)) {
      const componentName = kebabName ?? pascalName
        .replace(/[A-Z]/g, letter => `-${letter.toLowerCase()}`)
        .replace(/^-/, '')
      if (componentName) {
        componentNames.add(componentName)
      }
    }
  }

  // These styles are imported by the UI provider or Element Plus internals,
  // rather than appearing as component tags in Vue templates.
  for (const componentName of ['base', 'image-viewer', 'loading', 'message', 'message-box']) {
    componentNames.add(componentName)
  }

  return [...componentNames].map(componentName => `element-plus/es/components/${componentName}/style/css`)
}

// https://vitejs.dev/config/
export default defineConfig(({ mode, command }) => {
  const env = loadEnv(mode, process.cwd())
  const proxyOrigin = resolveProxyOrigin(env.VITE_APP_API_BASEURL)
  const elementPlusStyleImports = command === 'serve' ? getElementPlusStyleImports() : []
  const productVersion = readProductVersion()
  const releaseBaseline = readReleaseBaseline()
  const gitCommit = resolveGitCommit()
  const buildTime = process.env.MRR_BUILD_TIME || new Date().toISOString()
  // 全局 scss 资源
  const scssResources: string[] = []
  fs.readdirSync('src/assets/styles/resources').forEach((dirname) => {
    if (fs.statSync(`src/assets/styles/resources/${dirname}`).isFile()) {
      scssResources.push(`@use "/src/assets/styles/resources/${dirname}" as *;`)
    }
  })
  return {
    // GitHub Pages 项目站点使用 /MRR/，不影响医院内网正式部署。
    base: mode === 'pages' ? '/MRR/' : '/',
    // ElementPlusResolver adds style deep imports while transforming lazy pages.
    // Scan Vue templates to include those paths in the initial optimizer pass;
    // the existing app build remains tree-shaken.
    optimizeDeps: {
      include: elementPlusStyleImports,
    },
    // 开发服务器选项 https://cn.vitejs.dev/config/server-options
    server: {
      open: true,
      // Local by default; trusted LAN debugging requires an explicit --host override.
      host: '127.0.0.1',
      port: 9200,
      // Mock 模式由 vite-plugin-fake-server 直接处理 /proxy 请求，不再创建后端代理。
      proxy: env.VITE_BUILD_MOCK === 'true'
        ? undefined
        : {
            '/proxy': {
              target: env.VITE_APP_API_BASEURL,
              changeOrigin: command === 'serve' && env.VITE_OPEN_PROXY === 'true',
              rewrite: path => path.replace(/\/proxy/, ''),
              // 外部影像会话 Cookie 由后端限制在 /api/v1/external/archive。
              // 开发环境经 /proxy 转发时，浏览器请求路径包含 /proxy，必须同步
              // 改写 Cookie Path，否则兑换成功后后续 context/images 请求不会携带会话。
              cookiePathRewrite: {
                '/api/v1/external/archive': '/proxy/api/v1/external/archive',
              },
              configure(proxy) {
                // 浏览器访问的是 http://localhost:9200/proxy，Vite 使用 changeOrigin
                // 转发后 Host 会变成后端地址，但原始 Origin 仍是 9200。Spring CORS
                // 会把这种开发代理请求误判为未授权跨域并在登录控制器前返回 403。
                // 仅开发代理改写 Origin，不扩大后端正式环境的 CORS 白名单。
                if (!proxyOrigin) {
                  return
                }
                proxy.on('proxyReq', (proxyRequest, request) => {
                  if (request.headers.origin) {
                    proxyRequest.setHeader('origin', proxyOrigin)
                  }
                })
              },
            },
          },
    },
    // 构建选项 https://cn.vitejs.dev/config/build-options
    build: {
      // JavaScript 目标和运行时 polyfill 由 @vitejs/plugin-legacy 的
      // modernTargets 统一生成；CSS 单独固定目标并使用 Lightning CSS
      // 降级媒体查询范围语法等 Chrome 86 不支持的写法。
      cssTarget: browserBuildTargets,
      cssMinify: 'lightningcss',
      outDir: mode === 'production' ? 'dist' : `dist-${mode}`,
      sourcemap: env.VITE_BUILD_SOURCEMAP === 'true',
      rolldownOptions: {
        output: {
          // Vue 核心是所有页面的稳定公共依赖，单独分组便于长期缓存。
          // 其余依赖交给 Rolldown 按实际引用关系拆分，避免把仅在懒加载
          // 页面使用的 Element Plus、表单和 UI 模块合并进首屏 vendor。
          codeSplitting: {
            minSize: 20_000,
            groups: [
              {
                name: 'vendor-vue',
                test: /node_modules[\\/](?:@vue[\\/]|vue[\\/]|vue-router[\\/]|pinia[\\/])/,
                priority: 40,
              },
            ],
          },
        },
      },
    },
    define: {
      __SYSTEM_INFO__: JSON.stringify({
        product: {
          name: 'MRR',
          version: productVersion,
          gitCommit,
          buildTime,
          database: releaseBaseline.database,
          applicationRollback: releaseBaseline.applicationRollback,
          configurationSchemaVersion: releaseBaseline.configuration.schemaVersion,
        },
        template: {
          version: pkg.version,
        },
        runtimeDependencies: {
          'vue': pkg.dependencies.vue,
          'vue-router': pkg.dependencies['vue-router'],
          'pinia': pkg.dependencies.pinia,
          'element-plus': pkg.dependencies['element-plus'],
          'echarts': pkg.dependencies.echarts,
        },
      }),
    },
    plugins: createVitePlugins(mode, command === 'build'),
    resolve: {
      alias: {
        '@': path.resolve(import.meta.dirname, 'src'),
        '#': path.resolve(import.meta.dirname, 'src/types'),
      },
    },
    css: {
      preprocessorOptions: {
        scss: {
          additionalData: scssResources.join(''),
        },
      },
    },
  }
})
