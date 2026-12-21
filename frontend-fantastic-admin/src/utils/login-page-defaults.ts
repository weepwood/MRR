import type { LoginBranding } from './login-branding'
import { defaultLoginBranding } from './login-branding'

export interface LoginPageSettings extends LoginBranding {
  systemAdminContactVisible: boolean
  systemAdminDisplayName: string
  systemAdminDepartment: string
  systemAdminPhone: string
  systemAdminExtension: string
  systemAdminEmail: string
  systemAdminServiceHours: string
  systemAdminDescription: string
}

export const DEFAULT_LOGIN_PAGE_SETTINGS: LoginPageSettings = {
  ...defaultLoginBranding,
  systemAdminContactVisible: false,
  systemAdminDisplayName: '系统管理员',
  systemAdminDepartment: '信息科',
  systemAdminPhone: '',
  systemAdminExtension: '',
  systemAdminEmail: '',
  systemAdminServiceHours: '',
  systemAdminDescription: '',
}
