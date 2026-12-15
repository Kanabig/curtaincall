#!/usr/bin/env python3
"""결과 디렉터리 요약. 사용법: analyze.py <결과 디렉터리> [워밍업 제외 초(기본 0)]"""
import sys, json, csv, re, statistics as S, datetime as D, collections
d = sys.argv[1]; warm = float(sys.argv[2]) if len(sys.argv) > 2 else 0
start, end = map(float, open(f'{d}/window.txt').read().split())
t0 = start + warm

def mem(s):
    v, u = re.match(r'([\d.]+)(\w+)', s.split(' / ')[0]).groups()
    return float(v) * {'KiB': 1/1024, 'MiB': 1, 'GiB': 1024}[u]

cpu = collections.defaultdict(list); mm = collections.defaultdict(list)
for r in csv.reader(open(f'{d}/stats.csv')):
    if len(r) < 4: continue
    t = float(r[0])
    if t < t0: continue
    n = r[1].split('-', 1)[1].rsplit('-', 1)[0]
    cpu[n].append(float(r[2].rstrip('%')) / 100); mm[n].append(mem(r[3]))
print('서비스 | CPU 평균(코어) | CPU 피크 | 메모리 평균 MiB | 메모리 최대 MiB')
for n in sorted(cpu):
    print(f'{n} | {S.mean(cpu[n]):.2f} | {max(cpu[n]):.2f} | {S.mean(mm[n]):.0f} | {max(mm[n]):.0f}')

# 전이 지연: 이전 단계 phase_ends_at 대비 다음 단계를 처음 본 시각(폴링 0.5s)
rows = collections.OrderedDict()
for l in open(f'{d}/phases.tsv'):
    f = l.rstrip('\n').split('\t')
    if len(f) < 9: continue
    r = rows.setdefault(f[1], {'scale': f[2], 'seen': collections.OrderedDict(), 'ends': {}})
    r['seen'].setdefault(f[3], D.datetime.fromisoformat(f[0])); r['ends'][f[3]] = D.datetime.fromisoformat(f[4])
    r['ended'] = f[7]; r['sold'] = f[6]
delays = collections.defaultdict(list)
for rid, r in rows.items():
    prev = None
    for p, t in r['seen'].items():
        if prev and not (prev == 'OPEN' and p == 'SOLD_OUT'):
            delays[(r['scale'], p)].append((rid, (t - r['ends'][prev]).total_seconds()))
        prev = p
print('\n전이 지연(초) 크기·진입 단계 | n | 평균 | 최대(라운드)')
for k, v in sorted(delays.items()):
    x = [a for _, a in v]; m = max(v, key=lambda z: z[1])
    print(f'{k[0]} {k[1]} | {len(x)} | {S.mean(x):.2f} | {m[1]:.2f} (r{m[0]})')

# 점유 응답 시간(reservation holds 서버 측, 크기 구분 없음)
js = json.load(open(f'{d}/prom-hold-buckets.json'))['data']['result']
ser = {}
for s in js:
    le = s['metric']['le']; ser[float('inf') if le == '+Inf' else float(le)] = {float(a): float(b) for a, b in s['values']}
ts = sorted(next(iter(ser.values())))
def p95(a, b):
    tot = ser[float('inf')][b] - ser[float('inf')][a]
    if tot < 20: return None, tot
    for le in sorted(ser):
        if ser[le][b] - ser[le][a] >= 0.95 * tot: return le, tot
w = [t for t in ts if t >= t0]
res = [(a, p95(a, b)) for a, b in zip(w[::12], w[12::12])]
print('\n점유 p95(초, 1분 구간 상한 버킷) 구간(UTC) | p95 | 요청 수')
for a, (p, n) in res: print(f'{D.datetime.fromtimestamp(a, D.timezone.utc):%H:%M} | {p} | {int(n)}')
print('전체', p95(w[0], w[-1]))
