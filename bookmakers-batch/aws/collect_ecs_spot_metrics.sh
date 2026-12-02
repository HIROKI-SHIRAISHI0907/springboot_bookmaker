#!/usr/bin/env bash
# =============================================================================
# Fargate Spot 検討用: ECS の稼働時間・S3 のファイル数（1か月分）を集める（2026-12-02。読み取りのみ）
#
# 使い方（Mac のターミナル。aws CLI のログイン済みが前提）
#   cd <bookmakers-batch>/aws
#   bash collect_ecs_spot_metrics.sh                 # 直近 30 日
#   DAYS=7 bash collect_ecs_spot_metrics.sh          # 期間を変える
#   SKIP_S3=1 bash collect_ecs_spot_metrics.sh       # ECS だけ
#   SKIP_LOGS=1 bash collect_ecs_spot_metrics.sh     # S3 だけ
#   ONLY_GROUPS=/ecs/bookmakers-batch,/ecs/bookmakers-app bash collect_ecs_spot_metrics.sh  # ロググループを絞る
#   （ロググループごとの結果は出力フォルダの cache_*.json に残り、再実行ではそこを使う。取り直すときは消す）
#
# 出力: ./ecs_spot_metrics_<日付>/
#   ecs_summary.csv … ロググループ（スクレイパー）/ ジョブ（B0xx）ごとのタスク数・合計時間・平均/p95/最大・同時実行数
#   ecs_daily.csv   … 日別のタスク数・分
#   ecs_tasks.csv   … タスク 1 件ずつ
#   s3_summary.csv  … バケット・種類ごとのファイル数（期間合計・日数・1日最大）
#   s3_daily.csv    … 日別ファイル数
#   s3_buckets.csv  … バケットごとの数え方（versions = 削除済みも含む / current = 今残っている分だけ）
#   ecs_taskdefs.csv… タスク定義の CPU / メモリ
#   b008_processed_files.csv … B008 が取り込んで消した CSV 数（aws-s3-outputs-csv は取り込み後に消えるため）
# 料金の目安: Logs Insights はスキャン量課金（1GB あたり数円）。ロググループ × 30 日 × 1〜2 本のクエリ。
# =============================================================================
set -euo pipefail
REGION="${REGION:-ap-northeast-1}"
DAYS="${DAYS:-30}"
HERE="$(cd "$(dirname "$0")" && pwd)"
OUT_DIR="${OUT_DIR:-${HERE}/ecs_spot_metrics_$(date +%Y%m%d)}"

command -v aws >/dev/null 2>&1 || { echo "aws CLI がありません"; exit 1; }
command -v python3 >/dev/null 2>&1 || { echo "python3 がありません"; exit 1; }

ACCOUNT="$(aws sts get-caller-identity --query Account --output text)"
echo "アカウント ${ACCOUNT} / リージョン ${REGION} / 期間 ${DAYS} 日 / 出力 ${OUT_DIR}"

REGION="${REGION}" DAYS="${DAYS}" OUT_DIR="${OUT_DIR}" python3 "${HERE}/collect_ecs_spot_metrics.py"

echo
echo "==== ecs_summary.csv ===="
cat "${OUT_DIR}/ecs_summary.csv" 2>/dev/null || true
echo
echo "==== s3_summary.csv ===="
cat "${OUT_DIR}/s3_summary.csv" 2>/dev/null || true
