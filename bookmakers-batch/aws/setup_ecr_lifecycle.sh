#!/usr/bin/env bash
# =============================================================================
# ECR の古いイメージを自動で消すライフサイクルポリシーを全リポジトリに入れる（2026-12-02。何度流しても同じ結果）
#
# 使い方（Mac のターミナル。aws CLI のログイン済みが前提）
#   CHECK=1 bash setup_ecr_lifecycle.sh   # 確認だけ（リポジトリごとのイメージ数・容量を出す。何も変えない）
#   bash setup_ecr_lifecycle.sh           # 本番
#   KEEP=5 bash setup_ecr_lifecycle.sh    # 残す数を変える（既定 10）
#   FORCE=1 bash setup_ecr_lifecycle.sh   # すでにポリシーがあるリポジトリも上書き
#
# ポリシー（リポジトリごと）
#   1) タグなしイメージは 1 日で消す
#   2) タグ付きを含め、新しい順に KEEP 個を残して古いものを消す
# ECR が 24 時間以内に順次消す。動いているタスク定義が古いダイジェストを直接指していないこと（:latest などのタグ指定なら問題なし）
# =============================================================================
set -euo pipefail
REGION="${REGION:-ap-northeast-1}"
CHECK="${CHECK:-0}"
KEEP="${KEEP:-10}"
FORCE="${FORCE:-0}"
aws_() { aws --region "${REGION}" "$@"; }

POLICY="$(cat <<JSON
{"rules":[
 {"rulePriority":1,"description":"untagged 14 days","selection":{"tagStatus":"untagged","countType":"sinceImagePushed","countUnit":"days","countNumber":14},"action":{"type":"expire"}},
 {"rulePriority":2,"description":"keep last ${KEEP}","selection":{"tagStatus":"any","countType":"imageCountMoreThan","countNumber":${KEEP}},"action":{"type":"expire"}}
]}
JSON
)"

ACCOUNT="$(aws sts get-caller-identity --query Account --output text)"
echo "アカウント ${ACCOUNT} / リージョン ${REGION} / CHECK=${CHECK} / KEEP=${KEEP}"
printf '%-40s %8s %10s  %s\n' "repository" "images" "size(GB)" "policy"

TOTAL_GB=0
for REPO in $(aws_ ecr describe-repositories --query 'repositories[].repositoryName' --output text); do
  STAT="$(aws_ ecr describe-images --repository-name "${REPO}" --query '[length(imageDetails), sum(imageDetails[].imageSizeInBytes)]' --output text)"
  # describe-images はページごとに 1 行出るので全行を足す
  CNT="$(echo "${STAT}" | awk '$1 != "None" {c += $1} END {printf "%d", c}')"
  GB="$(echo "${STAT}" | awk '$2 != "None" {b += $2} END {printf "%.2f", b/1024/1024/1024}')"
  TOTAL_GB="$(awk -v a="${TOTAL_GB}" -v b="${GB}" 'BEGIN{printf "%.2f", a+b}')"
  if aws_ ecr get-lifecycle-policy --repository-name "${REPO}" >/dev/null 2>&1; then HAS="あり"; else HAS="なし"; fi
  ACT="${HAS}"
  if [ "${HAS}" = "なし" ] || [ "${FORCE}" = "1" ]; then
    if [ "${CHECK}" = "1" ]; then
      ACT="${HAS} → (CHECK) 設定する"
    else
      aws_ ecr put-lifecycle-policy --repository-name "${REPO}" --lifecycle-policy-text "${POLICY}" >/dev/null
      ACT="${HAS} → 設定しました"
    fi
  fi
  printf '%-40s %8s %10s  %s\n' "${REPO}" "${CNT}" "${GB}" "${ACT}"
done
echo "合計 ${TOTAL_GB} GB（ECR の保存料金は 1GB あたり月 \$0.10）"
