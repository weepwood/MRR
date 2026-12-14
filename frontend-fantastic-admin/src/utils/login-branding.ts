// 仅共享登录页展示文案。联系方式及公开范围由各自的配置协议决定。
export interface LoginBranding {
  systemName: string
  systemShortName: string
  systemEnglishName: string
  organizationName: string
  systemDescription: string
  loginEnvironmentLabel: string
  loginFormDescription: string
  loginHelpText: string
  loginFooterText: string
  loginFeatureEnabled: boolean
  loginFeature1Title: string
  loginFeature1Description: string
  loginFeature2Title: string
  loginFeature2Description: string
  loginFeature3Title: string
  loginFeature3Description: string
}

export const defaultLoginBranding: Readonly<LoginBranding> = {
  systemName: 'MRR 病案文件管理系统',
  systemShortName: 'MRR',
  systemEnglishName: 'Medical Record Repository',
  organizationName: '',
  systemDescription: '面向病案影像、档案记录与运行审计的一体化工作平台。',
  loginEnvironmentLabel: '医院内网系统',
  loginFormDescription: '使用管理员分配的账号进入系统工作区。',
  loginHelpText: '账号创建、角色调整或密码问题请联系系统管理员。',
  loginFooterText: '医院内网部署 · 数据由本地服务管理',
  loginFeatureEnabled: true,
  loginFeature1Title: '统一档案管理',
  loginFeature1Description: '集中检索病案、影像和装箱记录。',
  loginFeature2Title: '运行数据可视化',
  loginFeature2Description: '查看扫描、访问和服务状态。',
  loginFeature3Title: '权限与审计',
  loginFeature3Description: '按角色控制功能并保留访问记录。',
}
