package dev.web.api.bm_a045;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import dev.web.api.bm_a013.TtlCache;
import dev.web.api.bm_a045.PermissionErrorDtos.FailedGroup;
import dev.web.api.bm_a045.PermissionErrorDtos.PermissionErrorItem;
import dev.web.api.bm_a045.PermissionErrorDtos.PermissionErrorResponse;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.services.cloudwatchlogs.CloudWatchLogsClient;
import software.amazon.awssdk.services.cloudwatchlogs.model.CloudWatchLogsException;
import software.amazon.awssdk.services.cloudwatchlogs.model.DescribeLogGroupsRequest;
import software.amazon.awssdk.services.cloudwatchlogs.model.DescribeLogGroupsResponse;
import software.amazon.awssdk.services.cloudwatchlogs.model.FilterLogEventsRequest;
import software.amazon.awssdk.services.cloudwatchlogs.model.FilterLogEventsResponse;
import software.amazon.awssdk.services.cloudwatchlogs.model.FilteredLogEvent;
import software.amazon.awssdk.services.cloudwatchlogs.model.LogGroup;

/**
 * 権限エラー確認（BM_A045。2026-12-13 追加）
 *
 * <p>CloudWatch Logs の Lambda（/aws/lambda/*）・ECS（/ecs/*）の全ロググループから、権限エラー
 * （AccessDenied・not authorized to perform など）のログを探し、ロググループ × ロール × 操作 × リソース ごとにまとめる。</p>
 * <ul>
 *   <li>FilterLogEvents（ログの中身を CloudWatch 側で絞る。Logs Insights と違い読んだ量での料金はかからない）。</li>
 *   <li>1 ロググループ {@value #MAX_EVENTS_PER_GROUP} 件まで。超えたら truncated。</li>
 *   <li>結果は TtlCache（AWS ダッシュボードと同じ）でしばらく持つ。refresh=true で取り直す。</li>
 *   <li>メッセージの password・secret・token の値は伏せる。</li>
 * </ul>
 * <p>web のタスクロールに logs:DescribeLogGroups・logs:FilterLogEvents が要る。</p>
 */
@Slf4j
@Service
public class PermissionErrorService {

	/** 調べるロググループの接頭辞 */
	static final List<String> PREFIXES = List.of("/aws/lambda/", "/ecs/");

	/** CloudWatch Logs のフィルター（どれか 1 つを含む） */
	static final String FILTER = "?AccessDenied ?AccessDeniedException ?UnauthorizedOperation ?UnauthorizedAccess"
			+ " ?\"not authorized to perform\" ?\"is not authorized\" ?\"Access Denied\"";

	/** 調べる時間の上限（7 日） */
	static final int MAX_HOURS = 168;

	/** 1 ロググループから読む件数の上限 */
	static final int MAX_EVENTS_PER_GROUP = 300;

	private static final ZoneId JST = ZoneId.of("Asia/Tokyo");

	/** 日時の形（文字列のまま並べ替えられるように桁をそろえる） */
	private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX");

	/** 「… is not authorized to perform: s3:PutObject on resource: "arn…" because …」 */
	static final Pattern NOT_AUTHORIZED = Pattern.compile(
			"(arn:aws[\\w-]*:(?:sts|iam)::\\d+:[\\w-]+/[^\\s\"]+)\\s+is not authorized to perform:\\s+([\\w-]+:[\\w*]+)"
					+ "(?:\\s+on resource:\\s+\"?([^\"\\s]+)\"?)?");

	/** 「because no identity-based policy allows the s3:PutObject action」など */
	static final Pattern BECAUSE = Pattern.compile("because ([^.\\n\"]+)");

	/** 「when calling the PutObject operation」 */
	static final Pattern OPERATION = Pattern.compile("when calling the (\\w+) operation");

