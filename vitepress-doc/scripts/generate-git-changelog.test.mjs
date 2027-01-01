import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

import {
  chooseCommitRef,
  combineChangelogEntries,
  extractIssueReferences,
  normalizeBranchName,
  normalizeRepositorySlug,
  parseConventionalSubject,
  parseLog,
  renderDocument,
} from './generate-git-changelog.mjs'

test('normalizes SSH and HTTPS GitHub remotes', () => {
  assert.equal(normalizeRepositorySlug('git@github.com:example-owner/MRR.git'), 'example-owner/MRR')
  assert.equal(normalizeRepositorySlug('https://github.com/example-owner/MRR.git'), 'example-owner/MRR')
})

test('normalizes local and remote branch refs', () => {
  assert.equal(normalizeBranchName('refs/remotes/origin/main'), 'main')
  assert.equal(normalizeBranchName('origin/main'), 'main')
  assert.equal(normalizeBranchName('refs/heads/main'), 'main')
})

test('keeps the Windows update script encoded with a UTF-8 BOM', () => {
  const scriptBytes = readFileSync(new URL('../update-changelog.ps1', import.meta.url))

  assert.deepEqual([...scriptBytes.subarray(0, 3)], [0xEF, 0xBB, 0xBF])
})

test('prefers the refreshed remote target branch over the local branch', () => {
  assert.deepEqual(chooseCommitRef({
    currentBranch: 'feature/docs',
    targetBranch: 'main',
    remoteRefAvailable: true,
    remoteRefFresh: true,
  }), {
    ref: 'refs/remotes/origin/main',
    branch: 'main',
    source: 'remote',
  })
})

test('uses an existing remote ref when fetch is unavailable', () => {
  assert.equal(chooseCommitRef({
    currentBranch: 'feature/docs',
    targetBranch: 'main',
    remoteRefAvailable: true,
    remoteRefFresh: false,
  }).source, 'remote-cache')
})

test('falls back to the current local branch only when no remote ref exists', () => {
  assert.deepEqual(chooseCommitRef({
    currentBranch: 'feature/docs',
    targetBranch: 'main',
    remoteRefAvailable: false,
    remoteRefFresh: false,
  }), {
    ref: 'refs/heads/feature/docs',
    branch: 'feature/docs',
    source: 'local',
  })
})

test('parses squash PR numbers and removes the suffix from descriptions', () => {
  assert.deepEqual(parseConventionalSubject('fix(startup): allow slow startup (#164)'), {
    type: 'fix',
    rawType: 'fix',
    scope: 'startup',
    breaking: false,
    description: 'allow slow startup',
    pullRequest: '164',
  })
})

test('keeps the committer timestamp while parsing Git log records', () => {
  const commits = parseLog('abc123\x1fabc123\x1f2026-07-18\x1f2026-07-18T09:10:11+08:00\x1fexample-owner\x1ffix: retain commit time\x1f\x1fparent123\x1e')

  assert.equal(commits[0].date, '2026-07-18')
  assert.equal(commits[0].committedAt, '2026-07-18T09:10:11+08:00')
})

test('uses the China Standard Time date for commits that cross midnight', () => {
  const commits = parseLog('cfe83bb3\x1fcfe83bb3\x1f2026-07-23\x1f2026-07-23T16:48:57Z\x1fexample-owner\x1f发布：确认 MRR 0.7.2 正式资产\x1f\x1fparent123\x1e')

  assert.equal(commits[0].date, '2026-07-24')
  assert.equal(commits[0].committedAt, '2026-07-23T16:48:57Z')
})

test('extracts closing and related issue references with closing taking priority', () => {
  assert.deepEqual(extractIssueReferences(`
Closes #162 and #163
Related to #142
关联 #142 和 #156
Fixes #156
`), [
    { number: 162, relationship: 'closes' },
    { number: 163, relationship: 'closes' },
    { number: 142, relationship: 'related' },
    { number: 156, relationship: 'closes' },
  ])
})

