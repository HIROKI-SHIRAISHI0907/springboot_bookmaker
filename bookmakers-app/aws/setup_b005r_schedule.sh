#!/usr/bin/env bash
# =============================================================================
# B005R（途中で止まった試合があった日の、未来データの取り直し）を毎日自動で動かす  AWS セットアップ（2026-12-08。何度流しても同じ結果になる）
#
# 流れ
#   0:10 B012 … 前日に途中で止まった試合（中断・中止・延期）があれば aws-s3-future-csv/trigger/future_rescrape_<今日>.json を置く
#   0:40 このスケジュール → Lambda ecs-precheck-runner-batch {"BM_JOB":"B005R"}
#        … 今日の依頼ファイルがあれば、未来データのスクレイピング（future-batch・RUN_MODE=WEEK）を起動
#   CSV ができたら今まで通り B005 が取り込む（途中で止まった試合の続きが別の日に組まれていれば、新しい予定として登録）
#
# 使い方（Mac のターミナル。aws CLI のログイン済みが前提）
#   cd <bookmakers-app>/aws
#   CHECK=1 bash setup_b005r_schedule.sh   # 確認だけ（何も変えない）
#   bash setup_b005r_schedule.sh           # 本番
#   SCHEDULE_CRON='cron(50 0 * * ? *)' bash setup_b005r_schedule.sh   # 時刻を変える（JST）
#
# 作る / 変えるもの
#   1) Lambda ecs-precheck-runner-batch のコードに B005R を足す（patch_precheck_b005r.py。当ててあれば何もしない）
#   2) 同じ Lambda の環境変数に JOB_B005R_TASK_DEFINITION = future-batch / JOB_B005R_CONTAINER_NAME = future-scraper
#   3) Lambda の実行ロールに future-batch の ecs:RunTask・iam:PassRole、依頼ファイルの s3:GetObject を足す
#   4) EventBridge Scheduler futureRescrapeRunEcsTask（毎日 SCHEDULE_CRON、JST）→ Lambda に {"BM_JOB":"B005R"}
# 二重起動: future-batch が動いていれば起動しない（毎週の取得や画面の「実行」と重なったとき）。
# =============================================================================
set -euo pipefail
REGION="${REGION:-ap-northeast-1}"
CHECK="${CHECK:-0}"
LAMBDA="${LAMBDA:-ecs-precheck-runner-batch}"
SCHEDULE_NAME="${SCHEDULE_NAME:-futureRescrapeRunEcsTask}"
SCHEDULE_CRON="${SCHEDULE_CRON:-cron(40 0 * * ? *)}"
APP_TASK_FAMILY="${APP_TASK_FAMILY:-future-batch}"
APP_CONTAINER="${APP_CONTAINER:-future-scraper}"
POLICY_NAME="BmPrecheckRunB005R"
TRIGGER_BUCKET="${TRIGGER_BUCKET:-aws-s3-future-csv}"
HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="$(mktemp -d)"
trap 'rm -rf "${WORK}"' EXIT
aws_() { aws --region "${REGION}" "$@"; }
say()  { printf '\n\033[1m▶ %s\033[0m\n' "$*"; }
ok()   { printf '   ✅ %s\n' "$*"; }
doit() { if [ "${CHECK}" = "1" ]; then printf '   (CHECK) %s\n' "$*"; else "$@"; fi; }

say "0) ログイン確認"
ACCOUNT="$(aws sts get-caller-identity --query Account --output text)"
ok "アカウント ${ACCOUNT} / リージョン ${REGION} / CHECK=${CHECK}"

