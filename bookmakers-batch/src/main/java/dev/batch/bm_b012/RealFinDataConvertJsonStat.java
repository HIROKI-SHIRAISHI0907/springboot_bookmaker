package dev.batch.bm_b012;


import dev.db.common.dto.TeamPair;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.db.common.dto.SeqKeyDTO;
import dev.db.common.bm.BookDataRepository;
import dev.batch.repository.bm.FetchRequestStatusBatchRepository;
import dev.batch.repository.bm.MatchDetailBatchRepository;
import dev.batch.repository.master.FutureMasterRepository;
import dev.common.config.PathConfig;
import dev.common.constant.B008OutputLockKeysConst;
import dev.common.constant.MessageCdConst;
import dev.common.entity.FutureEntity;
import dev.common.lock.PgAdvisoryLock;
import dev.common.logger.ManageLoggerComponent;
import dev.common.s3.S3Operator;
import dev.common.util.DateOffsetDecisionUtil;

/**
 * RealFinDataConvertJsonStatロジック
 *
 * <p>前日（日本時間 0:00〜23:59）に行われた試合のうち、static_data に「終了済」（times 列）の行が無い試合を
 * { "yyyy-MM-dd": [ {matchKey, matchUrl?}, ... ] } の JSON にして S3（fin/b008_fin_getting_data_N.json）へ出力する。</p>
 *
 * <p>2026-10 修正</p>
 * <ul>
 *   <li>「終了済」は data_category ではなく times 列で判定する（Repository 側）。</li>
 *   <li>static_data を前日の範囲（日付をまたぐ試合のため終わりは +6 時間）に絞り、match_id 単位で1件にする
 *       （過去シーズンの同じカードを拾わない）。</li>
 *   <li>record_time（timestamp・タイムゾーンなし＝日本時間）を UTC とみなして +9 時間していたのを修正。</li>
 *   <li>matchUrl は mid が matchKey と一致するものを優先して取り、一致しない URL は付けない
 *       （別の試合のページを読んで matchKey の試合として保存するのを防ぐ）。</li>
 *   <li>出力する日付は前日（日本時間）のものだけ。</li>
 * </ul>
 *
 * <p>2026-11 追加: B016 試合詳細スクレイピングの入力 JSON も作る（{@link #writeGameDetailPath}）</p>
 * <ul>
 *   <li>前日に開始した試合（future_master の start_flg = '1'）のうち、game_link に試合ID（?mid=）があり、
 *       まだ match_detail_match に登録されていないもの。終了済の有無に関係なく全部（試合詳細は終了済データとは別に取る）。</li>
 *   <li>aws-s3-detail-data-csv の直下に b016_game_detail_path_&lt;連番&gt;.json として置く
 *       （web の FinGettingService と同じ名前の付け方。既に同じ名前があれば次の連番）。
 *       起動 Lambda（ecs-precheck-runner-detail-data）が見つけてスクレイパーを起動し、スクレイパーは読み終わったら消す。</li>
 *   <li>形: { "yyyy-MM-dd": [ {"url": ..., "matchKey": ...}, ... ] }</li>
 *   <li>ここで失敗しても fin の JSON の作成は続ける（ログに出すだけ）。</li>
 * </ul>
 *
 * <p>2026-12-06 追加: 後から登録された予定の拾い直し</p>
 * <ul>
 *   <li>未来データを後から手で登録した試合（例: 12/3 の試合を 12/4 の昼に CSV アップロード）は、
 *       0:10 の時点で future_master に無いため、前日分だけを見ていると終了済・試合詳細のどちらも取られなかった。</li>
 *   <li>終了済: 試合日が前日〜その {@link #RETRY_LATE_DAYS} 日前（＝今日の 1〜7 日前）で、まだ終了済が無い試合を対象にする。</li>
 *   <li>試合詳細（B016）: 同じ期間で、match_detail_match にまだ1件も無い試合を対象にする
 *       （既存の取り直し {@code findRetryDetailTargets} は一部のデータが欠けた試合だけで、1件も無い試合は拾わなかった）。</li>
 *   <li>取れるまで毎日入るので、1 試合あたり最大 7 回。取れたら翌日からは対象外。</li>
 * </ul>
 * @author shiraishitoshio
 */
@Component
public class RealFinDataConvertJsonStat {