test('enriches commits with PR titles and linked issues without duplicating them', () => {
  const commits = [{
    kind: 'commit',
    hash: 'abc123',
    shortHash: 'abc123',
    date: '2026-07-21',
    author: 'Local Author',
    type: 'merge',
    scope: '',
    breaking: false,
    description: 'Merge pull request #164',
    pullRequest: '164',
  }]
  const githubData = {
    pullRequests: [{
      number: 164,
      title: 'fix(startup): 慢网络启动超时改为可继续等待',
      body: 'Closes #162\nRelated to #142',
      url: 'https://github.com/example-owner/MRR/pull/164',
      mergedAt: '2026-07-21T04:45:41Z',
      mergeCommitSha: 'abc123',
      headSha: 'head123',
      author: 'example-owner',
      labels: [],
    }],
    issues: [
      { number: 162, title: '慢网络启动超时恢复', url: 'https://github.com/example-owner/MRR/issues/162', closedAt: '2026-07-21T04:45:41Z' },
      { number: 142, title: '关联数据治理', url: 'https://github.com/example-owner/MRR/issues/142', closedAt: '2026-07-20T04:45:41Z' },
    ],
  }

  const entries = combineChangelogEntries(commits, githubData, 'example-owner/MRR')
  assert.equal(entries.length, 1)
  assert.equal(entries[0].description, '慢网络启动超时改为可继续等待')
  assert.equal(entries[0].type, 'fix')
  assert.deepEqual(entries[0].issueReferences.map(item => [item.number, item.relationship]), [
    [162, 'closes'],
    [142, 'related'],
  ])
})

test('uses China Standard Time dates for unmatched pull requests and standalone issues', () => {
  const commits = [{
    kind: 'commit',
    hash: 'commit-on-china-date',
    shortHash: 'commit1',
    date: '2026-07-24',
    committedAt: '2026-07-23T16:10:00Z',
    author: 'Local Author',
    type: 'other',
    scope: '',
    breaking: false,
    description: 'commit on China date',
  }]
  const githubData = {
    pullRequests: [{
      number: 999,
      title: 'docs: same China date',
      body: '',
      url: 'https://github.com/example-owner/MRR/pull/999',
      mergedAt: '2026-07-23T16:30:00Z',
      mergeCommitSha: 'different-merge',
      headSha: 'different-head',
      author: 'example-owner',
      labels: [],
    }],
    issues: [{
      number: 998,
      title: 'same China date issue',
      url: 'https://github.com/example-owner/MRR/issues/998',
      closedAt: '2026-07-23T16:45:00Z',
      stateReason: 'completed',
      author: 'example-owner',
    }],
  }

  const entries = combineChangelogEntries(commits, githubData, 'example-owner/MRR')
  const pullRequest = entries.find(entry => entry.kind === 'pull-request')
  const issue = entries.find(entry => entry.kind === 'issue')

  assert.equal(pullRequest?.date, '2026-07-24')
  assert.equal(issue?.date, '2026-07-24')
})

