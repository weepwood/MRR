import { mount } from '@vue/test-utils'
import { describe, expect, it } from 'vitest'
import MrrPageHeader from '../MrrPageHeader/index.vue'

const stubs = { FaIcon: true }

describe('mrrPageHeader', () => {
  it('所有页头采用唯一公共类', () => {
    const wrapper = mount(MrrPageHeader, { props: { title: '用户管理' }, global: { stubs } })
    expect(wrapper.get('h1').text()).toBe('用户管理')
    expect(wrapper.classes()).toContain('mrr-page-header')
  })

  it('标题、说明与插槽结构不变', () => {
    const wrapper = mount(MrrPageHeader, {
      props: { title: '记录管理', description: '按完整编号检索扫描记录' },
      slots: { meta: '<span class="meta-stub">自动刷新</span>', actions: '<button>导出</button>' },
      global: { stubs },
    })
    expect(wrapper.classes()).toContain('mrr-page-header')
    expect(wrapper.get('h1').text()).toBe('记录管理')
    expect(wrapper.get('.mrr-page-header__description').text()).toBe('按完整编号检索扫描记录')
    expect(wrapper.find('.mrr-page-header__meta .meta-stub').exists()).toBe(true)
    expect(wrapper.find('.mrr-page-header__aside button').exists()).toBe(true)
  })

  it('工作区入口与任务操作分组且只挂载一次', () => {
    const wrapper = mount(MrrPageHeader, {
      props: { title: '运维诊断中心' },
      slots: {
        workspace: '<button>维护操作</button>',
        actions: '<button>刷新看板</button>',
      },
      global: { stubs },
    })
    expect(wrapper.findAll('button').map(button => button.text())).toEqual(['维护操作', '刷新看板'])
    expect(wrapper.get('.mrr-page-header__workspace').text()).toBe('维护操作')
    expect(wrapper.findAll('h1')).toHaveLength(1)
  })
})
