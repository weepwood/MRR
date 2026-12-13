import type { FusionPreview, ReconciliationKind, ReconciliationRow } from '@/api/modules/archive-reconciliation'
import { demoError, demoOk } from './response'

const masters: ReconciliationRow[] = Array.from({ length: 53 }, (_, index) => ({
  id: String(BigInt('9007199254740993') + BigInt(index)),
  identity_state: index === 1 ? 'IDENTITY_INSUFFICIENT' : 'COMPLETE',
  resolution_state: index === 0 ? 'AMBIGUOUS' : index === 1 ? 'IDENTITY_INSUFFICIENT' : 'UNIQUE_MATCH',
  candidate_count_lower_bound: index === 0 ? 2 : index === 1 ? 0 : 1,
  rule_version: 1,
}))
const sources: ReconciliationRow[] = [
  { id: '1', current_archive_id: masters[3].id, candidate_archive_id: masters[2].id, identity_state: 'COMPLETE', resolution_state: 'UNIQUE_MATCH', link_state: 'LINKED_WRONG_TARGET', proposal_state: 'REVIEW_REQUIRED', candidate_count_lower_bound: 1, rule_version: 1, patient_id_state: 'MATCH', patient_name_state: 'DIFFERENT', inpatient_department_state: 'MASTER_EMPTY', device_id_state: 'BOTH_EMPTY', operator_no_state: 'MATCH', archive_type_state: 'SOURCE_EMPTY', archive_date_state: 'MATCH', discharge_date_state: 'INVALID_SOURCE', page_count_state: 'MATCH' },
  { id: '2', current_archive_id: null, candidate_archive_id: null, identity_state: 'COMPLETE', resolution_state: 'NO_MATCH', link_state: 'UNLINKED', proposal_state: 'MASTER_CANDIDATE_REVIEW', candidate_count_lower_bound: 0, rule_version: 1 },
  { id: '3', current_archive_id: masters[4].id, candidate_archive_id: masters[4].id, identity_state: 'COMPLETE', resolution_state: 'UNIQUE_MATCH', link_state: 'LINKED_MATCH', proposal_state: 'ALREADY_LINKED', candidate_count_lower_bound: 1, rule_version: 1 },
  { id: '4', current_archive_id: masters[5].id, candidate_archive_id: masters[5].id, identity_state: 'COMPLETE', resolution_state: 'UNIQUE_MATCH', link_state: 'LINKED_MATCH', proposal_state: 'ALREADY_LINKED', candidate_count_lower_bound: 1, rule_version: 1 },
]
const boxes: ReconciliationRow[] = [{ id: '1', current_archive_id: null, candidate_archive_id: null, identity_state: 'SHELF_ONLY', resolution_state: 'SHELF_ONLY_CANDIDATE', link_state: 'UNLINKED', proposal_state: 'REVIEW_REQUIRED', candidate_count_lower_bound: 1, rule_version: 1 }]
const patients: ReconciliationRow[] = [
  { id: '1', current_archive_id: null, candidate_archive_id: masters[5].id, identity_state: 'COMPLETE', resolution_state: 'UNIQUE_MATCH', link_state: 'UNLINKED', proposal_state: 'PATIENT_LINK_CANDIDATE', candidate_count_lower_bound: 1, peer_count_lower_bound: 1, rule_version: 1 },
  { id: '2', current_archive_id: null, candidate_archive_id: null, identity_state: 'IDENTITY_INSUFFICIENT', resolution_state: 'IDENTITY_INSUFFICIENT', link_state: 'UNLINKED', proposal_state: 'REVIEW_REQUIRED', candidate_count_lower_bound: 0, peer_count_lower_bound: null, rule_version: 1 },
  { id: '3', current_archive_id: null, candidate_archive_id: null, identity_state: 'COMPLETE', resolution_state: 'UNIQUE_MATCH', link_state: 'UNLINKED', proposal_state: 'PATIENT_MULTIPLE_SOURCES', candidate_count_lower_bound: 1, peer_count_lower_bound: 2, rule_version: 1 },
]
const rowsByKind: Record<ReconciliationKind, ReconciliationRow[]> = { MASTER: masters, STATISTICS: sources, BOX: boxes, PATIENT: patients }
export function demoReconciliationRows(query: Record<string, unknown>) {
  const kind = String(query.kind ?? '') as ReconciliationKind
  if (!Object.hasOwn(rowsByKind, kind)) { return demoError(400, '无效对账来源') }
  const all = rowsByKind[kind]
  const upperId = String(query.upper ?? all[all.length - 1]?.id)
  const after = String(query.after ?? '-9223372036854775808')
  const limit = Number(query.limit ?? 50)
  if (!Number.isInteger(limit) || limit < 1 || limit > 100 || !/^-?\d+$/.test(after) || !/^-?\d+$/.test(upperId)) { return demoError(400, '无效对账分页范围') }
  const eligible = all.filter(row => BigInt(row.id) > BigInt(after) && BigInt(row.id) <= BigInt(upperId))
  const rows = eligible.slice(0, limit)
  return demoOk({ rows, upperId, nextCursor: eligible.length > limit ? rows[rows.length - 1].id : null })
}
export function demoStatisticsSupport(id: string) {
  if (!masters.some(row => row.id === id)) { return demoError(404, '当前主档不存在') }
  const single = id === masters[5].id
  const limited = id === masters[4].id
  const uncertain = id === masters[0].id || id === masters[1].id
  return demoOk({
    master_id: id,
    support_state: uncertain ? 'NO_IDENTITY_CONSISTENT_SOURCE' : limited ? 'LIMIT_REACHED' : 'NO_SINGLE_SOURCE_SUPPORT_OBSERVED',
    linked_count_lower_bound: limited ? 51 : single ? 1 : 2,
    consistent_source_count_lower_bound: uncertain ? 0 : limited ? 51 : single ? 1 : 2,
    supporting_source_count_lower_bound: 0,
    selection_state: uncertain ? 'IDENTITY_REVIEW_REQUIRED' : limited ? 'LIMIT_REACHED' : single ? 'SINGLE_SOURCE_CANDIDATE' : 'MULTIPLE_LINKED_SOURCES',
    candidate_statistics_id: single ? '4' : null,
    selection_rule_version: 1,
  })
}

