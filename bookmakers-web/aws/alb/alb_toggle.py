#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
ALB を開発するときだけ作る（2026-12-02）

  down   : web / front の ECS サービスを 0 台にし、ALB の設定を alb_state.json に保存してから ALB を消す
  up     : alb_state.json から ALB・リスナー・ルール・証明書を作り直し、Route 53 を新しい ALB に向け、サービスを起動
  status : ALB とサービスの状態を表示

消さないもの: ターゲットグループ・セキュリティグループ・ACM 証明書・Route 53 のホストゾーン（どれも無料か常設）
CHECK=1 で何も変えずに、やることだけ表示する。aws CLI を使う（boto3 不要）。
"""
import json
import os
import subprocess
import sys
import time

REGION = os.environ.get("REGION", "ap-northeast-1")
CHECK = os.environ.get("CHECK", "0") == "1"
ALB_NAME = os.environ.get("ALB_NAME", "bookmakers-web-alb")
HERE = os.path.dirname(os.path.abspath(__file__))
STATE = os.environ.get("STATE_FILE", os.path.join(HERE, "alb_state.json"))
# (クラスター, サービス, 起動するときの台数)
SERVICES = [
    ("web-backend", os.environ.get("WEB_SERVICE", "bookmakers-web-service-streh7h1"), int(os.environ.get("WEB_COUNT", "1"))),
    ("web-frontend", os.environ.get("FRONT_SERVICE", "bookmakers-front-service-syrwlvxx"), int(os.environ.get("FRONT_COUNT", "1"))),
]


def say(msg):
    print(msg, flush=True)


def aws(args, mutate=False, check=True):
    cmd = ["aws", "--region", REGION, "--output", "json"] + args
    if mutate and CHECK:
        say("   (CHECK) aws " + " ".join(a if len(a) < 120 else a[:117] + "..." for a in args))
        return {}
    p = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    if p.returncode != 0:
        if check:
            say("❌ aws " + " ".join(args[:2]) + ": " + p.stderr.strip()[:500])
            sys.exit(1)
        return None
    out = p.stdout.strip()
    return json.loads(out) if out else {}


def find_alb():
    r = aws(["elbv2", "describe-load-balancers", "--names", ALB_NAME], check=False)
    if not r or not r.get("LoadBalancers"):
        return None
    return r["LoadBalancers"][0]


def clean_action(a):
    a = dict(a)
    a.pop("Order", None)
    # forward は TargetGroupArn か ForwardConfig の片方だけにする
    if a.get("Type") == "forward" and a.get("TargetGroupArn") and a.get("ForwardConfig"):
        a.pop("ForwardConfig")
    return a


def clean_condition(c):
    c = dict(c)
    if any(k.endswith("Config") for k in c):
        c.pop("Values", None)
    return c


# ---------------------------------------------------------------------------
def capture(lb):
    arn = lb["LoadBalancerArn"]
    attrs = aws(["elbv2", "describe-load-balancer-attributes", "--load-balancer-arn", arn])["Attributes"]
    tags = aws(["elbv2", "describe-tags", "--resource-arns", arn])["TagDescriptions"][0].get("Tags", [])
    listeners = []
    for l in aws(["elbv2", "describe-listeners", "--load-balancer-arn", arn])["Listeners"]:
        certs = aws(["elbv2", "describe-listener-certificates", "--listener-arn", l["ListenerArn"]]).get("Certificates", [])
        rules = []
        for r in aws(["elbv2", "describe-rules", "--listener-arn", l["ListenerArn"]])["Rules"]:
            if r.get("IsDefault"):
                continue
            rules.append({"Priority": int(r["Priority"]),
                          "Conditions": [clean_condition(c) for c in r["Conditions"]],
                          "Actions": [clean_action(a) for a in r["Actions"]]})
        listeners.append({
            "Port": l["Port"], "Protocol": l["Protocol"], "SslPolicy": l.get("SslPolicy"),
            "DefaultCertificate": next((c["CertificateArn"] for c in certs if c.get("IsDefault")), None),
            "ExtraCertificates": [c["CertificateArn"] for c in certs if not c.get("IsDefault")],
            "DefaultActions": [clean_action(a) for a in l["DefaultActions"]],
            "Rules": sorted(rules, key=lambda x: x["Priority"]),
        })
    dns = lb["DNSName"].lower().rstrip(".")
    records = []
    zones = aws(["route53", "list-hosted-zones"])["HostedZones"]
    for z in zones:
        zid = z["Id"].split("/")[-1]
        rs = aws(["route53", "list-resource-record-sets", "--hosted-zone-id", zid])["ResourceRecordSets"]
        for r in rs:
            at = r.get("AliasTarget")
            if at and at["DNSName"].lower().rstrip(".").endswith(dns):
                records.append({"ZoneId": zid, "ZoneName": z["Name"], "Name": r["Name"], "Type": r["Type"],
                                "EvaluateTargetHealth": at.get("EvaluateTargetHealth", False)})
    return {
        "Name": lb["LoadBalancerName"], "Scheme": lb["Scheme"], "Type": lb["Type"],
        "IpAddressType": lb.get("IpAddressType", "ipv4"),
        "Subnets": [az["SubnetId"] for az in lb["AvailabilityZones"]],
        "SecurityGroups": lb.get("SecurityGroups", []),
        "Attributes": [a for a in attrs if a["Key"] != "deletion_protection.enabled"],
        "Tags": tags, "Listeners": listeners, "Records": records,
        "SavedAt": time.strftime("%Y-%m-%d %H:%M:%S"),
    }


def set_services(up):
    for cluster, svc, cnt in SERVICES:
        n = cnt if up else 0
        say("   ECS %s/%s → %d 台" % (cluster, svc, n))
        args = ["ecs", "update-service", "--cluster", cluster, "--service", svc, "--desired-count", str(n)]
        if up:
            # 2026-12-04: 起こすときは新しいデプロイにして、:latest をいまのイメージに解決し直す。
            #  ECS はデプロイしたときのイメージ（digest）を覚えていて、台数を戻すだけだとそれを取りに行く。
            #  その後 latest を push し直して古いイメージが ECR のライフサイクルで消えていると
            #  CannotPullContainerError（... @sha256:... not found）で起動できないため。
            args.append("--force-new-deployment")
        aws(args, mutate=True)


def status():
    lb = find_alb()
    say("ALB %s: %s" % (ALB_NAME, (lb["State"]["Code"] + " " + lb["DNSName"]) if lb else "なし（停止中）"))
    for cluster, svc, _ in SERVICES:
        r = aws(["ecs", "describe-services", "--cluster", cluster, "--services", svc])["services"]
        if r:
            say("ECS %s/%s: desired=%s running=%s" % (cluster, svc, r[0]["desiredCount"], r[0]["runningCount"]))
    say("保存した設定: " + (STATE if os.path.exists(STATE) else "なし"))


def down():
    lb = find_alb()
    say("▶ 1) web / front を 0 台にする")
    set_services(False)
    if not lb:
        say("ALB はもうありません（何もしない）")
        return
    say("▶ 2) ALB の設定を保存: " + STATE)
    st = capture(lb)
    if not st["Listeners"]:
        say("❌ リスナーが取れなかったので消しません")
        sys.exit(1)
    if CHECK:
        say(json.dumps(st, ensure_ascii=False, indent=1))
    else:
        with open(STATE, "w", encoding="utf-8") as f:
            json.dump(st, f, ensure_ascii=False, indent=1)
    say("   リスナー %d・ルール %d・Route 53 レコード %d" % (len(st["Listeners"]), sum(len(l["Rules"]) for l in st["Listeners"]), len(st["Records"])))
    say("▶ 3) ALB を削除（削除保護は外す）")
    aws(["elbv2", "modify-load-balancer-attributes", "--load-balancer-arn", lb["LoadBalancerArn"],
         "--attributes", "Key=deletion_protection.enabled,Value=false"], mutate=True)
    aws(["elbv2", "delete-load-balancer", "--load-balancer-arn", lb["LoadBalancerArn"]], mutate=True)
    if not CHECK:
        aws(["elbv2", "wait", "load-balancers-deleted", "--load-balancer-arns", lb["LoadBalancerArn"]])
    say("✅ 停止しました。Route 53 のレコードは残したまま（up で新しい ALB に向け直す）")


def up():
    if not os.path.exists(STATE):
        say("❌ " + STATE + " がありません（先に down を一度実行してください）")
        sys.exit(1)
    with open(STATE, encoding="utf-8") as f:
        st = json.load(f)
    lb = find_alb()
    if lb:
        say("▶ 1) ALB はもうあります: " + lb["DNSName"] + "（作成はしない。足りないリスナー・ルールだけ作る）")
    else:
        say("▶ 1) ALB を作成: " + st["Name"])
        args = ["elbv2", "create-load-balancer", "--name", st["Name"], "--type", st["Type"], "--scheme", st["Scheme"],
                "--ip-address-type", st["IpAddressType"], "--subnets"] + st["Subnets"]
        if st["SecurityGroups"]:
            args += ["--security-groups"] + st["SecurityGroups"]
        if st["Tags"]:
            args += ["--tags", json.dumps(st["Tags"])]
        r = aws(args, mutate=True)
        if CHECK:
            lb = {"LoadBalancerArn": "(CHECK)", "DNSName": "(CHECK)", "CanonicalHostedZoneId": "(CHECK)"}
        else:
            lb = r["LoadBalancers"][0]
            say("   待機中（1〜3 分）…")
            aws(["elbv2", "wait", "load-balancer-available", "--load-balancer-arns", lb["LoadBalancerArn"]])
    # 属性: 値が空のもの（ログのバケット等）は送らない。1 回に 20 個までなので 10 個ずつ
    attrs = [a for a in st["Attributes"] if a.get("Value") not in ("", None)]
    for i in range(0, len(attrs), 10):
        aws(["elbv2", "modify-load-balancer-attributes", "--load-balancer-arn", lb["LoadBalancerArn"],
             "--attributes", json.dumps(attrs[i:i + 10])], mutate=True)
    say("▶ 2) リスナー・ルール（あるものは作らない）")
    existing = {}
    if not CHECK:
        for l in aws(["elbv2", "describe-listeners", "--load-balancer-arn", lb["LoadBalancerArn"]])["Listeners"]:
            existing[l["Port"]] = l["ListenerArn"]
    for l in st["Listeners"]:
        if l["Port"] in existing:
            larn = existing[l["Port"]]
            say("   %s:%s はあり" % (l["Protocol"], l["Port"]))
        else:
            args = ["elbv2", "create-listener", "--load-balancer-arn", lb["LoadBalancerArn"],
                    "--protocol", l["Protocol"], "--port", str(l["Port"]),
                    "--default-actions", json.dumps(l["DefaultActions"])]
            if l.get("DefaultCertificate"):
                args += ["--certificates", json.dumps([{"CertificateArn": l["DefaultCertificate"]}])]
            if l.get("SslPolicy"):
                args += ["--ssl-policy", l["SslPolicy"]]
            r = aws(args, mutate=True)
            larn = "(CHECK)" if CHECK else r["Listeners"][0]["ListenerArn"]
            say("   %s:%s を作成" % (l["Protocol"], l["Port"]))
            if l.get("ExtraCertificates"):
                aws(["elbv2", "add-listener-certificates", "--listener-arn", larn, "--certificates",
                     json.dumps([{"CertificateArn": c} for c in l["ExtraCertificates"]])], mutate=True)
        have = set()
        if not CHECK:
            have = set(r["Priority"] for r in aws(["elbv2", "describe-rules", "--listener-arn", larn])["Rules"])
        for rule in l["Rules"]:
            if str(rule["Priority"]) in have:
                say("     rule %s はあり" % rule["Priority"])
                continue
            aws(["elbv2", "create-rule", "--listener-arn", larn, "--priority", str(rule["Priority"]),
                 "--conditions", json.dumps(rule["Conditions"]), "--actions", json.dumps(rule["Actions"])], mutate=True)
            say("     rule %s を作成" % rule["Priority"])
    say("▶ 3) Route 53 を新しい ALB に向ける")
    for rec in st["Records"]:
        change = {"Changes": [{"Action": "UPSERT", "ResourceRecordSet": {
            "Name": rec["Name"], "Type": rec["Type"],
            "AliasTarget": {"HostedZoneId": lb["CanonicalHostedZoneId"], "DNSName": "dualstack." + lb["DNSName"],
                            "EvaluateTargetHealth": rec["EvaluateTargetHealth"]}}}]}
        say("   %s %s（ゾーン %s %s）" % (rec["Name"], rec["Type"], rec["ZoneName"], rec["ZoneId"]))
        aws(["route53", "change-resource-record-sets", "--hosted-zone-id", rec["ZoneId"], "--change-batch", json.dumps(change)], mutate=True)
    say("▶ 4) web / front を起動")
    set_services(True)
    if not CHECK:
        say("   サービスが安定するまで待機（最大 10 分）…")
        for cluster, svc, _ in SERVICES:
            aws(["ecs", "wait", "services-stable", "--cluster", cluster, "--services", svc], check=False)
    say("✅ 起動しました: https://" + (st["Records"][0]["Name"].rstrip(".") if st["Records"] else lb["DNSName"]))
    say("   （DNS の切り替わりに数分かかることがある）")


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else "status"
    say("リージョン %s / ALB %s / CHECK=%s" % (REGION, ALB_NAME, "1" if CHECK else "0"))
    {"up": up, "down": down, "status": status}.get(cmd, status)()