	/** プロジェクト名 */
	private static final String PROJECT_NAME = RealFinDataConvertJsonStat.class.getProtectionDomain()
			.getCodeSource().getLocation().getPath();

	/** クラス名 */
	private static final String CLASS_NAME = RealFinDataConvertJsonStat.class.getName();

	/** 実行モード */
	private static final String EXEC_MODE = "REAL_FIN_DATA_CONVERT_JSON";

	private static final String S3_PREFIX = "fin/";

	private static final String FILE_PREFIX = "b008_fin_getting_data_";

	private static final Pattern FILE_PATTERN = Pattern.compile(
			"^" + Pattern.quote(S3_PREFIX + FILE_PREFIX) + "(\\d+)\\.json$");

	private static final Pattern RECORD_TIME_PATTERN = Pattern.compile(
			"^(\\d{4}-\\d{2}-\\d{2})[ T](\\d{2}:\\d{2}:\\d{2})(?:\\.\\d+)?\\s*([+-]\\d{2}(?::?\\d{2})?|Z)?$");

	/** URL の mid= */
	private static final Pattern MID_PATTERN = Pattern.compile("[?&]mid=([^&#]+)");

	/** B016 の入力 JSON（aws-s3-detail-data-csv の直下。web の FinGettingService と同じ） */
	private static final String GAME_DETAIL_PATH_PREFIX = "b016_game_detail_path_";

	/** B016 の入力 JSON の連番 */
	private static final Pattern GAME_DETAIL_PATH_PATTERN = Pattern.compile(
			"^" + Pattern.quote(GAME_DETAIL_PATH_PREFIX) + "(\\d+)\\.json$");

	/** 同じ名前のファイルが既にあったときに次の連番で取り直す回数 */
	private static final int GAME_DETAIL_PATH_RETRY = 5;
	/**
	 * 2026-11-22: 試合詳細の取り直し。試合日が「前日の RETRY_DETAIL_TO_DAYS 日前〜RETRY_DETAIL_FROM_DAYS 日前」
	 * （＝今日の 2〜7 日前）の試合で、リーグとしては提供されているのに無いデータ（J2・J3 の選手スタッツ等）があるものを足す。
	 * 毎日見るので、1 試合あたり最大 6 回取り直す（取れたら翌日からは対象外）。
	 * 2026-11-22: J2・J3 の選手スタッツは試合当日には無く、2〜7 日の間に出るため 2〜4 日前 → 2〜7 日前に延ばした。
	 */
	private static final int RETRY_DETAIL_FROM_DAYS = 1;
	private static final int RETRY_DETAIL_TO_DAYS = 6;

	/** 2026-12-06: 後から登録された予定の拾い直し。前日の何日前まで見るか（6 ＝ 今日の 7 日前まで） */
	private static final int RETRY_LATE_DAYS = 6;

	/** matchUrl が相対パスのときに付けるサイト */
	private static final String SITE = "https://www.flashscore.co.jp";

	@Autowired
	private BookDataRepository bookDataRepository;
	@Autowired
	private FutureMasterRepository futureMasterRepository;
	/** 自動で JSON に入れた試合を「依頼中」にする（突合画面の取得状況。2026-12-08 追加） */
	@Autowired
	private FetchRequestStatusBatchRepository fetchRequestStatusBatchRepository;
	@Autowired
	private MatchDetailBatchRepository matchDetailBatchRepository;
	@Autowired
	private ObjectMapper objectMapper;
	@Autowired
	private PathConfig pathConfig;
	@Autowired
	private S3Operator s3Operator;
	/** b016_game_detail_path_<連番>.json の連番を決めて書くまでの排他（Web の FinGettingService と同じキー） */
	@Autowired
	private PgAdvisoryLock advisoryLock;
	@Autowired
	private ManageLoggerComponent manageLoggerComponent;

	/** 2026-12-08: delay_postpone から試合の最後の状態を読む（未来データの取り直しの依頼に使う） */
	@Autowired
	private dev.batch.bm_b008.PostponedMatchReader postponedMatchReader;

	/** 未来データの取り直しの依頼ファイル（未来データのバケット。日付ごと。2026-12-08 追加） */
	static final String FUTURE_RESCRAPE_PREFIX = "trigger/future_rescrape_";