export function demoFusionPreview(kind: string, id: string) {
  if (kind !== 'STATISTICS' && kind !== 'BOX') { return demoError(400, '无效融合来源') }
  const row = rowsByKind[kind].find(item => item.id === id)
  if (!row) { return demoError(404, '当前来源记录不存在') }
  const limited = kind === 'STATISTICS' && id === '3'
  const blocked = kind === 'BOX' || id === '1' || limited
  const fields = ['patient_id', 'patient_name', 'inpatient_department', 'device_id', 'operator_no', 'archive_type', 'archive_date', 'discharge_date', 'page_count']
  const result: FusionPreview = {
    summary: {
      source_id: id,
      candidate_archive_id: row.candidate_archive_id ?? null,
      identity_state: row.identity_state,
      resolution_state: row.resolution_state,
      plan_state: kind === 'BOX' ? 'IDENTITY_REVIEW_REQUIRED' : limited ? 'LIMIT_REACHED' : blocked ? 'EVIDENCE_CONFLICT' : id === '4' ? 'EXISTING_MASTER_REVIEW' : 'CREATE_EVIDENCE_REQUIRED',
      allocation_state: kind === 'BOX' ? 'NOT_CHECKED' : 'UNKNOWN',
      statistics_count_lower_bound: kind === 'BOX' ? null : limited ? 51 : 1,
      box_count_lower_bound: kind === 'BOX' ? null : 0,
      conflicting_count_lower_bound: kind === 'BOX' ? null : id === '1' ? 1 : 0,
      shelf_only_count_lower_bound: kind === 'BOX' ? null : 0,
      rule_version: 1,
    },
    fields: fields.map(field_name => ({
      field_name,
      field_action: blocked ? 'BLOCKED' : field_name === 'page_count' ? 'FILL_REVIEW' : 'NO_SOURCE_VALUE',
      distinct_value_count_lower_bound: blocked ? null : field_name === 'page_count' ? 1 : 0,
    })),
  }
  return demoOk(result)
}
