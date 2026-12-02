#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Fargate Spot 検討用の実績収集（2026-12-02）

1か月分（既定 30 日）の
  (1) ECS タスクの稼働時間 … CloudWatch Logs Insights でログストリーム（= 1 タスク）ごとの最初と最後のログ時刻
  (2) S3 のファイル数     … aws-s3-* バケットのオブジェクト（バージョニング有効なら削除済みも数える）
  (3) タスク定義の CPU / メモリ
を集めて CSV に出す。何も変更しない（読み取りのみ）。

前提: aws CLI のログイン済み・python3。パスワードやトークンは出力しない。
使い方は collect_ecs_spot_metrics.sh を参照。
"""
import csv
import json
import os
import re
import subprocess
import sys
import time
from collections import defaultdict
from datetime import datetime, timedelta, timezone

REGION = os.environ.get("REGION", "ap-northeast-1")
DAYS = int(os.environ.get("DAYS", "30"))
OUT = os.environ.get("OUT_DIR", "ecs_spot_metrics")
LOG_PREFIX = os.environ.get("LOG_PREFIX", "/ecs/")
BUCKET_PREFIX = os.environ.get("BUCKET_PREFIX", "aws-s3-")
SKIP_S3 = os.environ.get("SKIP_S3", "0") == "1"
SKIP_LOGS = os.environ.get("SKIP_LOGS", "0") == "1"
# 1 回のクエリで見る日数（ログストリームが 10000 を超えない範囲で大きく。既定 7 日）
WINDOW_DAYS = int(os.environ.get("WINDOW_DAYS", "7"))
# 常駐サービス（バッチではない）は既定で除外。ONLY_GROUPS="/ecs/a,/ecs/b" で対象を絞る
EXCLUDE_GROUPS = [g for g in os.environ.get("EXCLUDE_GROUPS", "/ecs/bookmakers-front,/ecs/bookmakers-web").split(",") if g]
ONLY_GROUPS = [g for g in os.environ.get("ONLY_GROUPS", "").split(",") if g]

JST = timezone(timedelta(hours=9))
NOW = datetime.now(timezone.utc)
START = NOW - timedelta(days=DAYS)

# job を BM_JOB / jobCode のログから取るロググループ（それ以外はロググループ = 1 種類のスクレイパー）
JOB_LOG_GROUPS = ("/ecs/bookmakers-batch", "/ecs/bookmakers-app")

TASK_FAMILIES = [
    "bookmakers-batch", "bookmakers-app",
    "season-batch", "team-batch", "team-member-batch", "all-league-batch", "future-batch",
    "bm-batch", "bm-fin-batch", "bm-detail-data-batch", "no-game-batch", "delay-postpone-batch",
    "geografic-batch", "bm-cup-schedule-batch", "bm-cup-result-batch",
]


def aws(args, check=True):
    cmd = ["aws", "--region", REGION, "--output", "json"] + args
    p = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    if p.returncode != 0:
        if check:
            sys.stderr.write("[WARN] " + " ".join(args[:3]) + ": " + p.stderr.strip()[:300] + "\n")
        return None
    out = p.stdout.strip()
    return json.loads(out) if out else None


def say(msg):
    sys.stderr.write(datetime.now().strftime("%H:%M:%S") + " " + msg + "\n")
    sys.stderr.flush()


def write_csv(name, header, rows):
    path = os.path.join(OUT, name)
    with open(path, "w", newline="", encoding="utf-8-sig") as f:
        w = csv.writer(f)
        w.writerow(header)
        for r in rows:
            w.writerow(r)
    say("  -> " + path + " (" + str(len(rows)) + " 行)")


def parse_ts(s):
    # Insights: "2026-11-01 00:00:00.000"（UTC）
    s = s.strip()
    for fmt in ("%Y-%m-%d %H:%M:%S.%f", "%Y-%m-%d %H:%M:%S"):
        try:
            return datetime.strptime(s, fmt).replace(tzinfo=timezone.utc)
        except ValueError:
            pass
    return None


def insights(group, query, st, en):
    r = aws(["logs", "start-query", "--log-group-name", group,
             "--start-time", str(int(st.timestamp())), "--end-time", str(int(en.timestamp())),
             "--query-string", query, "--limit", "10000"])
    if not r:
        return []
    qid = r["queryId"]
    for _ in range(240):
        time.sleep(1.5)
        res = aws(["logs", "get-query-results", "--query-id", qid])
        if not res:
            return []
        if res.get("status") in ("Complete", "Failed", "Cancelled", "Timeout"):
            if res.get("status") != "Complete":
                say("  [WARN] query " + res.get("status") + " " + group)
            rows = []
            for row in res.get("results", []):
                rows.append({c["field"]: c.get("value", "") for c in row})
            if len(rows) >= 10000:
                say("  [WARN] 10000 行に達しました（窓を短くしてください）: " + group)
            return rows
    say("  [WARN] query timeout " + group)
    return []


def percentile(vals, p):
    if not vals:
        return 0
    v = sorted(vals)
    k = int(round((len(v) - 1) * p))
    return v[k]


# ---------------------------------------------------------------------------
def collect_logs():
    groups = []
    token = None
    while True:
        args = ["logs", "describe-log-groups", "--log-group-name-prefix", LOG_PREFIX]
        if token:
            args += ["--next-token", token]
        r = aws(args) or {}
        for g in r.get("logGroups", []):
            groups.append((g["logGroupName"], g.get("retentionInDays", "")))
        token = r.get("nextToken")
        if not token:
            break
    write_csv("log_groups.csv", ["log_group", "retention_days"], groups)

    q_stream = "stats min(@timestamp) as st, max(@timestamp) as en, count(*) as n by @logStream | limit 10000"
    q_job = ("filter @message like /jobCode=B|BM_JOB=B/ "
             "| parse @message /(?:jobCode|BM_JOB)=(?<job>B[0-9]{3})/ "
             "| stats earliest(job) as jb by @logStream | limit 10000")
    q_b008 = ("filter @message like /deleteTargets=/ "
              "| parse @message /deleteTargets=(?<n>[0-9]+)/ "
              "| stats sum(n) as files, count(*) as runs by bin(1d) | limit 10000")

    tasks = {}  # (group, stream) -> [st, en, n]
    jobs = {}
    b008_rows = []
    for group, ret in groups:
        if group in EXCLUDE_GROUPS or (ONLY_GROUPS and group not in ONLY_GROUPS):
            say("logs: " + group + " (対象外)")
            continue
        cache = os.path.join(OUT, "cache_" + group.strip("/").replace("/", "_") + ".json")
        if os.path.exists(cache):
            with open(cache, encoding="utf-8") as cf:
                c = json.load(cf)
            for stream, (st, en, n) in c["tasks"].items():
                tasks[(group, stream)] = [datetime.fromisoformat(st), datetime.fromisoformat(en), n]
            for stream, jb in c["jobs"].items():
                jobs[(group, stream)] = jb
            b008_rows.extend(c.get("b008", []))
            say("logs: " + group + " (前回の結果を使う: " + cache + ")")
            continue
        say("logs: " + group)
        gtasks = {}
        gjobs = {}
        gb008 = []
        day = START
        # 保持期間より前は問い合わせない（MalformedQueryException 防止）
        if ret:
            day = max(day, NOW - timedelta(days=int(ret)) + timedelta(hours=1))
        gstart = day
        while day < NOW:
            nxt = min(day + timedelta(days=WINDOW_DAYS), NOW)
            for row in insights(group, q_stream, day, nxt):
                st = parse_ts(row.get("st", ""))
                en = parse_ts(row.get("en", ""))
                if not st or not en:
                    continue
                key = row.get("@logStream", "")
                cur = gtasks.get(key)
                n = int(float(row.get("n", "0") or 0))
                if cur is None:
                    gtasks[key] = [st, en, n]
                else:
                    cur[0] = min(cur[0], st)
                    cur[1] = max(cur[1], en)
                    cur[2] += n
            if group in JOB_LOG_GROUPS:
                for row in insights(group, q_job, day, nxt):
                    if row.get("jb"):
                        gjobs[row.get("@logStream", "")] = row["jb"]
            day = nxt
        if group == "/ecs/bookmakers-batch":
            for row in insights(group, q_b008, gstart, NOW):
                gb008.append([row.get("bin(1d)", "")[:10], row.get("files", ""), row.get("runs", "")])
        with open(cache, "w", encoding="utf-8") as cf:
            json.dump({"tasks": {k: [v[0].isoformat(), v[1].isoformat(), v[2]] for k, v in gtasks.items()},
                       "jobs": gjobs, "b008": gb008}, cf)
        for k, v in gtasks.items():
            tasks[(group, k)] = v
        for k, v in gjobs.items():
            jobs[(group, k)] = v
        b008_rows.extend(gb008)

    # ---- タスク一覧
    trows = []
    per = defaultdict(list)          # (group, job) -> [(st, en)]
    for (group, stream), (st, en, n) in sorted(tasks.items(), key=lambda x: x[1][0]):
        job = jobs.get((group, stream), "")
        if group in JOB_LOG_GROUPS and not job:
            job = "(不明)"
        if group not in JOB_LOG_GROUPS:
            job = "-"
        sec = max(0, int((en - st).total_seconds()))
        trows.append([group, job, stream.split("/")[-1], st.astimezone(JST).strftime("%Y-%m-%d %H:%M:%S"),
                      en.astimezone(JST).strftime("%Y-%m-%d %H:%M:%S"), sec, n])
        per[(group, job)].append((st, en))
    write_csv("ecs_tasks.csv", ["log_group", "job", "task_id", "start_jst", "end_jst", "seconds", "log_lines"], trows)

    # ---- 日別
    drows = []
    for (group, job), lst in sorted(per.items()):
        byday = defaultdict(lambda: [0, 0])
        for st, en in lst:
            d = st.astimezone(JST).strftime("%Y-%m-%d")
            byday[d][0] += 1
            byday[d][1] += (en - st).total_seconds()
        for d in sorted(byday):
            drows.append([group, job, d, byday[d][0], round(byday[d][1] / 60.0, 1)])
    write_csv("ecs_daily.csv", ["log_group", "job", "date_jst", "tasks", "minutes"], drows)

    # ---- まとめ（Spot 判断用）
    srows = []
    for (group, job), lst in sorted(per.items()):
        mins = [(en - st).total_seconds() / 60.0 for st, en in lst]
        days = set(st.astimezone(JST).strftime("%Y-%m-%d") for st, _ in lst)
        # 同時に動いた最大タスク数
        ev = []
        for st, en in lst:
            ev.append((st, 1))
            ev.append((en, -1))
        ev.sort()
        cur = peak = 0
        for _, d in ev:
            cur += d
            peak = max(peak, cur)
        srows.append([group, job, len(lst), len(days), round(sum(mins) / 60.0, 2),
                      round(sum(mins) / len(mins), 1), round(percentile(mins, 0.5), 1),
                      round(percentile(mins, 0.95), 1), round(max(mins), 1),
                      len([m for m in mins if m >= 2]), peak])
    write_csv("ecs_summary.csv",
              ["log_group", "job", "tasks", "days_active", "total_hours", "avg_min", "p50_min", "p95_min",
               "max_min", "tasks_over_2min", "peak_concurrency"], srows)
    write_csv("b008_processed_files.csv", ["date_utc", "files_deleted_after_import", "runs"], b008_rows)


# ---------------------------------------------------------------------------
def category(key):
    if "/" in key:
        head = key.split("/", 1)[0]
        return re.sub(r"[0-9]+", "N", head) + "/"
    return re.sub(r"[0-9]+", "N", key)


def collect_s3():
    r = aws(["s3api", "list-buckets"]) or {}
    buckets = sorted(b["Name"] for b in r.get("Buckets", []) if b["Name"].startswith(BUCKET_PREFIX))
    since = START.strftime("%Y-%m-%dT%H:%M:%S")
    daily = defaultdict(int)   # (bucket, mode, cat, ext, date) -> count
    modes = []
    for b in buckets:
        v = aws(["s3api", "get-bucket-versioning", "--bucket", b], check=False) or {}
        versioned = v.get("Status") == "Enabled"
        say("s3: " + b + (" (versioning: 削除済みも数える)" if versioned else " (現存のみ)"))
        if versioned:
            q = "{v: Versions[?LastModified>='" + since + "'].[Key,LastModified,IsLatest], " \
                "d: DeleteMarkers[?LastModified>='" + since + "'].[Key,LastModified]}"
            res = aws(["s3api", "list-object-versions", "--bucket", b, "--query", q]) or {}
            items = [(k, lm) for k, lm, _l in (res.get("v") or [])]
            dels = len(res.get("d") or [])
            mode = "versions"
        else:
            q = "Contents[?LastModified>='" + since + "'].[Key,LastModified]"
            res = aws(["s3api", "list-objects-v2", "--bucket", b, "--query", q]) or []
            items = [(k, lm) for k, lm in (res or [])]
            dels = ""
            mode = "current"
        modes.append([b, mode, len(items), dels])
        for k, lm in items:
            if k.endswith("/"):
                continue
            try:
                dt = datetime.fromisoformat(lm.replace("Z", "+00:00"))
            except ValueError:
                continue
            ext = k.rsplit(".", 1)[-1].lower() if "." in k.rsplit("/", 1)[-1] else "(なし)"
            daily[(b, mode, category(k), ext, dt.astimezone(JST).strftime("%Y-%m-%d"))] += 1
    write_csv("s3_buckets.csv", ["bucket", "count_mode", "objects_in_period", "delete_markers"], modes)
    rows = [list(k) + [c] for k, c in sorted(daily.items())]
    write_csv("s3_daily.csv", ["bucket", "count_mode", "category", "ext", "date_jst", "count"], rows)
    agg = defaultdict(lambda: [0, 0, set()])
    for (b, mode, cat, ext, d), c in daily.items():
        a = agg[(b, mode, cat, ext)]
        a[0] += c
        a[1] = max(a[1], c)
        a[2].add(d)
    srows = [list(k) + [v[0], len(v[2]), v[1]] for k, v in sorted(agg.items())]
    write_csv("s3_summary.csv", ["bucket", "count_mode", "category", "ext", "total", "days_with_files", "max_per_day"],
              srows)


def collect_taskdefs():
    rows = []
    for fam in TASK_FAMILIES:
        r = aws(["ecs", "describe-task-definition", "--task-definition", fam], check=False)
        if not r:
            rows.append([fam, "(なし)", "", "", ""])
            continue
        td = r["taskDefinition"]
        rows.append([fam, td.get("revision", ""), td.get("cpu", ""), td.get("memory", ""),
                     (td.get("runtimePlatform") or {}).get("cpuArchitecture", "X86_64")])
    write_csv("ecs_taskdefs.csv", ["family", "revision", "cpu_units", "memory_mb", "arch"], rows)


def main():
    os.makedirs(OUT, exist_ok=True)
    say("期間: " + START.astimezone(JST).strftime("%Y-%m-%d %H:%M") + " 〜 " +
        NOW.astimezone(JST).strftime("%Y-%m-%d %H:%M") + " (JST) / 出力: " + OUT)
    collect_taskdefs()
    if not SKIP_LOGS:
        collect_logs()
    if not SKIP_S3:
        collect_s3()
    say("完了。" + OUT + " の ecs_summary.csv / s3_summary.csv / ecs_taskdefs.csv / s3_buckets.csv を貼ってください")


if __name__ == "__main__":
    main()
