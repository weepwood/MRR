import { getRequest } from '../index'

export type ReconciliationKind = 'MASTER' | 'STATISTICS' | 'BOX' | 'PATIENT'
export interface ReconciliationRow {
  id: string
  current_archive_id?: string | null
  candidate_archive_id?: string | null
  identity_state: string
  resolution_state: string
  link_state?: string
  proposal_state?: string
  candidate_count_lower_bound: number
  peer_count_lower_bound?: number | null
  rule_version: number
  patient_id_state?: string | null
  patient_name_state?: string | null
  inpatient_department_state?: string | null
  device_id_state?: string | null
  operator_no_state?: string | null
  archive_type_state?: string | null
  archive_date_state?: string | null
  discharge_date_state?: string | null
  page_count_state?: string | null
}
export interface ReconciliationPage {
  rows: ReconciliationRow[]
  upperId: string | null
  nextCursor: string | null
}
export interface StatisticsSupport {
  master_id: string
  support_state: string
  linked_count_lower_bound: number
  consistent_source_count_lower_bound: number
  supporting_source_count_lower_bound: number
  selection_state?: string
  candidate_statistics_id?: string | null
  selection_rule_version?: number
}
export type FusionSourceKind = 'STATISTICS' | 'BOX'
export interface FusionPreview {
  summary: {
    source_id: string
    candidate_archive_id: string | null
    identity_state: string
    resolution_state: string
    plan_state: string
    allocation_state: string
    statistics_count_lower_bound: number | null
    box_count_lower_bound: number | null
    conflicting_count_lower_bound: number | null
    shelf_only_count_lower_bound: number | null
    rule_version: number
  }
  fields: {
    field_name: string
    field_action: string
    distinct_value_count_lower_bound: number | null
  }[]
}
const base = '/api/v1/system/data-relations/reconciliation'
export function getReconciliationRows(kind: ReconciliationKind, after?: string, upper?: string, signal?: AbortSignal) {
  return getRequest<ReconciliationPage>(`${base}/rows`, { params: { kind, after, upper, limit: 50 }, signal, skipGlobalError: true })
}
export function getStatisticsSupport(id: string, signal?: AbortSignal) {
  return getRequest<StatisticsSupport>(`${base}/master/${id}/support`, { signal, skipGlobalError: true })
}

export function getFusionPreview(kind: FusionSourceKind, id: string, signal?: AbortSignal) {
  return getRequest<FusionPreview>(`${base}/sources/${kind}/${id}/fusion-preview`, { signal, skipGlobalError: true })
}
