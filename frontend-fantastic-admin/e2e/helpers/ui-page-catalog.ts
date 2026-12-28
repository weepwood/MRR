export interface ReviewPage {
  key: string
  path: string
  heading: string
  entry?: string
  destination?: string
  anonymous?: boolean
}

// 标题按实际任务确认。路由元数据可能是菜单简称，不能替代用户看到的 H1。
const routes = [
  ['/', '管理概览'],
  ['/settings', '系统设置'],
  ['/login-settings', '系统设置', '/settings?section=login-support'],
  ['/records', '扫描页数据'],
  ['/patients', '患者管理'],
  ['/archive-workbench', '病案工作台'],
  ['/statistics', '病案扫描统计'],
  ['/statistics-archives', '病案数据'],
  ['/statistics-detail', '统计明细'],
  ['/records-statistics', '病案扫描统计', '/statistics'],
  ['/archive/embed', '影像档案袋'],
  ['/archive-boxes', '档案装箱管理'],
  ['/data-exchange', '数据导入导出'],
  ['/data-relations', '病案工作台'],
  ['/operations-center', '运维诊断中心'],
  ['/database-browse', '数据表浏览'],
  ['/logs', '日志管理'],
  ['/runtime-errors', '运行错误中心'],
  ['/audit-images', '病案图片访问审计'],
  ['/monitoring', '系统与数据库监控'],
  ['/response-analysis', '系统与数据库监控', '/monitoring#response-analysis'],
  ['/oss-browser', 'OSS 文件浏览'],
  ['/oss-migration', 'OSS 迁移管理'],
  ['/users', '用户管理'],
  ['/permissions', '权限管理'],
  ['/ocr-batches', '历史影像识别'],
  ['/auth-test', '认证与外部访问测试台'],
  ['/ui-components', 'UI 组件'],
  ['/help', '帮助与文档'],
  ['/nginx-browser', 'Nginx 文件浏览'],
] as const

export const workspacePages: ReviewPage[] = routes.map(([path, heading, destination]) => ({
  key: path.slice(1).replaceAll('/', '-') || 'home',
  path,
  heading,
  destination,
}))

export const uiPages: ReviewPage[] = [
  ...workspacePages,
  { key: 'print-settings', entry: '/settings?section=print', path: '/settings', heading: '系统设置' },
  { key: 'archive-settings', entry: '/settings?section=archive', path: '/settings', heading: '系统设置' },
  { key: 'login', path: '/login', heading: 'MRR 病案文件管理系统', anonymous: true },
  { key: 'status', path: '/status', heading: '所有服务正常运行', anonymous: true },
  { key: 'idcard', path: '/idcard', heading: '病案图像查询' },
  { key: 'id-result', path: '/idcard', heading: '病案图像查询结果' },
  { key: 'id-legacy', entry: '/idcard/synthetic-invalid', path: '/idcard/:idCard', heading: '病案图像查询', destination: '/idcard' },
  { key: 'archive', path: '/archive', heading: '影像档案袋' },
  { key: 'archive-result', entry: '/archive?bah=00800001', path: '/archive', heading: '影像档案袋' },
  { key: 'external', entry: '/archive?external=ticket&bah=00009301', path: '/archive', heading: '外部影像档案袋', anonymous: true },
  { key: 'exit', entry: '/archive/external?exit=1', path: '/archive/external', heading: '退出外部调阅', anonymous: true },
  { key: 'password', entry: '/records', path: '/password/change-required', heading: '首次登录，请设置新密码' },
  { key: 'forbidden', path: '/users', heading: '暂无访问权限' },
  { key: 'missing', entry: '/synthetic-missing-route', path: '/:all(.*)*', heading: '页面不存在' },
  { key: 'reload', path: '/reload', heading: '帮助与文档', destination: '/help' },
]

export function selectCases<T extends { key: string }>(choices: T[], input?: string) {
  if (input === undefined) { return choices }
  const keys = input.split(',').map(key => key.trim())
  if (keys.some(key => !choices.some(item => item.key === key)) || new Set(keys).size !== keys.length) {
    throw new Error('审查范围包含未知、空白或重复的项目')
  }
  return choices.filter(item => keys.includes(item.key))
}