# -----------------------------------------------------------------------------
say "1) Lambda ${LAMBDA}: B005R を足す"
URL="$(aws_ lambda get-function --function-name "${LAMBDA}" --query 'Code.Location' --output text)"
curl -sSf -o "${WORK}/fn.zip" "${URL}"
mkdir -p "${WORK}/fn" && (cd "${WORK}/fn" && unzip -q "${WORK}/fn.zip")
cp "${WORK}/fn/lambda_function.py" "${HERE}/backup_${LAMBDA}_$(date +%Y%m%d%H%M%S).py"
RESULT="$(python3 "${HERE}/patch_precheck_b005r.py" "${WORK}/fn/lambda_function.py")"
echo "   ${RESULT}"
if [ "${RESULT}" = "PATCHED" ]; then
  python3 -m py_compile "${WORK}/fn/lambda_function.py"
  (cd "${WORK}/fn" && rm -f ../fn-new.zip && zip -q -r ../fn-new.zip . -x '__pycache__/*')
  doit aws_ lambda update-function-code --function-name "${LAMBDA}" --zip-file "fileb://${WORK}/fn-new.zip" >/dev/null
  [ "${CHECK}" = "1" ] || aws_ lambda wait function-updated --function-name "${LAMBDA}"
  ok "デプロイしました"
fi

# -----------------------------------------------------------------------------
say "2) Lambda ${LAMBDA}: 環境変数 JOB_B005R_*"
ENV_JSON="$(aws_ lambda get-function-configuration --function-name "${LAMBDA}" --query 'Environment.Variables' --output json)"
NEED="$(python3 - "${ENV_JSON}" "${WORK}/env.json" "${APP_TASK_FAMILY}" "${APP_CONTAINER}" <<'PY'
import json, sys
env = json.loads(sys.argv[1]) if sys.argv[1] not in ("", "null") else {}
want = {"JOB_B005R_TASK_DEFINITION": sys.argv[3], "JOB_B005R_CONTAINER_NAME": sys.argv[4]}
if all(env.get(k) == v for k, v in want.items()):
    print("NO"); sys.exit()
env.update(want)
json.dump({"Variables": env}, open(sys.argv[2], "w"))
print("YES")
PY
)"
if [ "${NEED}" = "YES" ]; then
  doit aws_ lambda update-function-configuration --function-name "${LAMBDA}" --environment "file://${WORK}/env.json" >/dev/null
  [ "${CHECK}" = "1" ] || aws_ lambda wait function-updated --function-name "${LAMBDA}"
  ok "足しました（他の環境変数はそのまま）"
else
  ok "足してあります"
fi

# -----------------------------------------------------------------------------
say "3) Lambda の実行ロールに future-batch を起動する権限・依頼ファイルを読む権限"
ROLE="$(aws_ lambda get-function-configuration --function-name "${LAMBDA}" --query 'Role' --output text)"
ROLE="${ROLE##*/}"
TD="$(aws_ ecs describe-task-definition --task-definition "${APP_TASK_FAMILY}" --query 'taskDefinition.[taskRoleArn,executionRoleArn]' --output text)"
TASK_ROLE="$(echo "${TD}" | awk '{print $1}')"
EXEC_ROLE="$(echo "${TD}" | awk '{print $2}')"
python3 - "${WORK}/policy.json" "${REGION}" "${ACCOUNT}" "${APP_TASK_FAMILY}" "${TASK_ROLE}" "${EXEC_ROLE}" "${TRIGGER_BUCKET}" <<'PY'
import json, sys
out, region, account, family, task_role, exec_role, bucket = sys.argv[1:]
roles = [r for r in (task_role, exec_role) if r and r != "None"]
json.dump({"Version": "2012-10-17", "Statement": [
    {"Effect": "Allow", "Action": "ecs:RunTask",
     "Resource": [f"arn:aws:ecs:{region}:{account}:task-definition/{family}", f"arn:aws:ecs:{region}:{account}:task-definition/{family}:*"]},
    {"Effect": "Allow", "Action": ["ecs:ListTasks", "ecs:DescribeTasks"], "Resource": "*"},
    {"Effect": "Allow", "Action": "iam:PassRole", "Resource": roles,
     "Condition": {"StringEquals": {"iam:PassedToService": "ecs-tasks.amazonaws.com"}}},
    {"Effect": "Allow", "Action": "s3:GetObject", "Resource": f"arn:aws:s3:::{bucket}/trigger/*"},
    {"Effect": "Allow", "Action": "s3:ListBucket", "Resource": f"arn:aws:s3:::{bucket}"}]}, open(out, "w"))