	/** Java SDK の「(Service: S3, Status Code: 403」 */
	static final Pattern SERVICE = Pattern.compile("\\(Service: ([\\w ]+?), Status Code: (\\d+)");

	/** 伏せる値 */
	static final Pattern SECRET = Pattern.compile("(?i)(password|passwd|secret|token|authorization)([\"']?\\s*[:=]\\s*)[\"']?[^\\s\"',}]+");

	private final CloudWatchLogsClient logs;

	private final TtlCache cache;

	public PermissionErrorService(CloudWatchLogsClient logs, TtlCache cache) {
		this.logs = logs;
		this.cache = cache;
	}

	/**
	 * @param hours 何時間前から（1〜{@value #MAX_HOURS}）
	 * @param refresh キャッシュを使わない
	 */
	public PermissionErrorResponse search(int hours, boolean refresh) {
		final int h = Math.max(1, Math.min(MAX_HOURS, hours));
		return cache.get("bm_a045:permission-errors:" + h, refresh, () -> load(h));
	}

	PermissionErrorResponse load(int hours) {
		long to = System.currentTimeMillis();
		long from = to - hours * 3600_000L;
		PermissionErrorResponse res = new PermissionErrorResponse();
		res.setHours(hours);
		res.setFrom(toJst(from));
		res.setTo(toJst(to));

		Map<String, PermissionErrorItem> grouped = new LinkedHashMap<>();
		for (String group : listLogGroups()) {
			res.setScannedGroups(res.getScannedGroups() + 1);
			try {
				int n = 0;
				String next = null;
				do {
					FilterLogEventsResponse r = filterWithRetry(group, from, to, next);
					for (FilteredLogEvent e : r.events()) {
						add(grouped, group, e);
						n++;
					}
					next = r.nextToken();
					if (n >= MAX_EVENTS_PER_GROUP && next != null) {
						res.setTruncated(true);
						break;
					}
				} while (next != null);
				res.setTotalEvents(res.getTotalEvents() + n);
			} catch (RuntimeException ex) {
				FailedGroup f = new FailedGroup();
				f.setLogGroup(group);
				f.setError(ex.getClass().getSimpleName() + ": " + ex.getMessage());
				res.getFailedGroups().add(f);
				log.warn("[permission-errors] {} を読めませんでした: {}", group, ex.toString());
			}
		}
		List<PermissionErrorItem> items = new ArrayList<>(grouped.values());
		items.sort(Comparator.comparing(PermissionErrorItem::getLastAt, Comparator.nullsLast(Comparator.reverseOrder())));
		res.setItems(items);
		return res;
	}

	/** /aws/lambda/・/ecs/ のロググループ（保存量 0 のものは除く） */
	List<String> listLogGroups() {
		List<String> out = new ArrayList<>();
		for (String prefix : PREFIXES) {
			String next = null;
			do {
				DescribeLogGroupsResponse r = logs.describeLogGroups(DescribeLogGroupsRequest.builder()
						.logGroupNamePrefix(prefix).nextToken(next).build());
				for (LogGroup g : r.logGroups()) {
					if (g.storedBytes() == null || g.storedBytes() > 0) {
						out.add(g.logGroupName());
					}
				}
				next = r.nextToken();
			} while (next != null);
		}
		return out;
	}

	/** FilterLogEvents（混み合ったら少し待って 3 回まで） */
	private FilterLogEventsResponse filterWithRetry(String group, long from, long to, String next) {
		FilterLogEventsRequest req = FilterLogEventsRequest.builder()
				.logGroupName(group).startTime(from).endTime(to).filterPattern(FILTER)
				.limit(100).nextToken(next).build();
		for (int i = 0;; i++) {
			try {
				return logs.filterLogEvents(req);
			} catch (CloudWatchLogsException e) {
				String code = e.awsErrorDetails() == null ? "" : e.awsErrorDetails().errorCode();
				if (i < 3 && ("ThrottlingException".equals(code) || e.statusCode() == 429)) {
					sleep(400L * (i + 1));
					continue;
				}
				throw e;
			}
		}
	}

