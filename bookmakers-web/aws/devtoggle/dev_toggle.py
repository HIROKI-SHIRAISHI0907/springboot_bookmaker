#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
あまり触らない AWS リソースを「使わない間は消す（止める）・開発するときに戻す」（2026-12-14）

  inventory          : 置いておくだけでお金がかかるものを一覧にする（読み取りのみ）。対象にするときの JSON も出す
  status  [GROUP]    : dev_toggle_targets.json に書いたものの今の状態
  down    GROUP|all  : 止める・消す。戻すための設定は dev_toggle_state.json に保存
  up      GROUP|all  : dev_toggle_state.json から戻す

対象は dev_toggle_targets.json に書く（type ごとの書き方は README.md）。
  alb       : bookmakers-web/aws/alb/alb_toggle.py をそのまま呼ぶ（web/front の起動停止も含む）
  ecs       : ECS サービスを 0 台に → 戻すときは保存した台数で、新しいデプロイにして起動
  schedule  : EventBridge Scheduler を DISABLED / ENABLED
  rule      : EventBridge ルールを disable / enable
  rds       : RDS（インスタンス / Aurora クラスター）を stop / start ※ AWS が 7 日で自動起動する
  vpce      : VPC エンドポイント（Interface）を設定保存して削除 → 作り直す（ID は変わる）
  nat       : NAT ゲートウェイを設定と経路を保存して削除 → 作り直して経路を戻す（EIP は残す）

