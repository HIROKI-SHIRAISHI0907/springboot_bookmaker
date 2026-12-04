#!/usr/bin/env bash
# =============================================================================
# B008 を 1 回だけ手動で起動して、今ある試合の match_season（試合ごとのシーズン）を埋める（2026-12-04）
#
#   ふだんの B008（EventBridge → Lambda ecs-precheck-runner-batch）は直近 14 日の試合しか見ないので、
#   このときだけ環境変数を足して全期間を見る:
#     B008_MATCHSEASON_DAYS=0       … 全期間
#     B008_MATCHSEASON_LIMIT=100000 … 1 回で決める試合数の上限
#   タスク定義には何も書かない（この 1 回の起動だけに付ける）。
#
#   ネットワーク（サブネット・セキュリティグループ）と BATCH_MODE は Lambda の設定をそのまま使う。
#
# 使い方（Mac。aws CLI ログイン済み。batch のイメージを新しくしてから）
#   bash run_b008_match_season_backfill.sh           # 起動する
#   CHECK=1 bash run_b008_match_season_backfill.sh   # 起動せず、使う値だけ表示
# =============================================================================
set -euo pipefail
REGION="${REGION:-ap-northeast-1}"
LAMBDA="${LAMBDA:-ecs-precheck-runner-batch}"
CLUSTER="${CLUSTER:-batch-backend}"
TASK_DEF="${TASK_DEF:-bookmakers-batch}"
CONTAINER="${CONTAINER:-bookmakers-batch}"
DAYS="${DAYS:-0}"
LIMIT="${LIMIT:-100000}"

q() { aws lambda get-function-configuration --region "${REGION}" --function-name "${LAMBDA}" --query "Environment.Variables.${1}" --output text 2>/dev/null || true; }

SUBNETS="$(q ECS_SUBNETS)"
SGS="$(q ECS_SECURITY_GROUPS)"
MODE="$(q BATCH_MODE)"
PUBLIC_IP="$(q ECS_ASSIGN_PUBLIC_IP)"
[ "${MODE}" = "None" ] || [ -z "${MODE}" ] && MODE="worker"
[ "${PUBLIC_IP}" = "None" ] || [ -z "${PUBLIC_IP}" ] && PUBLIC_IP="ENABLED"

if [ -z "${SUBNETS}" ] || [ "${SUBNETS}" = "None" ] || [ -z "${SGS}" ] || [ "${SGS}" = "None" ]; then
  echo "Lambda ${LAMBDA} からサブネット・セキュリティグループを取れませんでした。SUBNETS= / SGS= を指定してください"
  exit 1
fi

# 二重起動しない（B008 が動いていたら待つように知らせる）
RUNNING="$(aws ecs list-tasks --region "${REGION}" --cluster "${CLUSTER}" --family "${TASK_DEF}" --desired-status RUNNING --query 'length(taskArns)' --output text)"

echo "クラスター   : ${CLUSTER}"
echo "タスク定義   : ${TASK_DEF}（コンテナ ${CONTAINER}）"
echo "サブネット   : ${SUBNETS}"
echo "SG           : ${SGS}"
echo "BATCH_MODE   : ${MODE} / パブリック IP: ${PUBLIC_IP}"
echo "追加の環境変数: B008_MATCHSEASON_DAYS=${DAYS} B008_MATCHSEASON_LIMIT=${LIMIT}"
echo "いま動いている bookmakers-batch のタスク: ${RUNNING}"

if [ "${CHECK:-0}" = "1" ]; then
  echo "(CHECK=1 のため起動しません)"
  exit 0
fi
if [ "${RUNNING}" != "0" ]; then
  echo "bookmakers-batch のタスクが動いています。終わってからもう一度流してください（B008 の二重起動を避けるため）"
  exit 1
fi

OVR="$(printf '{"containerOverrides":[{"name":"%s","environment":[{"name":"BM_JOB","value":"B008"},{"name":"BATCH_MODE","value":"%s"},{"name":"B008_MATCHSEASON_DAYS","value":"%s"},{"name":"B008_MATCHSEASON_LIMIT","value":"%s"}]}]}' "${CONTAINER}" "${MODE}" "${DAYS}" "${LIMIT}")"
NET="awsvpcConfiguration={subnets=[${SUBNETS}],securityGroups=[${SGS}],assignPublicIp=${PUBLIC_IP}}"

ARN="$(aws ecs run-task --region "${REGION}" --cluster "${CLUSTER}" --task-definition "${TASK_DEF}" \
  --launch-type FARGATE --count 1 --network-configuration "${NET}" --overrides "${OVR}" \
  --query 'tasks[0].taskArn' --output text)"
echo "起動しました: ${ARN}"
echo "終わったか: aws ecs describe-tasks --region ${REGION} --cluster ${CLUSTER} --tasks ${ARN} --query 'tasks[0].[lastStatus,containers[0].exitCode]' --output text"
echo "ログに「match_season: 対象 … / 決定 … / 決められず …」が出ます"