	/** 1 件を、ロググループ × ロール × 操作 × リソース でまとめる */
	static void add(Map<String, PermissionErrorItem> grouped, String group, FilteredLogEvent e) {
		String msg = e.message() == null ? "" : e.message();
		String principalArn = "";
		String action = "";
		String resource = "";
		Matcher m = NOT_AUTHORIZED.matcher(msg);
		if (m.find()) {
			principalArn = m.group(1);
			action = m.group(2);
			resource = m.group(3) == null ? "" : m.group(3);
		}
		if (action.isEmpty()) {
			Matcher op = OPERATION.matcher(msg);
			Matcher sv = SERVICE.matcher(msg);
			if (op.find()) {
				action = op.group(1) + "（API 名）";
			} else if (sv.find()) {
				action = sv.group(1).trim() + "（HTTP " + sv.group(2) + "）";
			} else {
				action = "不明";
			}
		}
		String role = roleOf(principalArn);
		String key = group + "\t" + role + "\t" + action + "\t" + resource;
		PermissionErrorItem it = grouped.get(key);
		String at = toJst(e.timestamp() == null ? 0L : e.timestamp());
		if (it == null) {
			it = new PermissionErrorItem();
			it.setLogGroup(group);
			it.setKind(group.startsWith("/aws/lambda/") ? "Lambda" : "ECS");
			it.setRole(role);
			it.setPrincipal(principalArn.isEmpty() ? "" : principalArn.substring(principalArn.lastIndexOf('/') + 1));
			it.setAction(action);
			it.setResource(resource);
			Matcher b = BECAUSE.matcher(msg);
			it.setReason(b.find() ? b.group(1).trim() : "");
			it.setFirstAt(at);
			it.setLastAt(at);
			suggest(it);
			grouped.put(key, it);
		}
		it.setCount(it.getCount() + 1);
		if (at.compareTo(it.getFirstAt()) < 0) {
			it.setFirstAt(at);
		}
		if (at.compareTo(it.getLastAt()) >= 0) {
			it.setLastAt(at);
			it.setSampleMessage(mask(msg));
		}
	}

	/** 直し方の例（ロールと「サービス:操作」が分かるときだけ） */
	static void suggest(PermissionErrorItem it) {
		if (it.getRole().isEmpty() || !it.getAction().matches("[\\w-]+:[\\w*]+")) {
			return;
		}
		String resource = it.getResource().isEmpty() ? "*" : it.getResource();
		String policy = "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Effect\":\"Allow\",\"Action\":\""
				+ it.getAction() + "\",\"Resource\":\"" + resource + "\"}]}";
		String name = "Allow" + it.getAction().replaceAll("[^A-Za-z0-9]", "");
		it.setSuggestedPolicy(policy);
		it.setSuggestedCommand("aws iam put-role-policy --role-name " + it.getRole() + " --policy-name " + name
				+ " --policy-document '" + policy + "'");
	}

	/** arn:aws:sts::123:assumed-role/ROLE/session → ROLE、arn:aws:iam::123:role/ROLE → ROLE。それ以外は空 */
	static String roleOf(String arn) {
		if (arn == null || arn.isEmpty()) {
			return "";
		}
		String[] p = arn.split(":", 6);
		if (p.length < 6) {
			return "";
		}
		String[] r = p[5].split("/");
		if (r.length >= 2 && ("assumed-role".equals(r[0]) || "role".equals(r[0]))) {
			return r[1];
		}
		return "";
	}

	static String mask(String msg) {
		String s = SECRET.matcher(msg).replaceAll("$1$2***");
		return s.length() > 800 ? s.substring(0, 800) + "…" : s;
	}

	static String toJst(long epochMillis) {
		return OffsetDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), JST).format(ISO);
	}

	private static void sleep(long ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
