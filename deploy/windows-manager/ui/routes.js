import {LayoutDashboard,Stethoscope,DatabaseBackup,Settings2,ServerCog,ListChecks,History,Activity,Monitor,Images,ServerCrash,HeartPulse,FileText,CalendarClock,HardDrive,Database,Network,SlidersHorizontal,PackageCheck,ShieldCheck,RadioTower,ClipboardList,BellRing,FolderClock,ChartNoAxesCombined,ArrowUpCircle,Clock3} from 'lucide-vue-next'
export const roots=[
 ['run','运行概览',LayoutDashboard],['trouble','故障排查',Stethoscope],
 ['protect','备份与恢复',DatabaseBackup],['settings','设置与升级',Settings2]
]
export const items=[
 ['home','run','服务控制',ServerCog,'启动、暂停访问、重启或停止 MRR','启停 维护 开机 关机 服务停止 恢复访问 关闭 后端 网关'],
 ['tasks','run','业务任务',ListChecks,'停机前检查是否还有任务在执行','排空 停机 队列'],
 ['logs','run','操作记录',History,'查看操作结果与脱敏摘要','日志 历史 导出 操作日志 最近操作 审计'],
 ['client','trouble','网页打不开',Monitor,'客户端检测，检查院内访问地址','访问失败 白屏 网络 连不上 客户端访问检测 网址打不开 页面打不开 打不开网页 异机故障提醒'],
 ['health','trouble','数据库异常',Database,'检查服务、连接、磁盘和日志','数据库健康诊断 PostgreSQL 主库 阻塞 连接不上 数据库故障'],
 ['incident','trouble','服务启动失败',ServerCrash,'定位网关或后端故障，尝试单项恢复','故障恢复 服务停止 启动失败'],
 ['scan','trouble','影像无法调阅',Images,'检查影像节点与业务连接','影像调阅异常 业务巡检 影像打不开'],
 ['diagnostics','trouble','本机体检',Stethoscope,'检查服务、端口与版本，预览脱敏报告','检查与诊断 环境预检 自检 报告 一键体检'],
 ['alerts','trouble','告警记录',BellRing,'查看异常、复查与确认恢复','告警中心 报警 认领'],
 ['duty','trouble','巡检概览',Activity,'查看巡检与容量的详细结果','运维概览 业务巡检'],
 ['shift','trouble','值班交接',ClipboardList,'查看未处理事项和交接摘要','值守交接 交班'],
 ['pick','protect','按时间恢复',Clock3,'在临时库中找回误删的数据','找回数据 误删 恢复数据 数据恢复 恢复到指定时间 时间点 回退 回滚 PITR 数据库恢复 找回病案 误操作'],
 ['localVault','protect','本机备份计划',CalendarClock,'每周全量、持续日志和保留份数','本机物理备份 WAL 日志归档 备份时间 自动备份 定时备份 滚动备份 立即全量备份'],
 ['storage','protect','存储空间',ChartNoAxesCombined,'磁盘余量、备份时效和演练提醒','容量与备份 磁盘空间 硬盘不足'],
 ['archives','protect','单库备份与演练',FileText,'立即导出、登记外部备份或验证还原','数据库备份 立即备份 手动备份 逻辑备份 恢复演练 单库导出 dump'],
 ['daily','protect','定时导出单库',FolderClock,'单独安排逻辑备份的频率和保留份数','定时备份 定时导出 每日 每周'],
 ['vault','protect','异机备份',HardDrive,'在另一台电脑上接收备份','备份机 远程 异机物理备份'],
 ['config','settings','业务配置',SlidersHorizontal,'查看和编辑系统参数、影像节点与密钥','配置管理 编辑配置 密码 配置验收 变更'],
 ['ports','settings','更换端口',Network,'检查占用，修改入口、业务和管理端口','端口设置 修改端口 端口号 网址'],
 ['single','settings','数据库管理',Database,'接入已有数据库，配置专用账号','数据库配置 数据库连接 PostgreSQL 账号'],
 ['copies','settings','配置历史',History,'比较以前的配置，恢复到指定版本','配置改错 恢复设置 配置恢复 恢复配置 配置备份 还原配置 配置备份与恢复'],
 ['watch','settings','巡检与提醒',RadioTower,'关窗后继续检查，设置提醒条件','后台值守 定时巡检 自动巡检 监控 通知'],
 ['deploy','settings','版本升级',ArrowUpCircle,'核对离线包与升级条件','更新 部署 安装与升级 安装与部署 发布 ZIP']
].map(([id,parent,name,icon,detail,alias])=>({id,parent,name,icon,detail,alias}))
export const route=id=>items.find(x=>x.id===id)
export const rootName=id=>roots.find(x=>x[0]===id)?.[1]
export const start=['run','trouble','deploy','diagnostics','logs','client','vault','incident','home']
export const available=fresh=>fresh?items.filter(x=>start.includes(x.id)).map(x=>x.id==='deploy'?{...x,name:'全新安装',detail:'先预检，再安装空白服务器'}:x):items
export const selectParent=(id,fresh)=>fresh&&id==='vault'?'trouble':fresh&&id==='deploy'?'run':route(id)?.parent||id
export const cases=[['running','日常运行'],['lost','误删数据'],['stop','数据库停止'],['gap','日志缺段'],['space','恢复空间不足'],['auth','连接权限异常'],['damage','数据盘故障'],['dump','只有单库备份'],['short','回放未到目标'],['duty','影像调阅异常'],['verifyConfig','配置待验收'],['maintenance','维护中'],['fresh','全新服务器']].map(([value,label])=>({value,label}))
export const dbCases=['lost','stop','gap','space','auth','damage','dump','short']