test('renders remote commit source with PR and Issue information', () => {
  const commits = [{
    kind: 'commit',
    hash: 'abc123',
    shortHash: 'abc123',
    date: '2026-07-21',
    author: 'example-owner',
    type: 'fix',
    scope: 'startup',
    breaking: false,
    description: '慢网络启动超时改为可继续等待',
    pullRequest: '164',
    pullRequestUrl: 'https://github.com/example-owner/MRR/pull/164',
    issueReferences: [{
      number: 162,
      relationship: 'closes',
      title: '慢网络启动超时恢复',
      url: 'https://github.com/example-owner/MRR/issues/162',
    }],
  }]

  const rendered = renderDocument({
    commits,
    entries: commits,
    branch: 'feature/docs',
    githubBranch: 'main',
    repositorySlug: 'example-owner/MRR',
    githubStatus: { enabled: true, source: 'api', pullRequestCount: 1, issueCount: 1 },
    commitSource: {
      ref: 'refs/remotes/origin/main',
      branch: 'main',
      source: 'remote',
      historyComplete: true,
    },
  })

  assert.match(rendered, /PR #164/)
  assert.match(rendered, /fix \(startup\) 慢网络启动超时改为可继续等待/)
  assert.match(rendered, /完成 #162：慢网络启动超时恢复/)
  assert.match(rendered, /GitHub 增强：已启用/)
  assert.match(rendered, /Git 提交来源：远程 `origin\/main`（已刷新）/)
  assert.match(rendered, /记录范围：完整提交历史，共 1 条提交/)
  assert.doesNotMatch(rendered, /^- 当前分支：/m)
  assert.match(rendered, /\\update-changelog\.ps1/)
})

test('labels shallow history as partial instead of complete', () => {
  const commits = [{
    kind: 'commit',
    hash: 'abc123',
    shortHash: 'abc123',
    date: '2026-07-24',
    committedAt: '2026-07-24T03:02:56Z',
    type: 'other',
    scope: '',
    breaking: false,
    description: 'shallow history entry',
  }]

  const rendered = renderDocument({
    commits,
    entries: commits,
    branch: 'main',
    githubBranch: 'main',
    repositorySlug: 'example-owner/MRR',
    githubStatus: { enabled: false },
    commitSource: {
      ref: 'refs/remotes/origin/main',
      branch: 'main',
      source: 'remote-cache',
      historyComplete: false,
    },
  })

  assert.match(rendered, /记录范围：当前可用的浅层历史，共 1 条提交/)
  assert.doesNotMatch(rendered, /记录范围：完整提交历史/)
})

test('removes repository URLs and commit identifiers from public history', () => {
  const commits = [{
    kind: 'commit',
    hash: 'fcac92c349388c50440297e474b19f3a4ad7fa29',
    shortHash: 'fcac92c3',
    date: '2026-07-18',
    committedAt: '2026-07-18T09:10:11+08:00',
    author: 'example-owner',
    type: 'merge',
    scope: '',
    breaking: false,
    description: "Merge branch 'main' of https://github.com/example-owner/MRR",
  }]

  const rendered = renderDocument({
    commits,
    entries: commits,
    branch: 'main',
    githubBranch: 'main',
    repositorySlug: 'example-owner/MRR',
    githubStatus: { enabled: false },
    commitSource: {
      ref: 'refs/remotes/origin/main',
      branch: 'main',
      source: 'remote',
      historyComplete: true,
    },
  })

  assert.match(rendered, /Merge branch 'main' of 项目链接/)
  assert.doesNotMatch(rendered, /github\.com|example-owner|fcac92c3/)
})

test('normalizes commit timestamps to China Standard Time', () => {
  const commits = [{
    kind: 'commit',
    hash: 'c4fbe0f6dc7a91fda889599cb711249d20541f48',
    shortHash: 'c4fbe0f6',
    date: '2026-07-24',
    committedAt: '2026-07-24T03:02:56Z',
    type: 'other',
    scope: '',
    breaking: false,
    description: '发布：确认 MRR 0.7.4 正式资产',
  }]

  const rendered = renderDocument({
    commits,
    entries: commits,
    branch: 'main',
    githubBranch: 'main',
    repositorySlug: 'example-owner/MRR',
    githubStatus: { enabled: false },
    commitSource: {
      ref: 'refs/remotes/origin/main',
      branch: 'main',
      source: 'remote',
      historyComplete: true,
    },
  })

  assert.match(rendered, /`11:02` 发布：确认 MRR 0\.7\.4 正式资产/)
})

test('keeps issue topics without contributor identity, credentials or API errors', () => {
  const rendered = renderDocument({
    commits: [],
    entries: [
      { date: '2026-07-21', kind: 'issue', number: 2, title: 'Check owner/project', url: 'https://example.test/private' },
      { date: '2026-07-21', kind: 'commit', type: 'merge', description: 'Merge from person/private-branch of https://user:secret@example.test' },
    ],
    repositorySlug: 'owner/project',
    githubStatus: { enabled: false, reason: 'private-error' },
    branch: 'person/local',
  })
  assert.match(rendered, /已完成 #2：Check MRR/)
  assert.doesNotMatch(rendered, /private|person|secret|example\.test|owner/)
})
