import { defineFakeRoute } from 'vite-plugin-fake-server/client'
import { demoArchiveBoxStore as store } from '../mock-support/archive-box-store'
import { demoError, demoOk, demoPage } from '../mock-support/response'

function save(payload: Record<string, unknown>, id?: number) {
  try {
    return demoOk(store.save(payload, id))
  }
  catch (error) {
    return demoError(400, error instanceof Error ? error.message : '装箱操作失败')
  }
}

function decode(value: unknown) {
  const raw = String(value ?? '')
  try { return decodeURIComponent(raw) }
  catch { return raw }
}

function lookup(body: { items?: { sjh: string, bah?: string }[] }) {
  if (!Array.isArray(body?.items) || !body.items.length || body.items.length > 200) { return demoError(400, '请提供 1–200 行编号') }
  const records = store.list()
  return demoOk(body.items.map(({ sjh, bah }) => {
    const rows = records.filter(row => row.sjh === sjh)
    if (rows.length !== 1) { return { sjh, bah, status: rows.length ? 'AMBIGUOUS' : 'NOT_FOUND' } }
    const row = rows[0]
    if (bah && bah !== row.bah) { return { sjh, bah, status: 'MISMATCH' } }
    return { sjh, bah: row.bah, boxNo: row.boxNo, status: row.status }
  }))
}

export default defineFakeRoute([
  {
    url: '/api/v1/archive-box-records/batch-lookup',
    method: 'post',
    response: ({ body }) => lookup(body),
  },
  {
    url: '/api/v1/archive-box-records/batch-lookup/export',
    method: 'post',
    response: ({ body }) => lookup(body),
  },
  {
    url: '/api/v1/archive-box-records',
    response: ({ query }) => demoOk(demoPage(store.list(query), query.page, query.size)),
  },
  {
    url: '/api/v1/archive-box-records/summary',
    response: () => demoOk(store.summary()),
  },
  {
    url: '/api/v1/archive-box-records/boxes',
    response: ({ query }) => demoOk(demoPage(store.groups(query.keyword), query.page, query.size)),
  },
  {
    url: '/api/v1/archive-box-records/record/:code',
    response: ({ params }) => demoOk(store.byCode(decode(params.code))),
  },
  {
    url: '/api/v1/archive-box-records/box/:boxNo',
    response: ({ params }) => demoOk(store.byBox(decode(params.boxNo))),
  },
  {
    url: '/api/v1/archive-box-records/:id',
    response: ({ params }) => {
      const row = store.get(Number(params.id))
      return row ? demoOk(row) : demoError(404, '未找到装箱记录')
    },
  },
  {
    url: '/api/v1/archive-box-records',
    method: 'post',
    response: ({ body }) => save(body),
  },
  {
    url: '/api/v1/archive-box-records/:id',
    method: 'put',
    response: ({ params, body }) => store.get(Number(params.id)) ? save(body, Number(params.id)) : demoError(404, '未找到装箱记录'),
  },
  {
    url: '/api/v1/archive-box-records/:id',
    method: 'delete',
    response: ({ params, headers }) => {
      const id = Number(params.id)
      if (!store.get(id)) { return demoError(404, '未找到装箱记录') }
      const version = headers['x-record-version'] ?? headers['X-Record-Version']
      return typeof version === 'string' && store.remove(id, version)
        ? demoOk('删除成功')
        : demoError(409, '装箱记录已变更，请刷新核对后重新确认删除')
    },
  },
])