	/**
	 * ECS 稼働時間（ecs_slots）の作り直しの依頼ファイル（no_ecs のバケット。日付ごと。2026-12-09 追加）。
	 * 置かれると Lambda no-ecs-slot-refresh が no-game スクレイパーを起動し、今日・明日の ecs_slots を作り直す。
	 */
	static final String SLOT_REFRESH_PREFIX = "trigger/slot_refresh_";

	/** 取り直しを依頼する状態（途中で止まった・日程が変わる試合） */
	private static final java.util.Set<String> RESCRAPE_STATUSES = java.util.Set.of("中断", "中止", "延期");

	/** 古い依頼ファイルを消すまでの日数 */
	private static final int FUTURE_RESCRAPE_KEEP_DAYS = 7;

	/**
	 * 前日分の「終了済が無い試合」を JSON にして S3 へアップロードする。
	 * 既に fin/b008_fin_getting_data_*.json に出力済みの matchKey は除外する。
	 * 同じ matchId は1件だけ（record_time が一番古い行の日付）。
	 */
	public void execute() throws Exception {
		final String METHOD_NAME = "execute";
		this.manageLoggerComponent.init(EXEC_MODE, null);
		this.manageLoggerComponent.debugStartInfoLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME);
		try {
			run(METHOD_NAME);
		} finally {
			this.manageLoggerComponent.debugEndInfoLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME);
			this.manageLoggerComponent.clear();
		}
	}

	private void run(String METHOD_NAME) throws Exception {
		final String outputBucket = pathConfig.getS3BucketsOutputsFin();

		// バッチは日付変更直後(00:10想定)に実行し、「前日1日分」(日本時間)を UTC の ISO 文字列で受け取る
		String[] previousDayRange = DateOffsetDecisionUtil.previousDayRangeAsUtcIsoStrings();
		String dayStart = previousDayRange[0];
		String dayEnd = previousDayRange[1];
		String jstRange = DateOffsetDecisionUtil.toIsoJstRangeString(previousDayRange);
		info(METHOD_NAME, "システム時間検索期間: " + dayStart + "~" + dayEnd + "(日本時間換算: " + jstRange + ")");

		// 出力してよい日付（前日・日本時間）
		LocalDate targetDate = toJstMatchDate(dayStart);
		if (targetDate == null) {
			throw new IllegalStateException("前日の日付を求められません: " + dayStart);
		}

		// 2026-12-06: 後から登録された予定を拾うため、前日〜その RETRY_LATE_DAYS 日前まで見る
		final LocalDate fromDate = targetDate.minusDays(RETRY_LATE_DAYS);
		final String rangeStart = startOfDayUtcIso(fromDate);
		info(METHOD_NAME, "拾い直しの期間（日本時間）: " + fromDate + "〜" + targetDate);

		// 0.2) 2026-12-07: 途中で止まった試合のデータ削除（InterruptedMatchPurgeService）は呼ばない。
		//      中断した試合は止まった時間から再開されるので、途中までのデータも必要なため。

		// 0.5) B016 試合詳細スクレイピングの入力 JSON（失敗しても fin の JSON は作る）
		//      2026-11-22: 取り直し（2〜7 日前の試合）があるので、前日の予定試合が 0 件でも先に作る
		try {
			writeGameDetailPath(rangeStart, dayEnd, targetDate, fromDate);
		} catch (Exception e) {
			this.manageLoggerComponent.debugErrorLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00099I_LOG, e, "B016 の入力 JSON の作成に失敗しました（fin の JSON は続けて作ります）: " + e.getMessage());
		}

		// 0.6) 2026-12-08: 前日に途中で止まった試合（中断・中止・延期）があれば、未来データの取り直しを依頼する
		//      （続きの試合の日程を取り込むため。失敗しても fin の JSON は作る）
		try {
			requestFutureRescrape();
		} catch (Exception e) {
			this.manageLoggerComponent.debugErrorLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00099I_LOG, e, "未来データの取り直しの依頼に失敗しました（fin の JSON は続けて作ります）: " + e.getMessage());
		}

		// 0) 前日〜その RETRY_LATE_DAYS 日前に予定されていた試合（future_master）
		List<FutureEntity> futureList = futureMasterRepository.findTodayFinData(rangeStart, dayEnd);
		long prevDayCount = futureList.stream()
				.filter(f -> targetDate.equals(toJstMatchDate(f.getFutureTime())))
				.count();
		info(METHOD_NAME, "前日の予定試合件数: " + prevDayCount + "（" + fromDate + "〜" + targetDate + " の合計: "
				+ futureList.size() + "）");
		if (futureList.isEmpty()) {
			info(METHOD_NAME, "予定試合が0件のためスキップします");
			return;
		}


		List<TeamPair> teamPairs = futureList.stream()
				.map(f -> new TeamPair(f.getHomeTeamName(), f.getAwayTeamName()))
				.collect(Collectors.toList());

		// 1) static_data のうち、前日の範囲に記録があり、その match_id に「終了済」(times) が無い試合（match_id ごとに1件）
		List<SeqKeyDTO> withoutFinList = bookDataRepository.findMatchIdsWithoutFinishedCategoryByTeams(
				teamPairs, rangeStart, dayEnd);
		info(METHOD_NAME, "終了済が無い試合件数: " + withoutFinList.size());

		// 既に出力済みの matchKey
		Set<String> existingMatchKeys = loadExistingMatchKeys(outputBucket);
		info(METHOD_NAME, "既存matchKey件数: " + existingMatchKeys.size());

		Map<String, FinGettingDTO.Item> itemsByMatchId = new LinkedHashMap<>();
		int skippedExisting = 0;
		int skippedOtherDate = 0;
		int urlMismatch = 0;
		int lateCount = 0;
		for (SeqKeyDTO dto : withoutFinList) {
			String matchId = dto.getMatchId() == null ? "" : dto.getMatchId().trim();
			if (matchId.isEmpty()) {
				continue;
			}
			if (existingMatchKeys.contains(matchId)) {
				skippedExisting++;
				continue;
			}
			LocalDate matchDate = toJstMatchDate(dto.getRecordTime());
			if (matchDate == null) {
				continue;
			}
			// 期間（日本時間の fromDate〜前日）以外の日付は出さない（念のため）
			if (matchDate.isBefore(fromDate) || matchDate.isAfter(targetDate)) {
				skippedOtherDate++;
				continue;
			}
			if (matchDate.isBefore(targetDate)) {
				lateCount++;
			}

			// mid が matchId と一致する URL を優先して取る。一致しなければ URL を付けない（unresolved 扱い）
			String gameLink = futureMasterRepository.findGameLinkForMatch(
					dto.getHomeTeamName(), dto.getAwayTeamName(), matchId, dto.getRecordTime());
			if (gameLink != null && !matchId.equals(extractMid(gameLink))) {
				urlMismatch++;
				info(METHOD_NAME, "URL の mid が matchKey と一致しないため URL を付けません matchKey=" + matchId
						+ " url=" + gameLink);
				gameLink = null;
			}

			FinGettingDTO.Item item = new FinGettingDTO.Item();
			item.setMatchDate(matchDate);
			item.setMatchId(matchId);
			item.setMatchUrl(gameLink);

			FinGettingDTO.Item existing = itemsByMatchId.get(matchId);
			if (existing == null || item.getMatchDate().isBefore(existing.getMatchDate())) {
				itemsByMatchId.put(matchId, item);
			}
		}
		info(METHOD_NAME, "既存matchKeyでスキップ: " + skippedExisting
				+ " / 期間外でスキップ: " + skippedOtherDate
				+ " / URL不一致: " + urlMismatch
				+ " / 出力対象: " + itemsByMatchId.size()
				+ "（うち前日より前の拾い直し: " + lateCount + "）");

		if (itemsByMatchId.isEmpty()) {
			info(METHOD_NAME, "出力対象が0件のためファイル出力・アップロードをスキップします");
			return;
		}

		// 2) 出力用 Map（日付キー昇順）
		Map<String, List<Map<String, Object>>> out = toOutputMap(itemsByMatchId.values());

		// 3) 次の連番を S3 から決定
		final int nextSeq = s3Operator.findNextSequenceNumber(outputBucket, S3_PREFIX + FILE_PREFIX, FILE_PATTERN);
		final String fileName = FILE_PREFIX + nextSeq + ".json";

		// 4) ローカルへ JSON 出力
		final Path jsonFilePath = Paths.get(pathConfig.getB008JsonFolder(), fileName);
		Files.createDirectories(jsonFilePath.getParent());
		objectMapper.writerWithDefaultPrettyPrinter().writeValue(jsonFilePath.toFile(), out);

		// 5) S3 へアップロード
		final String s3Key = S3_PREFIX + fileName;
		s3Operator.uploadFile(outputBucket, s3Key, jsonFilePath);
		info(METHOD_NAME, "アップロード完了: s3://" + outputBucket + "/" + s3Key + " 件数=" + itemsByMatchId.size());

		// 6) 突合画面の「取得状況」に出すため、入れた試合を「依頼中」にする（2026-12-08 追加。失敗してもログのみ）
		markQueued(FetchRequestStatusBatchRepository.KIND_FINISHED, itemsByMatchId.keySet(), s3Key);
	}

	/** 自動での依頼（突合画面の取得状況の update_id） */
	private static final String FETCH_REQUEST_USER = "B012";

	/**
	 * 取得の JSON に入れた試合を fetch_request_status の「依頼中」にする（2026-12-08 追加）。
	 * 画面から依頼したときと同じ形。失敗しても JSON はもう置いてあるので、ログに出すだけ。
	 */
	private void markQueued(String kind, java.util.Collection<String> matchIds, String jsonKey) {
		final String METHOD_NAME = "markQueued";
		List<String> mids = new ArrayList<>(new java.util.LinkedHashSet<>(matchIds));
		mids.removeIf(m -> m == null || m.isBlank());
		if (mids.isEmpty()) {
			return;
		}
		try {
			int n = fetchRequestStatusBatchRepository.upsertQueued(kind, mids, jsonKey, FETCH_REQUEST_USER);
			info(METHOD_NAME, "取得状況を依頼中にしました kind=" + kind + " 件数=" + n + " json=" + jsonKey);
		} catch (Exception e) {
			this.manageLoggerComponent.debugErrorLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00099I_LOG, e, "取得状況（fetch_request_status）を依頼中にできませんでした kind=" + kind + " json=" + jsonKey);
		}
	}

	/**
	 * B016 試合詳細スクレイピングの入力 JSON（b016_game_detail_path_&lt;連番&gt;.json）を作る（2026-11 追加）
	 * @return 書いた試合数（0 なら何もしない）
	 */
	int writeGameDetailPath(String dayStart, String dayEnd, LocalDate targetDate, LocalDate fromDate) throws Exception {
		final String METHOD_NAME = "writeGameDetailPath";
		final String bucket = pathConfig.getS3BucketsDetailData();

		List<FutureEntity> games = futureMasterRepository.findFinishedGameLinks(dayStart, dayEnd);
		// 試合ID → {日付, url}（同じ試合は 1 件）
		Map<String, String> dateByMid = new LinkedHashMap<>();
		Map<String, String> urlByMid = new LinkedHashMap<>();
		int registered = 0;
		int otherDate = 0;
		int late = 0;
		for (FutureEntity g : games) {
			String url = normalizeUrl(g.getGameLink());
			String mid = extractMid(url);
			if (mid == null || mid.isEmpty() || urlByMid.containsKey(mid)) {
				continue;
			}
			LocalDate date = toJstMatchDate(g.getFutureTime());
			// 2026-12-06: 前日だけでなく fromDate〜前日（後から登録された予定の拾い直し）
			if (date == null || date.isBefore(fromDate) || date.isAfter(targetDate)) {
				otherDate++;
				continue;
			}
			if (matchDetailBatchRepository.countMatch(mid) > 0) {
				registered++;
				continue;
			}
			if (date.isBefore(targetDate)) {
				late++;
			}
			dateByMid.put(mid, date.toString());
			urlByMid.put(mid, url);
		}
		info(METHOD_NAME, "B016 対象: " + fromDate + "〜" + targetDate + " の試合=" + games.size()
				+ " / 試合詳細登録済み=" + registered + " / 期間外=" + otherDate + " / 出力=" + urlByMid.size()
				+ "（うち前日より前の拾い直し: " + late + "）");

		// 2026-11-22: 取り直し（今日の 2〜7 日前の試合で、リーグとしては提供されているのに無いデータがあるもの）
		int retry = 0;
		try {
			LocalDate from = targetDate.minusDays(RETRY_DETAIL_TO_DAYS);
			LocalDate to = targetDate.minusDays(RETRY_DETAIL_FROM_DAYS);
			for (Map<String, Object> r : matchDetailBatchRepository.findRetryDetailTargets(from, to)) {
				String mid = String.valueOf(r.get("matchId"));
				String url = normalizeUrl(r.get("matchUrl") == null ? null : String.valueOf(r.get("matchUrl")));
				if (mid == null || mid.isBlank() || url == null || urlByMid.containsKey(mid)) {
					continue;
				}
				dateByMid.put(mid, String.valueOf(r.get("matchDate")));
				urlByMid.put(mid, url);
				retry++;
			}
			info(METHOD_NAME, "B016 取り直し: 試合日 " + from + "〜" + to + " で足りないデータがある試合=" + retry);
		} catch (Exception e) {
			// 取り直しが失敗しても、前日の試合の出力は続ける
			info(METHOD_NAME, "B016 取り直しの候補を取れませんでした（前日の試合だけ出力します）: " + e);
		}
		if (urlByMid.isEmpty()) {
			return 0;
		}

		// 日付キー（昇順）→ [{url, matchKey}, ...]
		Map<String, List<Map<String, Object>>> out = new TreeMap<>();
		for (Map.Entry<String, String> e : urlByMid.entrySet()) {
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("url", e.getValue());
			row.put("matchKey", e.getKey());
			out.computeIfAbsent(dateByMid.get(e.getKey()), k -> new ArrayList<>()).add(row);
		}
		String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(out);

		// 次の連番で新しく作る（既に同じ名前があれば次の連番）。
		// Web（FinGettingService#uploadGameDetailPath）と同じロックキーで、連番を決めて書くまでを排他する。
		final int matches = urlByMid.size();
		return advisoryLock.runExclusive(B008OutputLockKeysConst.B016_GAME_DETAIL_PATH_JSON, () -> {
			int seq = s3Operator.findNextSequenceNumber(bucket, GAME_DETAIL_PATH_PREFIX, GAME_DETAIL_PATH_PATTERN);
			for (int attempt = 1; attempt <= GAME_DETAIL_PATH_RETRY; attempt++, seq++) {
				String key = GAME_DETAIL_PATH_PREFIX + seq + ".json";
				if (s3Operator.existsOnS3(bucket, key)) {
					info(METHOD_NAME, key + " が既にあるため次の連番にします（" + attempt + "/" + GAME_DETAIL_PATH_RETRY + "）");
					continue;
				}
				s3Operator.putJson(bucket, key, json);
				info(METHOD_NAME, "アップロード完了: s3://" + bucket + "/" + key + " 試合数=" + matches);
				// 突合画面の「取得状況」に出すため、入れた試合を「依頼中」にする（2026-12-08 追加）
				markQueued(FetchRequestStatusBatchRepository.KIND_DETAIL, urlByMid.keySet(), key);
				return matches;
			}
			throw new IllegalStateException("B016 の入力 JSON の連番を決められませんでした（" + GAME_DETAIL_PATH_RETRY
					+ " 回続けて同じ名前のファイルがありました）");
		});
	}

	/** 相対パス（/match/...）ならサイトを付ける。前後の空白は除く。空なら null */
	static String normalizeUrl(String link) {
		if (link == null || link.isBlank()) {
			return null;
		}
		String u = link.trim();
		if (u.startsWith("//")) {
			return "https:" + u;
		}
		if (u.startsWith("/")) {
			return SITE + u;
		}
		return u;
	}

	/**
	 * 前日〜今日の delay_postpone で、最後の状態が 中断・中止・延期 の試合があれば、
	 * 未来データのバケットに trigger/future_rescrape_＜今日＞.json を置く（2026-12-08 追加）。
	 * <p>起動 Lambda（ecs-precheck-runner-batch の BM_JOB=B005R。毎日 0:40）が今日の日付のファイルを見つけたら、
	 * 未来データのスクレイピング（future-batch・RUN_MODE=WEEK）を起動する。取り込み（B005）では、
	 * 途中で止まった試合の続きが別の日に組まれていれば新しい予定として登録する（FutureDBService）。</p>
	 * <ul>
	 *   <li>ファイル名に日付が入るので、同じ日に何度置いても起動は 1 日 1 回（Lambda も 1 日 1 回）。</li>
	 *   <li>{@value #FUTURE_RESCRAPE_KEEP_DAYS} 日より前の依頼ファイルは消す。</li>
	 * </ul>
	 */
	private void requestFutureRescrape() throws Exception {
		final String METHOD_NAME = "requestFutureRescrape";
		LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Tokyo"));
		Map<String, dev.batch.bm_b008.PostponedMatchReader.PostponedMatch> statuses =
				this.postponedMatchReader.loadLatestStatuses(today);
		List<Map<String, Object>> matches = new ArrayList<>();
		for (dev.batch.bm_b008.PostponedMatchReader.PostponedMatch m : statuses.values()) {
			if (m == null || m.status == null || !RESCRAPE_STATUSES.contains(m.status.trim())) {
				continue;
			}
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("status", m.status);
			row.put("mid", m.mid);
			row.put("home", m.home);
			row.put("away", m.away);
			row.put("start", m.start);
			row.put("detected_at", m.detectedAt);
			matches.add(row);
		}
		final String bucket = pathConfig.getS3BucketsFuture();
		cleanupOldRescrapeTriggers(bucket, FUTURE_RESCRAPE_PREFIX, today);
		final String noEcsBucket = pathConfig.getS3NoEcs();
		cleanupOldRescrapeTriggers(noEcsBucket, SLOT_REFRESH_PREFIX, today);
		if (matches.isEmpty()) {
			info(METHOD_NAME, "途中で止まった試合は無いため、未来データ・ECS 稼働時間の取り直しは依頼しません");
			return;
		}
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("date", today.toString());
		body.put("reason", "途中で止まった試合（中断・中止・延期）の続きの日程を取り込むため");
		body.put("run_mode", "WEEK");
		body.put("matches", matches);
		String key = FUTURE_RESCRAPE_PREFIX + today + ".json";
		s3Operator.putJson(bucket, key, objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(body));
		info(METHOD_NAME, "未来データの取り直しを依頼しました: s3://" + bucket + "/" + key + " 試合数=" + matches.size());

		// 2026-12-09: ECS 稼働時間（今日・明日の ecs_slots）も作り直す。前日の夕方に作った今日の分には、
		//   その後に中断した試合の続き（今日・明日の再開）が入っていないことがあるため（12/6 中断 → 12/9 再開の山口 vs 熊本）。
		//   失敗しても未来データの取り直しの依頼はそのまま。
		Map<String, Object> slot = new LinkedHashMap<>();
		slot.put("date", today.toString());
		slot.put("reason", "途中で止まった試合（中断・中止・延期）があったため、今日・明日の ECS 稼働時間を作り直す");
		slot.put("matches", matches);
		String slotKey = SLOT_REFRESH_PREFIX + today + ".json";
		try {
			s3Operator.putJson(noEcsBucket, slotKey, objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(slot));
			info(METHOD_NAME, "ECS 稼働時間の作り直しを依頼しました: s3://" + noEcsBucket + "/" + slotKey);
		} catch (RuntimeException e) {
			info(METHOD_NAME, "ECS 稼働時間の作り直しの依頼に失敗（続けます）: " + e.getMessage());
		}
	}

	/** {@value #FUTURE_RESCRAPE_KEEP_DAYS} 日より前の依頼ファイル（prefix ＋ 日付.json）を消す（失敗してもログのみ） */
	private void cleanupOldRescrapeTriggers(String bucket, String prefix, LocalDate today) {
		final String METHOD_NAME = "cleanupOldRescrapeTriggers";
		try {
			List<String> old = new ArrayList<>();
			for (String key : s3Operator.listKeys(bucket, prefix)) {
				String d = key.substring(prefix.length()).replace(".json", "");
				try {
					if (LocalDate.parse(d).isBefore(today.minusDays(FUTURE_RESCRAPE_KEEP_DAYS))) {
						old.add(key);
					}
				} catch (RuntimeException ignore) {
					// 日付でない名前は触らない
				}
			}
			if (!old.isEmpty()) {
				s3Operator.deleteObjects(bucket, old);
				info(METHOD_NAME, "古い取り直しの依頼ファイルを削除: " + old.size() + "件");
			}
		} catch (RuntimeException e) {
			info(METHOD_NAME, "古い取り直しの依頼ファイルの削除に失敗（続けます）: " + e.getMessage());
		}
	}

	private void info(String method, String message) {
		this.manageLoggerComponent.debugInfoLog(PROJECT_NAME, CLASS_NAME, method, MessageCdConst.MCD00099I_LOG, message);
	}

	/**
	 * S3 上の fin/b008_fin_getting_data_*.json を全て読み、"matchKey" の集合を返す。
	 */
	private Set<String> loadExistingMatchKeys(String bucket) {
		final String METHOD_NAME = "loadExistingMatchKeys";
		Set<String> existingMatchKeys = new HashSet<>();
		List<String> existingKeys;
		try {
			existingKeys = s3Operator.listKeys(bucket, S3_PREFIX + FILE_PREFIX).stream()
					.filter(key -> FILE_PATTERN.matcher(key).matches())
					.collect(Collectors.toList());
		} catch (Exception e) {
			info(METHOD_NAME, "既存jsonファイル一覧の取得に失敗したため既存matchKeyチェックをスキップします: " + e.getMessage());
			return existingMatchKeys;
		}
		for (String key : existingKeys) {
			try {
				String content = s3Operator.downloadTextUtf8(bucket, key);
				if (content == null || content.isBlank()) {
					continue;
				}
				Map<String, List<Map<String, Object>>> existingMap = objectMapper.readValue(content,
						new TypeReference<LinkedHashMap<String, List<Map<String, Object>>>>() {
						});
				for (List<Map<String, Object>> rows : existingMap.values()) {
					if (rows == null) {
						continue;
					}
					for (Map<String, Object> row : rows) {
						Object matchKey = row.get("matchKey");
						if (matchKey != null) {
							existingMatchKeys.add(String.valueOf(matchKey).trim());
						}
					}
				}
			} catch (Exception e) {
				info(METHOD_NAME, "既存jsonファイルの読み取りに失敗しました key=" + key + " error=" + e.getMessage());
			}
		}
		return existingMatchKeys;
	}

	/**
	 * Item の集まりを、日付キー（昇順）→ [{matchKey, matchUrl?}, ...] の Map にする。
	 */
	private Map<String, List<Map<String, Object>>> toOutputMap(Collection<FinGettingDTO.Item> items) {
		Map<String, List<Map<String, Object>>> out = new TreeMap<>();
		int i = 0;
		for (FinGettingDTO.Item it : items) {
			if (it.getMatchDate() == null) {
				throw new IllegalArgumentException("matchDate がありません: index=" + i);
			}
			if (it.getMatchId() == null || it.getMatchId().isBlank()) {
				throw new IllegalArgumentException("matchId がありません: index=" + i);
			}
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("matchKey", it.getMatchId().trim());
			if (it.getMatchUrl() != null && !it.getMatchUrl().isBlank()) {
				row.put("matchUrl", it.getMatchUrl().trim());
			}
			out.computeIfAbsent(it.getMatchDate().toString(), k -> new ArrayList<>()).add(row);
			i++;
		}
		return out;
	}

	/** 日本時間の日付の 0:00 を UTC の ISO 文字列にする（例: 2026-11-27 → 2026-11-26T15:00:00Z） */
	static String startOfDayUtcIso(LocalDate date) {
		return DateOffsetDecisionUtil.toStartOfDayJstOffsetDateTime(date.toString())
				.withOffsetSameInstant(ZoneOffset.UTC)
				.format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME);
	}

	/** URL の mid=（無ければ null） */
	static String extractMid(String url) {
		if (url == null) {
			return null;
		}
		Matcher m = MID_PATTERN.matcher(url);
		return m.find() ? m.group(1).trim() : null;
	}

	/**
	 * 日時文字列 → 日本時間の日付。
	 * <ul>
	 *   <li>オフセット無し（static_data.record_time の timestamp）: すでに日本時間なのでそのままの日付</li>
	 *   <li>Z / +09:00 などのオフセット付き: 日本時間に直した日付</li>
	 * </ul>
	 */
	static LocalDate toJstMatchDate(String time) {
		if (time == null || time.isBlank()) {
			return null;
		}
		Matcher m = RECORD_TIME_PATTERN.matcher(time.trim());
		if (!m.matches()) {
			return null;
		}
		LocalDateTime ldt = LocalDateTime.parse(m.group(1) + "T" + m.group(2));
		String offsetPart = m.group(3);
		if (offsetPart == null || offsetPart.isEmpty()) {
			return ldt.toLocalDate();
		}
		ZoneOffset offset = "Z".equals(offsetPart)
				? ZoneOffset.UTC
				: ZoneOffset.of(offsetPart.length() == 3 ? offsetPart + ":00" : offsetPart);
		OffsetDateTime odtJst = DateOffsetDecisionUtil.toOffsetDateTimeJst(ldt.atOffset(offset));
		return odtJst.toLocalDate();
	}
}