CHECK=1 で何も変えずに、やることだけ表示する。aws CLI を使う（boto3 不要）。秘密情報は保存しない。
"""
import json
import os
import subprocess
import sys
import time

REGION = os.environ.get("REGION", "ap-northeast-1")
CHECK = os.environ.get("CHECK", "0") == "1"
HERE = os.path.dirname(os.path.abspath(__file__))
TARGETS = os.environ.get("TARGETS_FILE", os.path.join(HERE, "dev_toggle_targets.json"))
STATE = os.environ.get("STATE_FILE", os.path.join(HERE, "dev_toggle_state.json"))
ALB_PY = os.environ.get("ALB_TOGGLE_PY", os.path.join(HERE, "..", "alb", "alb_toggle.py"))
WAIT_SEC = int(os.environ.get("WAIT_SEC", "900"))

# 月額の目安（東京リージョン・2026 年時点の公開価格からの概算。実際の請求は Cost Explorer で確認）
COST = {"alb": 17.7, "nat": 45.0, "vpce_az": 10.2, "ipv4": 3.6}

# down は上から、up は下から（下にあるものほど先に必要）
ORDER = ["schedule", "rule", "ecs", "alb", "vpce", "nat", "rds"]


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


def load_json(path, default):
    if not os.path.exists(path):
        return default
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def save_state(st):
    if CHECK:
        say("   (CHECK) 保存しない: " + STATE)
        return
    tmp = STATE + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(st, f, ensure_ascii=False, indent=2)
    os.replace(tmp, STATE)


def item_key(it):
    t = it["type"]
    if t == "ecs":
        return "ecs:%s/%s" % (it["cluster"], it["service"])
    if t == "schedule":
        return "schedule:%s/%s" % (it.get("group", "default"), it["name"])
    if t in ("rule", "rds", "vpce", "nat"):
        return "%s:%s" % (t, it.get("id") or it.get("name"))
    return t


def wait_until(desc, fn):
    """fn() が True を返すまで待つ。CHECK のときは待たない"""
    if CHECK:
        return
    start = time.time()
    while True:
        if fn():
            return
        if time.time() - start > WAIT_SEC:
            say("❌ %s が %d 秒たっても終わりません。AWS コンソールで確認してください" % (desc, WAIT_SEC))
            sys.exit(1)
        time.sleep(15)


# ---------------------------------------------------------------------------
# ECS サービス
def ecs_desc(it):
    r = aws(["ecs", "describe-services", "--cluster", it["cluster"], "--services", it["service"]])
    s = [x for x in r.get("services", []) if x.get("status") == "ACTIVE"]
    return s[0] if s else None


def ecs_status(it, saved):
    s = ecs_desc(it)
    if not s:
        return "サービスなし"
    return "desired=%s running=%s（戻す台数 %s）" % (s["desiredCount"], s["runningCount"], saved.get("desiredCount", it.get("count", "-")))


def ecs_down(it, saved):
    s = ecs_desc(it)
    if not s:
        say("   サービスがありません（何もしない）")
        return saved
    if s["desiredCount"] > 0:
        saved = {"desiredCount": s["desiredCount"]}
    aws(["ecs", "update-service", "--cluster", it["cluster"], "--service", it["service"], "--desired-count", "0"], mutate=True)
    say("   %s → 0 台（戻す台数 %s）" % (it["service"], saved.get("desiredCount", "-")))
    return saved


def ecs_up(it, saved):
    n = int(it.get("count") or saved.get("desiredCount") or 1)
    # :latest を今のイメージに解決し直すため新しいデプロイにする（alb_toggle と同じ理由）
    aws(["ecs", "update-service", "--cluster", it["cluster"], "--service", it["service"],
         "--desired-count", str(n), "--force-new-deployment"], mutate=True)
    say("   %s → %d 台" % (it["service"], n))
    return saved


# ---------------------------------------------------------------------------
# EventBridge Scheduler（update-schedule は全項目を渡す必要があるので get した内容をそのまま戻す）
SCHED_KEYS = ["Name", "GroupName", "ScheduleExpression", "ScheduleExpressionTimezone", "FlexibleTimeWindow",
              "Target", "Description", "StartDate", "EndDate", "KmsKeyArn", "ActionAfterCompletion"]


def sched_get(it):
    return aws(["scheduler", "get-schedule", "--name", it["name"], "--group-name", it.get("group", "default")], check=False)


def sched_status(it, saved):
    s = sched_get(it)
    return (s.get("State") + " " + s.get("ScheduleExpression", "")) if s else "スケジュールなし"


def sched_set(it, state):
    s = sched_get(it)
    if not s:
        say("   スケジュール %s がありません（何もしない）" % it["name"])
        return
    if s.get("State") == state:
        say("   %s はもう %s" % (it["name"], state))
        return
    body = {k: s[k] for k in SCHED_KEYS if s.get(k) not in (None, "")}
    body["State"] = state
    aws(["scheduler", "update-schedule", "--cli-input-json", json.dumps(body, ensure_ascii=False)], mutate=True)
    say("   %s → %s" % (it["name"], state))


def sched_down(it, saved):
    sched_set(it, "DISABLED")
    return saved


def sched_up(it, saved):
    sched_set(it, "ENABLED")
    return saved


# ---------------------------------------------------------------------------
# EventBridge ルール
def rule_status(it, saved):
    r = aws(["events", "describe-rule", "--name", it["name"]], check=False)
    return (r.get("State", "") + " " + r.get("ScheduleExpression", "")) if r else "ルールなし"


def rule_down(it, saved):
    aws(["events", "disable-rule", "--name", it["name"]], mutate=True)
    say("   %s → DISABLED" % it["name"])
    return saved


def rule_up(it, saved):
    aws(["events", "enable-rule", "--name", it["name"]], mutate=True)
    say("   %s → ENABLED" % it["name"])
    return saved


# ---------------------------------------------------------------------------
# RDS（cluster: true なら Aurora）
def rds_state(it):
    if it.get("cluster"):
        r = aws(["rds", "describe-db-clusters", "--db-cluster-identifier", it["id"]], check=False)
        return r["DBClusters"][0]["Status"] if r and r.get("DBClusters") else None
    r = aws(["rds", "describe-db-instances", "--db-instance-identifier", it["id"]], check=False)
    return r["DBInstances"][0]["DBInstanceStatus"] if r and r.get("DBInstances") else None


def rds_status(it, saved):
    return rds_state(it) or "DB なし"


def rds_down(it, saved):
    st = rds_state(it)
    if st != "available":
        say("   %s は %s（available のときだけ止める）" % (it["id"], st))
        return saved
    if it.get("cluster"):
        aws(["rds", "stop-db-cluster", "--db-cluster-identifier", it["id"]], mutate=True)
    else:
        aws(["rds", "stop-db-instance", "--db-instance-identifier", it["id"]], mutate=True)
    say("   %s → stop（※ 7 日たつと AWS が自動で起動します。長く止めるなら down を週 1 回）" % it["id"])
    return saved


def rds_up(it, saved):
    st = rds_state(it)
    if st != "stopped":
        say("   %s は %s（stopped のときだけ起動する）" % (it["id"], st))
        return saved
    if it.get("cluster"):
        aws(["rds", "start-db-cluster", "--db-cluster-identifier", it["id"]], mutate=True)
    else:
        aws(["rds", "start-db-instance", "--db-instance-identifier", it["id"]], mutate=True)
    say("   %s → start（使えるまで 5〜10 分）" % it["id"])
    wait_until("RDS 起動", lambda: rds_state(it) == "available")
    return saved


# ---------------------------------------------------------------------------
# VPC エンドポイント（Interface）。作り直すと ID が変わるので、state の currentId で追う
def vpce_find(it, saved):
    vid = saved.get("currentId") or it["id"]
    r = aws(["ec2", "describe-vpc-endpoints", "--vpc-endpoint-ids", vid], check=False)
    eps = [e for e in (r or {}).get("VpcEndpoints", []) if e["State"].lower() not in ("deleted", "deleting")]
    return eps[0] if eps else None


def vpce_status(it, saved):
    e = vpce_find(it, saved)
    if not e:
        return "なし（削除済み）" + ("・設定保存あり" if saved.get("config") else "・設定保存なし")
    return "%s %s %s（AZ %d 個）" % (e["VpcEndpointId"], e["ServiceName"], e["State"], len(e.get("SubnetIds", [])))


def vpce_down(it, saved):
    e = vpce_find(it, saved)
    if not e:
        say("   もうありません（何もしない）")
        return saved
    if e["VpcEndpointType"] != "Interface":
        say("   %s は %s 型（Gateway 型は無料なので消さない）" % (e["VpcEndpointId"], e["VpcEndpointType"]))
        return saved
    cfg = {"VpcId": e["VpcId"], "ServiceName": e["ServiceName"], "VpcEndpointType": e["VpcEndpointType"],
           "SubnetIds": e.get("SubnetIds", []), "SecurityGroupIds": [g["GroupId"] for g in e.get("Groups", [])],
           "PrivateDnsEnabled": e.get("PrivateDnsEnabled", False), "IpAddressType": e.get("IpAddressType"),
           "PolicyDocument": e.get("PolicyDocument"), "Tags": e.get("Tags", [])}
    saved = {"config": cfg, "currentId": e["VpcEndpointId"], "savedAt": time.strftime("%Y-%m-%d %H:%M:%S")}
    aws(["ec2", "delete-vpc-endpoints", "--vpc-endpoint-ids", e["VpcEndpointId"]], mutate=True)
    say("   %s（%s）を削除" % (e["VpcEndpointId"], e["ServiceName"]))
    return saved


def vpce_up(it, saved):
    if vpce_find(it, saved):
        say("   もうあります（何もしない）")
        return saved
    cfg = saved.get("config")
    if not cfg:
        say("   ❌ 保存した設定がありません（down していないか、state ファイルがない）")
        return saved
    args = ["ec2", "create-vpc-endpoint", "--vpc-id", cfg["VpcId"], "--service-name", cfg["ServiceName"],
            "--vpc-endpoint-type", cfg["VpcEndpointType"], "--subnet-ids"] + cfg["SubnetIds"]
    if cfg["SecurityGroupIds"]:
        args += ["--security-group-ids"] + cfg["SecurityGroupIds"]
    args.append("--private-dns-enabled" if cfg["PrivateDnsEnabled"] else "--no-private-dns-enabled")
    if cfg.get("IpAddressType"):
        args += ["--ip-address-type", cfg["IpAddressType"]]
    if cfg.get("PolicyDocument"):
        args += ["--policy-document", cfg["PolicyDocument"]]
    if cfg.get("Tags"):
        args += ["--tag-specifications", json.dumps([{"ResourceType": "vpc-endpoint", "Tags": cfg["Tags"]}])]
    r = aws(args, mutate=True)
    new_id = (r or {}).get("VpcEndpoint", {}).get("VpcEndpointId")
    if CHECK:
        say("   (CHECK) %s を作り直す予定" % cfg["ServiceName"])
    if new_id:
        saved = dict(saved, currentId=new_id)
        say("   作り直し: %s（%s）" % (new_id, cfg["ServiceName"]))
        wait_until("VPC エンドポイント作成", lambda: (vpce_find(it, saved) or {}).get("State", "").lower() == "available")
    return saved


# ---------------------------------------------------------------------------
# NAT ゲートウェイ。EIP は残す（IP が変わると許可リストなどが壊れるため。EIP 単体は月 約 $3.6）
def nat_find(it, saved):
    nid = saved.get("currentId") or it["id"]
    r = aws(["ec2", "describe-nat-gateways", "--nat-gateway-ids", nid], check=False)
    gws = [g for g in (r or {}).get("NatGateways", []) if g["State"] in ("pending", "available")]
    return gws[0] if gws else None


def nat_routes(nat_id):
    r = aws(["ec2", "describe-route-tables", "--filters", "Name=route.nat-gateway-id,Values=" + nat_id])
    out = []
    for t in r.get("RouteTables", []):
        for rt in t.get("Routes", []):
            if rt.get("NatGatewayId") == nat_id:
                out.append({"RouteTableId": t["RouteTableId"],
                            "Dest": rt.get("DestinationCidrBlock") or rt.get("DestinationIpv6CidrBlock"),
                            "Ipv6": "DestinationIpv6CidrBlock" in rt})
    return out


def nat_status(it, saved):
    g = nat_find(it, saved)
    if not g:
        return "なし（削除済み）" + ("・設定保存あり" if saved.get("config") else "・設定保存なし")
    return "%s %s" % (g["NatGatewayId"], g["State"])


def nat_down(it, saved):
    g = nat_find(it, saved)
    if not g:
        say("   もうありません（何もしない）")
        return saved
    addrs = g.get("NatGatewayAddresses", [])
    cfg = {"SubnetId": g["SubnetId"], "ConnectivityType": g.get("ConnectivityType", "public"),
           "AllocationId": addrs[0].get("AllocationId") if addrs else None,
           "Routes": nat_routes(g["NatGatewayId"]), "Tags": g.get("Tags", [])}
    saved = {"config": cfg, "currentId": g["NatGatewayId"], "savedAt": time.strftime("%Y-%m-%d %H:%M:%S")}
    say("   経路 %d 件を保存（NAT がない間、その経路は blackhole になる）" % len(cfg["Routes"]))
    aws(["ec2", "delete-nat-gateway", "--nat-gateway-id", g["NatGatewayId"]], mutate=True)
    say("   %s を削除（EIP %s は残す）" % (g["NatGatewayId"], cfg["AllocationId"] or "-"))
    return saved


def nat_up(it, saved):
    if nat_find(it, saved):
        say("   もうあります（何もしない）")
        return saved
    cfg = saved.get("config")
    if not cfg:
        say("   ❌ 保存した設定がありません")
        return saved
    args = ["ec2", "create-nat-gateway", "--subnet-id", cfg["SubnetId"], "--connectivity-type", cfg["ConnectivityType"]]
    if cfg.get("AllocationId"):
        args += ["--allocation-id", cfg["AllocationId"]]
    if cfg.get("Tags"):
        args += ["--tag-specifications", json.dumps([{"ResourceType": "natgateway", "Tags": cfg["Tags"]}])]
    r = aws(args, mutate=True)
    new_id = (r or {}).get("NatGateway", {}).get("NatGatewayId", "nat-CHECK")
    saved = dict(saved, currentId=new_id) if not CHECK else saved
    say("   作り直し: %s" % new_id)
    wait_until("NAT ゲートウェイ作成", lambda: (nat_find(it, saved) or {}).get("State") == "available")
    for rt in cfg["Routes"]:
        key = "--destination-ipv6-cidr-block" if rt["Ipv6"] else "--destination-cidr-block"
        aws(["ec2", "replace-route", "--route-table-id", rt["RouteTableId"], key, rt["Dest"],
             "--nat-gateway-id", new_id], mutate=True)
        say("   経路 %s %s → %s" % (rt["RouteTableId"], rt["Dest"], new_id))
    return saved


# ---------------------------------------------------------------------------
# ALB（既存の alb_toggle.py に任せる）
def alb_run(cmd):
    if not os.path.exists(ALB_PY):
        say("   ❌ %s がありません" % ALB_PY)
        return
    env = dict(os.environ, REGION=REGION, CHECK="1" if CHECK else "0")
    p = subprocess.run([sys.executable, ALB_PY, cmd], env=env)
    if p.returncode != 0:
        sys.exit(p.returncode)


def alb_status(it, saved):
    alb_run("status")
    return ""


def alb_down(it, saved):
    alb_run("down")
    return saved


def alb_up(it, saved):
    alb_run("up")
    return saved


HANDLERS = {
    "ecs": (ecs_status, ecs_down, ecs_up),
    "schedule": (sched_status, sched_down, sched_up),
    "rule": (rule_status, rule_down, rule_up),
    "rds": (rds_status, rds_down, rds_up),
    "vpce": (vpce_status, vpce_down, vpce_up),
    "nat": (nat_status, nat_down, nat_up),
    "alb": (alb_status, alb_down, alb_up),
}


# ---------------------------------------------------------------------------
def groups_of(targets, name):
    gs = targets.get("groups", {})
    if name in (None, "", "all"):
        return [(k, v) for k, v in gs.items() if v.get("enabled", True)]
    if name not in gs:
        say("❌ グループ %s が %s にありません（あるもの: %s）" % (name, TARGETS, ", ".join(gs) or "なし"))
        sys.exit(1)
    return [(name, gs[name])]


def validate(it):
    t = it.get("type")
    need = {"ecs": ["cluster", "service"], "schedule": ["name"], "rule": ["name"],
            "rds": ["id"], "vpce": ["id"], "nat": ["id"], "alb": []}
    if t not in need:
        return "type が不正: %s" % t
    miss = [k for k in need[t] if not it.get(k)]
    return ("%s に %s がありません" % (t, ",".join(miss))) if miss else None


def run(cmd, group):
    targets = load_json(TARGETS, None)
    if targets is None:
        say("❌ %s がありません。dev_toggle_targets.sample.json をコピーして作ってください" % TARGETS)
        sys.exit(1)
    state = load_json(STATE, {})
    for gname, g in groups_of(targets, group):
        items = [it for it in g.get("items", []) if it.get("enabled", True)]
        for it in items:
            err = validate(it)
            if err:
                say("❌ [%s] %s" % (gname, err))
                sys.exit(1)
        items.sort(key=lambda it: ORDER.index(it["type"]), reverse=(cmd == "up"))
        say("■ %s%s" % (gname, ("（" + g["description"] + "）") if g.get("description") else ""))
        gstate = state.setdefault(gname, {})
        for it in items:
            key = item_key(it)
            saved = gstate.get(key, {})
            st_fn, down_fn, up_fn = HANDLERS[it["type"]]
            if cmd == "status":
                s = st_fn(it, saved)
                if s:
                    say("  %s: %s" % (key, s))
                continue
            say("▶ %s %s" % ("止める" if cmd == "down" else "戻す", key))
            new = (down_fn if cmd == "down" else up_fn)(it, saved)
            if new != saved:
                gstate[key] = new
                save_state(state)
        if cmd != "status":
            gstate["_last"] = {"cmd": cmd, "at": time.strftime("%Y-%m-%d %H:%M:%S")}
            save_state(state)
    say("✅ 完了" + ("（CHECK: 何も変えていません）" if CHECK else ""))


# ---------------------------------------------------------------------------
def inventory():
    """置いておくだけでお金がかかるものを出す。対象にするなら、出てきた JSON を targets に貼る"""
    total = 0.0
    say("== ECS サービス（desired > 0 のもの。Fargate はタスクが動いている間お金がかかる）")
    for c in aws(["ecs", "list-clusters"]).get("clusterArns", []):
        cname = c.split("/")[-1]
        arns = aws(["ecs", "list-services", "--cluster", c]).get("serviceArns", [])
        for i in range(0, len(arns), 10):
            for s in aws(["ecs", "describe-services", "--cluster", c, "--services"] + arns[i:i + 10]).get("services", []):
                if s["desiredCount"] > 0:
                    say("  %s/%s desired=%d  →  %s" % (cname, s["serviceName"], s["desiredCount"],
                        json.dumps({"type": "ecs", "cluster": cname, "service": s["serviceName"]})))
    say("\n== ロードバランサー（1 台 月 約 $%.1f ＋ パブリック IPv4）" % COST["alb"])
    for lb in aws(["elbv2", "describe-load-balancers"]).get("LoadBalancers", []):
        total += COST["alb"]
        say("  %s %s %s  →  %s" % (lb["LoadBalancerName"], lb["Type"], lb["State"]["Code"],
            '{"type": "alb"}（bookmakers-web-alb のとき）'))
    say("\n== NAT ゲートウェイ（1 個 月 約 $%.0f ＋ 通信量）" % COST["nat"])
    for g in aws(["ec2", "describe-nat-gateways", "--filter", "Name=state,Values=available"]).get("NatGateways", []):
        total += COST["nat"]
        say("  %s subnet=%s  →  %s" % (g["NatGatewayId"], g["SubnetId"], json.dumps({"type": "nat", "id": g["NatGatewayId"]})))
    say("\n== VPC エンドポイント Interface 型（1 AZ 月 約 $%.1f）" % COST["vpce_az"])
    for e in aws(["ec2", "describe-vpc-endpoints", "--filters", "Name=vpc-endpoint-type,Values=Interface"]).get("VpcEndpoints", []):
        if e["State"].lower() in ("deleted", "deleting"):
            continue
        n = max(1, len(e.get("SubnetIds", [])))
        total += COST["vpce_az"] * n
        say("  %s %s AZ=%d  →  %s" % (e["VpcEndpointId"], e["ServiceName"], n, json.dumps({"type": "vpce", "id": e["VpcEndpointId"]})))
    say("\n== RDS（起動中のもの。クラスごとに料金が違うので金額は Cost Explorer で）")
    r = aws(["rds", "describe-db-instances"], check=False) or {}
    for d in r.get("DBInstances", []):
        if d.get("DBClusterIdentifier"):
            continue
        say("  %s %s %s  →  %s" % (d["DBInstanceIdentifier"], d["DBInstanceClass"], d["DBInstanceStatus"],
            json.dumps({"type": "rds", "id": d["DBInstanceIdentifier"]})))
    r = aws(["rds", "describe-db-clusters"], check=False) or {}
    for d in r.get("DBClusters", []):
        say("  %s %s %s  →  %s" % (d["DBClusterIdentifier"], d.get("Engine"), d["Status"],
            json.dumps({"type": "rds", "id": d["DBClusterIdentifier"], "cluster": True})))
    say("\n== Elastic IP（どこにも付いていないものは 1 個 月 約 $%.1f。使わないなら release を検討）" % COST["ipv4"])
    for a in aws(["ec2", "describe-addresses"]).get("Addresses", []):
        free = not a.get("AssociationId")
        if free:
            total += COST["ipv4"]
        say("  %s %s %s" % (a.get("PublicIp"), a.get("AllocationId"), "未使用" if free else "使用中"))
    say("\n== EC2（起動中）")
    r = aws(["ec2", "describe-instances", "--filters", "Name=instance-state-name,Values=running"])
    for res in r.get("Reservations", []):
        for i in res.get("Instances", []):
            nm = next((t["Value"] for t in i.get("Tags", []) if t["Key"] == "Name"), "")
            say("  %s %s %s（このスクリプトでは扱わない。aws ec2 stop-instances で止められる）" % (i["InstanceId"], i["InstanceType"], nm))
    say("\n== EventBridge Scheduler（有効なもの。止めると、それが起動していた ECS/Lambda の代金が止まる）")
    r = aws(["scheduler", "list-schedules", "--state", "ENABLED"], check=False) or {}
    for s in r.get("Schedules", []):
        say("  %s/%s  →  %s" % (s.get("GroupName", "default"), s["Name"],
            json.dumps({"type": "schedule", "name": s["Name"], "group": s.get("GroupName", "default")})))
    say("\n== EventBridge ルール（スケジュール式のある有効なもの）")
    r = aws(["events", "list-rules"], check=False) or {}
    for ru in r.get("Rules", []):
        if ru.get("State") == "ENABLED" and ru.get("ScheduleExpression"):
            say("  %s %s  →  %s" % (ru["Name"], ru["ScheduleExpression"], json.dumps({"type": "rule", "name": ru["Name"]})))
    say("\n目安（ALB・NAT・VPC エンドポイント・未使用 EIP の合計）: 月 約 $%.1f ※ ECS・RDS は含まない" % total)


def main():
    cmd = sys.argv[1] if len(sys.argv) > 1 else "status"
    group = sys.argv[2] if len(sys.argv) > 2 else None
    if cmd == "inventory":
        inventory()
    elif cmd == "status":
        run("status", group)
    elif cmd in ("down", "up"):
        if not group:
            say("❌ グループ名を指定してください（全部なら all）: bash dev_toggle.sh %s <GROUP|all>" % cmd)
            sys.exit(1)
        run(cmd, group)
    else:
        say("使い方: bash dev_toggle.sh inventory | status [GROUP] | down <GROUP|all> | up <GROUP|all>")
        sys.exit(1)


if __name__ == "__main__":
    main()
