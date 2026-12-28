import antfu from '@antfu/eslint-config'

export default antfu(
  {
    unocss: true,
    ignores: [
      'public',
      'dist*',
      '**/*.md',
    ],
  },
  {
    rules: {
      'e18e/prefer-static-regex': 'off',
      'eslint-comments/no-unlimited-disable': 'off',
      'curly': ['error', 'all'],
      'style/max-statements-per-line': 'off',
      'ts/no-unused-expressions': ['error', {
        allowShortCircuit: true,
        allowTernary: true,
      }],
    },
  },
  {
    files: ['src/{views,layouts,ui}/**/*.{vue,ts,tsx,js,jsx}'],
    ignores: ['**/__tests__/**', '**/*.{spec,test}.*'],
    rules: {
      'no-restricted-imports': ['error', {
        paths: [{
          name: 'axios',
          allowTypeImports: true,
          allowImportNames: ['isAxiosError'],
          message: '请通过 src/api/modules 使用统一请求实例。',
        }],
      }],
    },
  },
  {
    // Standalone CLI verification uses Node's test runner, not Vitest.
    files: ['scripts/*.test.mjs', 'experiments/design-vocabulary/*.test.mjs'],
    rules: { 'test/no-import-node-test': 'off' },
  },
  {
    // Executable Node ESM measurement entry points intentionally await at
    // module scope and write their measurements to stdout.
    files: [
      'experiments/design-vocabulary/actual-measure.mjs',
      'experiments/design-vocabulary/browser-check.mjs',
      'experiments/design-vocabulary/motion-browser-check.mjs',
      'experiments/design-vocabulary/motion-performance.mjs',
      'experiments/design-vocabulary/workbench-measure.mjs',
    ],
    rules: {
      'antfu/no-top-level-await': 'off',
      'no-console': ['error', { allow: ['log', 'warn', 'error'] }],
    },
  },
  {
    // Match the pinned pnpm 10 policy, not a generic newer-version preset.
    // Never let a lint autofix silently change supply-chain or shell policy.
    files: ['pnpm-workspace.yaml'],
    rules: {
      'pnpm/yaml-enforce-settings': ['error', {
        autofix: false,
        settings: {
          minimumReleaseAge: 10080,
          trustPolicy: 'no-downgrade',
          strictDepBuilds: true,
          verifyDepsBeforeRun: 'prompt',
          engineStrict: true,
        },
        requiredFields: ['overrides', 'patchedDependencies', 'ignoredBuiltDependencies'],
      }],
    },
  },
  {
    files: [
      'src/api/index.ts',
    ],
    rules: {
      'no-console': ['error', { allow: ['warn', 'error', 'info'] }],
    },
  },
  {
    files: [
      'src/**/*.vue',
    ],
    rules: {
      'vue/block-order': ['error', {
        order: ['route', 'script', 'template', 'style'],
      }],
    },
  },
)
