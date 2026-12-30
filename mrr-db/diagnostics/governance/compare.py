"""Compare two 02-summary.csv files locally. No connections or source record processing."""
import argparse
import csv
import re
from pathlib import Path

HEADERS = ['source', 'scope', 'link_state', 'finding', 'row_count', 'next_step']
SOURCES = ('主档', '住院', '统计', '扫描', '装箱')
CROSS = {
    ('证件', '上架号组', 'PATIENT_SHELF_ID_CONFLICT'): '同上架号不同证件组',
    ('证件', '住院行', 'DOCUMENT_MISSING'): '住院缺证件',
    ('证件', '住院行', 'DOCUMENT_FORMAT'): '证件格式待核',
    ('住院', '主档组', 'MULTIPLE_PATIENT_LINKS'): '主档多登记组',
    ('统计', '统计行', 'NO_ACTIVE_SCAN'): '已挂主档无有效扫描的统计行',
}
LINKS = {'UNLINKED', 'ORPHAN', 'LINKED_MATCH', 'LINKED_WRONG_TARGET',
         'LINKED_CODE_CONFLICT', 'LINKED_UNVERIFIED'}
REASONS = {'UNIQUE_MATCH', 'SHELF_ONLY_CANDIDATE', 'AMBIGUOUS', 'CODE_CONFLICT',
           'NO_MATCH', 'INVALID_CODE', 'IDENTITY_INSUFFICIENT'}


def check(valid):
    if not valid:
        raise ValueError()


def read_summary(path):
    totals, cross, seen = {}, {}, set()
    parts = {key: {} for key in SOURCES}
    with path.open(encoding='utf-8-sig', newline='') as report:
        reader = csv.reader(report)
        check(next(reader, None) == HEADERS)
        for source, scope, link, reason, value, _ in reader:
            check(re.fullmatch('[0-9]{1,20}', value))
            n = int(value)
            key = (source, scope, link, reason)
            check(key not in seen)
            seen.add(key)
            if link == 'CROSS_CHECK':
                check((source, scope, reason) in CROSS)
                cross[source, scope, reason] = n
                continue
            check(source in SOURCES)
            if link == 'TOTAL':
                check(scope == '全部' and reason == 'ALL')
                totals[source] = n
                continue
            scopes = {'扫描': {'有效', '失效', '状态未知'}, '装箱': {'正常', '其他状态'}}
            check(scope in scopes.get(source, {'全部'}))
            check(reason in REASONS and link in ({'MASTER_UNIQUE', 'MASTER_REVIEW'} if source == '主档' else LINKS))
            parts[source][link] = parts[source].get(link, 0) + n
    check(cross.keys() == CROSS.keys() and totals.keys() == parts.keys())
    result = {label: cross[k] for k, label in CROSS.items()}
    for src in SOURCES:
        counts = parts[src]
        check(sum(counts.values()) == totals[src])
        result[src + '总行数'] = totals[src]
        if src == '主档':
            result['主档待复核'] = counts.get('MASTER_REVIEW', 0)
        else:
            result[src + '孤立或明确冲突'] = sum(counts.get(k, 0) for k in
                                             ('ORPHAN', 'LINKED_CODE_CONFLICT', 'LINKED_WRONG_TARGET'))
            result[src + '已关联待核'] = counts.get('LINKED_UNVERIFIED', 0)
            result[src + '未关联'] = counts.get('UNLINKED', 0)
    return result


def main():
    parser = argparse.ArgumentParser(description='离线比较两次同范围的 02 汇总 CSV')
    parser.add_argument('before', type=Path)
    parser.add_argument('after', type=Path)
    args = parser.parse_args()
    try:
        before, after = read_summary(args.before), read_summary(args.after)
    except (ValueError, OSError, csv.Error):
        parser.exit(1, '核对失败。请使用两份同版、完整的 UTF-8 逗号分隔汇总，不要传入明细。\n')
    print('项目\t前次\t本次\t变化')
    for key in before:
        print(f'{key}\t{before[key]}\t{after[key]}\t{after[key]-before[key]:+d}')
    print('数量变化不证明具体记录已修复。扫描包含失效和状态未知行，各项不可相加。')


if __name__ == '__main__':
    main()
