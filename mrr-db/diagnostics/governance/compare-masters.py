"""Compare two hospital-local restored copies in ID order. No file of master rows."""
import argparse
import csv
import io
import os
import re
import subprocess
import sys
from contextlib import contextmanager
from pathlib import Path

READINESS = Path(__file__).with_name('01-readiness.sql')
REQUIRED = {'postgresql_16', 'non_admin_role', 'read_only', 'mr_archive', 'app.numeric_code_key(text)'}
ROW = re.compile(rb'(-?[0-9]+)\t([0-9a-f]{64})\t([0-9a-f]{64})\r?\n')


def command(name):
    if not re.fullmatch(r'[a-zA-Z0-9_-]{1,64}', name):
        raise ValueError()
    return ['psql', '-X', '-w', '-q', '-v', 'ON_ERROR_STOP=1', '-d', 'service=' + name]


def ready(cmd):
    result = subprocess.run(cmd + ['--csv', '-f', str(READINESS)], stdin=subprocess.DEVNULL,
                            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=45, check=True)
    reader = csv.reader(io.StringIO(result.stdout.decode('utf-8')))
    if next(reader, []) != ['check_item', 'result']:
        raise ValueError()
    checks = {}
    for item, state in reader:
        if item in checks or (state != 'OK' and not state.startswith('REVIEW_')):
            raise ValueError()
        checks[item] = state
    if any(checks.get(key) != 'OK' for key in REQUIRED):
        raise ValueError()


def records(stream):
    previous = None
    for line in stream:
        match = ROW.fullmatch(line)
        if not match:
            raise ValueError()
        key = int(match[1])
        if previous is not None and key <= previous:
            raise ValueError()
        previous = key
        yield key, match[2], match[3]


@contextmanager
def snapshot(cmd, nonce):
    # Database-side equality markers for this run only. No raw BAH/SJH or patient fields.
    sql = f"""
        BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
        SET LOCAL search_path = pg_catalog, app;
        SET LOCAL row_security = off;
        SET LOCAL lock_timeout = '2s';
        SET LOCAL statement_timeout = '15min';
        COPY (
            SELECT id, encode(sha256(convert_to('{nonce}' || json_build_array(bah,sjh)::text,'UTF8')), 'hex'),
                   encode(sha256(convert_to('{nonce}' || json_build_array(
                       app.numeric_code_key(bah),app.numeric_code_key(sjh))::text,'UTF8')), 'hex')
            FROM app.mr_archive ORDER BY id
        ) TO STDOUT;
        COMMIT;
    """
    with subprocess.Popen(cmd + ['-c', sql], stdin=subprocess.DEVNULL,
                          stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as proc:
        try:
            yield records(proc.stdout)
            if proc.wait(timeout=20) != 0:
                raise ValueError()
        finally:
            if proc.poll() is None:
                proc.kill()


def compare(before, after, limit):
    counts = dict.fromkeys(['仅前次存在', '仅本次存在', '编号变化', '仅格式变化', '原编号一致'], 0)
    samples = []
    a, b = next(before, None), next(after, None)
    while a or b:
        if not b or (a and a[0] < b[0]):
            counts['仅前次存在'] += 1
            a = next(before, None)
        elif not a or b[0] < a[0]:
            counts['仅本次存在'] += 1
            b = next(after, None)
        else:
            if a[2] != b[2]:
                counts['编号变化'] += 1
                if len(samples) < limit:
                    samples.append(a[0])
            elif a[1] != b[1]:
                counts['仅格式变化'] += 1
            else:
                counts['原编号一致'] += 1
            a, b = next(before, None), next(after, None)
    return counts, samples


def main():
    parser = argparse.ArgumentParser(description='仅在院内比较同一库不同时间的两份固定副本，请填写只读服务名')
    parser.add_argument('before')
    parser.add_argument('after')
    parser.add_argument('--examples', type=int, default=0, help='显示前 1 至 20 个编号变化的主档 ID，仅供院内复核')
    args = parser.parse_args()
    if args.before == args.after or not 0 <= args.examples <= 20:
        parser.error('请核实两个不同的副本连接名和示例数。')
    try:
        old, new = command(args.before), command(args.after)
        ready(old)
        ready(new)
        nonce = os.urandom(16).hex()
        with snapshot(old, nonce) as a, snapshot(new, nonce) as b:
            counts, ids = compare(a, b, args.examples)
    except (ValueError, OSError, csv.Error, subprocess.SubprocessError):
        sys.exit('停止。请核实两份副本、只读服务名、psql 16 和各自的 01 预检。未得到完整对照。')
    print('主档编号对照，须核实同库沿革和 ID 稳定性。数量变化不能证明错挂。')
    for name, count in counts.items():
        print(name, count, sep='\t')
    if ids:
        print('院内限定，编号变化的主档 ID 示例', *ids, sep='\t')


if __name__ == '__main__':
    main()
