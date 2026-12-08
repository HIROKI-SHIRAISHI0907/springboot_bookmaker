# -*- coding: utf-8 -*-
"""
ecs-precheck-runner-batch（Lambda）の lambda_function.py に B005R（未来データの取り直し）を足す（2026-12-08）。
  - JOB_RULES に "B005R"（クラスター future-cluster・タスク定義 future-batch・コンテナ future-scraper）
  - should_run_job に check_type "trigger_today"
      未来データのバケットに trigger/future_rescrape_<今日 JST>.json（B012 が前日に途中で止まった試合があると置く）が
      あり、future-batch が実行中でなければ起動する。ファイル名が日付なので 1 日 1 回（スケジュールも 1 日 1 回）。
  - run_ecs_task にルールの container_bm_job（コンテナに渡す BM_JOB。B005R → B005）と extra_env（RUN_MODE=WEEK）を足す
使い方: python3 patch_precheck_b005r.py <lambda_function.py>
出力: PATCHED（直した）/ ALREADY（直してある）。当てられないときは終了コード 1
"""
import re
import sys

path = sys.argv[1]
s = open(path, encoding="utf-8").read()
if '"B005R": {' in s and 'trigger_today' in s:
    print("ALREADY")
    sys.exit(0)

RULE = '''    # =====================================================
    # B005R（未来データの取り直し） 2026-12-08 追加
    # EventBridge Scheduler futureRescrapeRunEcsTask（毎日 0:40・{"BM_JOB":"B005R"}）から呼ばれる。
    # B012（0:10）が前日に途中で止まった試合（中断・中止・延期）を見つけると
    # aws-s3-future-csv/trigger/future_rescrape_<今日>.json を置くので、あれば未来データのスクレイピングを 1 週間分（RUN_MODE=WEEK）起動する。
    # 取り込みは今まで通り B005（CSV ができたら起動）。
    # =====================================================
    "B005R": {
        "cluster": get_env_or_default("JOB_B005R_CLUSTER", "arn:aws:ecs:ap-northeast-1:287190274071:cluster/future-cluster"),
        "check_type": "trigger_today",
        "bucket": get_env_or_default("JOB_B005R_BUCKET", "aws-s3-future-csv"),
        "trigger_prefix": "trigger/future_rescrape_",
        "default_task_definition": "future-batch",
        "default_container_name": "future-scraper",
        "container_bm_job": "B005",
        "extra_env": {"RUN_MODE": "WEEK"},
        "skip_if_running_tasks": [{"cluster": "", "family": get_env_or_default("JOB_B005R_SCRAPER_FAMILY", "future-batch")}],
    },

'''
CHECK = '''    # 2026-12-08: 今日の日付の依頼ファイルがあれば起動する（B005R）
    if check_type == "trigger_today":
        key = f"{rule.get('trigger_prefix', '')}{now_jst.strftime('%Y-%m-%d')}.json"
        if not object_exists(bucket, key):
            return False, f"NO_TRIGGER:{bucket}/{key}", rule
        for target in rule.get("skip_if_running_tasks", []) or []:
            family = (target.get("family") or "").strip()
            if not family:
                continue
            running, task_arn = is_ecs_task_running((target.get("cluster") or "").strip(), family)
            if running:
                return False, f"SCRAPER_TASK_RUNNING:{family}:{task_arn}", rule
        return True, f"TRIGGER:{bucket}/{key}", rule

'''
anchor = '    if check_type == "csv_exists_outside_json":'
sig_old = '''    bm_job: str,
    batch_mode: str,
):
    envs = [
        {"name": "BATCH_MODE", "value": batch_mode},
        {"name": "BM_JOB", "value": bm_job},
    ]
'''
sig_new = '''    bm_job: str,
    batch_mode: str,
    rule: dict = None,
):
    rule = rule or {}
    envs = [
        {"name": "BATCH_MODE", "value": batch_mode},
        # 2026-12-08: ルールで別の BM_JOB を渡せる（B005R → スクレイパーには B005）
        {"name": "BM_JOB", "value": rule.get("container_bm_job") or bm_job},
    ]
    for k, v in (rule.get("extra_env") or {}).items():
        envs.append({"name": k, "value": str(v)})
'''
call_old = '''        bm_job=bm_job,
        batch_mode=batch_mode,
    )
'''
call_new = '''        bm_job=bm_job,
        batch_mode=batch_mode,
        rule=rule,
    )
'''
m = re.search(r'^    "B0\d\d": \{', s, re.M)
if (not m or s.count(anchor) != 1 or s.count(sig_old) != 1 or s.count(call_old) != 1
        or '"B005R": {' in s or "def is_ecs_task_running" not in s or "def object_exists(" not in s):
    sys.stderr.write("想定と違うコードのため当てられません（JOB_RULES / should_run_job / run_ecs_task が見つからない）\n")
    sys.exit(1)
s = s[:m.start()] + RULE + s[m.start():]
s = s.replace(anchor, CHECK + anchor)
s = s.replace(sig_old, sig_new)
s = s.replace(call_old, call_new)
open(path, "w", encoding="utf-8").write(s)
print("PATCHED")