PY
if [ "${CHECK}" = "1" ]; then
  printf '   (CHECK) aws iam put-role-policy --role-name %s --policy-name %s\n' "${ROLE}" "${POLICY_NAME}"
elif aws iam put-role-policy --role-name "${ROLE}" --policy-name "${POLICY_NAME}" --policy-document "file://${WORK}/policy.json" 2>"${WORK}/err"; then
  ok "${ROLE} に ${POLICY_NAME}"
elif grep -q LimitExceeded "${WORK}/err"; then
  PARN="arn:aws:iam::${ACCOUNT}:policy/${POLICY_NAME}"
  if aws iam get-policy --policy-arn "${PARN}" >/dev/null 2>&1; then
    for v in $(aws iam list-policy-versions --policy-arn "${PARN}" --query 'Versions[?IsDefaultVersion==`false`].VersionId' --output text); do
      aws iam delete-policy-version --policy-arn "${PARN}" --version-id "${v}"
    done
    aws iam create-policy-version --policy-arn "${PARN}" --policy-document "file://${WORK}/policy.json" --set-as-default >/dev/null
  else
    aws iam create-policy --policy-name "${POLICY_NAME}" --policy-document "file://${WORK}/policy.json" >/dev/null
  fi
  aws iam attach-role-policy --role-name "${ROLE}" --policy-arn "${PARN}"
  ok "${ROLE} に管理ポリシー ${POLICY_NAME}（インラインの上限のため）"
else
  cat "${WORK}/err" >&2; exit 1
fi

# -----------------------------------------------------------------------------
say "4) EventBridge Scheduler ${SCHEDULE_NAME}（${SCHEDULE_CRON} JST）"
LAMBDA_ARN="arn:aws:lambda:${REGION}:${ACCOUNT}:function:${LAMBDA}"
SCHED_ROLE=""
for n in $(aws_ scheduler list-schedules --query 'Schedules[].Name' --output text); do
  [ "${n}" = "${SCHEDULE_NAME}" ] && continue
  r="$(aws_ scheduler get-schedule --name "${n}" --query "[Target.Arn,Target.RoleArn]" --output text 2>/dev/null || true)"
  if [ "$(echo "${r}" | awk '{print $1}')" = "${LAMBDA_ARN}" ]; then
    SCHED_ROLE="$(echo "${r}" | awk '{print $2}')"
    ok "実行ロールは既存のスケジュール ${n} と同じ ${SCHED_ROLE##*/}"
    break
  fi
done
[ -n "${SCHED_ROLE}" ] || { echo "❌ ${LAMBDA} を呼んでいるスケジュールが見つからず、実行ロールを決められません"; exit 1; }
python3 - "${WORK}/target.json" "${LAMBDA_ARN}" "${SCHED_ROLE}" <<'PY'
import json, sys
json.dump({"Arn": sys.argv[2], "RoleArn": sys.argv[3], "Input": json.dumps({"BM_JOB": "B005R"}),
           "RetryPolicy": {"MaximumRetryAttempts": 0}}, open(sys.argv[1], "w"))
PY
if aws_ scheduler get-schedule --name "${SCHEDULE_NAME}" >/dev/null 2>&1; then
  doit aws_ scheduler update-schedule --name "${SCHEDULE_NAME}" --schedule-expression "${SCHEDULE_CRON}" \
    --schedule-expression-timezone "Asia/Tokyo" --flexible-time-window Mode=OFF --target "file://${WORK}/target.json" --state ENABLED >/dev/null
  ok "更新しました"
else
  doit aws_ scheduler create-schedule --name "${SCHEDULE_NAME}" --schedule-expression "${SCHEDULE_CRON}" \
    --schedule-expression-timezone "Asia/Tokyo" --flexible-time-window Mode=OFF --target "file://${WORK}/target.json" --state ENABLED >/dev/null
  ok "作りました"
fi

say "完了。すぐ 1 回動かして確かめるとき:"
echo "   aws lambda invoke --region ${REGION} --function-name ${LAMBDA} --payload '{\"BM_JOB\":\"B005R\"}' --cli-binary-format raw-in-base64-out /tmp/b005r.json && cat /tmp/b005r.json"
