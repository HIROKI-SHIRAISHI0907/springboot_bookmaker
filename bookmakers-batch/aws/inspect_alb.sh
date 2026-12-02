#!/usr/bin/env bash
# =============================================================================
# ALB を「開発するときだけ作る」ようにするための現状調査（2026-12-02。読み取りのみ・何も変えない）
#
# 使い方: bash inspect_alb.sh > alb_inspect.txt   → 中身を貼る
# 出すもの: ALB / リスナー（証明書）/ ルール / ターゲットグループ / それを使う ECS サービス / ALB を指す Route 53 レコード
# =============================================================================
set -euo pipefail
REGION="${REGION:-ap-northeast-1}"
aws_() { aws --region "${REGION}" "$@"; }

echo "== ロードバランサー"
aws_ elbv2 describe-load-balancers --query 'LoadBalancers[].[LoadBalancerName,Type,Scheme,DNSName,State.Code,join(`","`,AvailabilityZones[].ZoneName),join(`","`,SecurityGroups)]' --output table

for LB in $(aws_ elbv2 describe-load-balancers --query 'LoadBalancers[].LoadBalancerArn' --output text); do
  echo; echo "== リスナー: ${LB##*/loadbalancer/}"
  aws_ elbv2 describe-listeners --load-balancer-arn "${LB}" --query 'Listeners[].[Port,Protocol,join(`","`,Certificates[].CertificateArn || `[]`),DefaultActions[0].Type,DefaultActions[0].TargetGroupArn || DefaultActions[0].RedirectConfig.Port]' --output table
  for L in $(aws_ elbv2 describe-listeners --load-balancer-arn "${LB}" --query 'Listeners[].ListenerArn' --output text); do
    echo "-- ルール: ${L##*/listener/}"
    aws_ elbv2 describe-rules --listener-arn "${L}" --query 'Rules[].[Priority,join(`";"`,Conditions[].join(`"="`,[Field,join(`","`,Values || PathPatternConfig.Values || HostHeaderConfig.Values || `[]`)])),Actions[0].Type,Actions[0].TargetGroupArn]' --output table
  done
done

echo; echo "== ターゲットグループ"
aws_ elbv2 describe-target-groups --query 'TargetGroups[].[TargetGroupName,Protocol,Port,TargetType,HealthCheckPath,join(`","`,LoadBalancerArns)]' --output table

echo; echo "== ターゲットグループを使っている ECS サービス"
for C in $(aws_ ecs list-clusters --query 'clusterArns[]' --output text); do
  SVCS="$(aws_ ecs list-services --cluster "${C}" --query 'serviceArns[]' --output text)"
  [ -z "${SVCS}" ] && continue
  for S in ${SVCS}; do
    aws_ ecs describe-services --cluster "${C}" --services "${S}" \
      --query 'services[].[clusterArn,serviceName,desiredCount,runningCount,launchType || `"capacityProvider"`,join(`","`,loadBalancers[].join(`":"`,[targetGroupArn,containerName,to_string(containerPort)]))]' --output text
  done
done

echo; echo "== ALB を指している Route 53 レコード"
for Z in $(aws route53 list-hosted-zones --query 'HostedZones[].Id' --output text); do
  aws route53 list-resource-record-sets --hosted-zone-id "${Z}" \
    --query 'ResourceRecordSets[?AliasTarget && contains(AliasTarget.DNSName, `"elb.amazonaws.com"`)].[Name,Type,AliasTarget.DNSName]' --output text
done
