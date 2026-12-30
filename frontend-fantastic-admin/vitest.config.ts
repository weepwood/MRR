import { availableParallelism } from 'node:os'
import path from 'node:path'
import vue from '@vitejs/plugin-vue'
import autoImport from 'unplugin-auto-import/vite'
import { defineConfig } from 'vitest/config'

export default defineConfig({
  plugins: [
    vue(),
    autoImport({
      imports: ['vue', 'vue-router', 'pinia'],
      dirs: ['./src/store/modules', './src/utils/composables'],
    }),
  ],
  resolve: {
    alias: {
      '@': path.resolve(import.meta.dirname, 'src'),
      '#': path.resolve(import.meta.dirname, 'src/types'),
    },
  },
  test: {
    // Reuse workers, not a shared page: each file gets a separate VM and jsdom window.
    // Bound long watch sessions and retain the --pool=forks diagnostic override.
    pool: 'vmThreads',
    // The app entry uses production-only virtual modules. Transform tests on demand.
    deps: { optimizer: { client: { enabled: false } } },
    isolate: true,
    vmMemoryLimit: '512MB',
    // Bound local parallelism by available CPUs. Shared CI builds still pass an explicit worker limit.
    maxWorkers: Math.min(6, availableParallelism()),
    environment: 'jsdom',
    globals: true,
    restoreMocks: true,
    // Node 25+ 内置的 Web Storage 会遮住 jsdom 的 localStorage，见 vitest.setup.ts
    setupFiles: ['./vitest.setup.ts'],
    include: ['src/**/*.test.ts', 'src/**/*.test.tsx'],
    coverage: {
      provider: 'v8',
      reportsDirectory: 'coverage',
      reporter: ['text', 'json-summary', 'lcov', 'html'],
      include: ['src/**/*.{ts,tsx,vue}'],
      exclude: [
        'src/**/*.d.ts',
        'src/**/*.test.{ts,tsx}',
        'src/**/__mocks__/**',
        'src/mock/**',
        'src/types/**',
        'src/router/routes/**',
        'src/router/generated/**',
      ],
    },
  },
})
