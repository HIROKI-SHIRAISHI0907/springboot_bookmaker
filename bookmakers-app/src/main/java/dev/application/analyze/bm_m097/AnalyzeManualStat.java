package dev.application.analyze.bm_m097;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import dev.application.analyze.common.service.MatchSeasonResolver;
import dev.application.domain.repository.bm.AnalyzeManualRepository;
import dev.application.domain.repository.bm.BookDataRepository;
import dev.application.domain.repository.bm.CsvDetailManageRepository;
import dev.application.domain.repository.master.CountryLeagueSeasonMasterRepository;
import dev.application.main.service.CoreStat;
import dev.common.constant.BookMakersCommonConst;
import dev.common.constant.MessageCdConst;
import dev.common.entity.BookDataEntity;
import dev.common.entity.DataEntity;
import dev.common.exception.wrap.RootCauseWrapper;
import dev.common.getinfo.GetStatInfo;
import dev.common.logger.ManageLoggerComponent;
import dev.common.util.ExecuteMainUtil;

/**
 * BM_M097統計分析ロジック（手動データ統計適用ロジック）
 * @author shiraishitoshio
 *
 */
@Component
public class AnalyzeManualStat {

	/** プロジェクト名 */
	private static final String PROJECT_NAME = AnalyzeManualStat.class.getProtectionDomain()
			.getCodeSource().getLocation().getPath();

	/** クラス名 */
	private static final String CLASS_NAME = AnalyzeManualStat.class.getName();

	/** 実行モード */
	private static final String EXEC_MODE = "BM_M097_ANALYZE_MANUAL";

	/** BM_STAT_NUMBER */
	private static final String BM_NUMBER = "BM_M097";

	/** 1回のIN句件数（DB負荷対策） */
	private static final int MATCH_ID_BATCH_SIZE = 500;

	@Autowired
	private BookDataRepository bookDataRepository;

	@Autowired
	private CsvDetailManageRepository csvDetailManageRepository;

	@Autowired
	private AnalyzeManualRepository analyzeManualDataRepository;

	@Autowired
	private CountryLeagueSeasonMasterRepository countryLeagueSeasonMasterRepository;

	@Autowired
	private CoreStat coreStat;

	/** 2026-12-15: B018 を同時に 2 つ動かさないためのロック */
	@Autowired
	private dev.application.analyze.common.lock.StatImportLock statImportLock;

	/** csv_detail_manage のシーズンを試合日で決める（B011・CoreStat と同じ。2026-11-25） */
	@Autowired
	private MatchSeasonResolver matchSeasonResolver;

	@Autowired
	private GetStatInfo getStatInfo;

	/** ログ管理ラッパー */
	@Autowired
	private RootCauseWrapper rootCauseWrapper;

	/** ログ管理クラス */
	@Autowired
	private ManageLoggerComponent manageLoggerComponent;

	/** 2026-12-09: 1 試合ずつ取り込み、失敗した試合は未反映データ参照に記録して次へ進む */
	@Autowired
	private dev.application.analyze.common.error.AnalyzeErrorRecorder analyzeErrorRecorder;

	/**
	 * 登録ロジック
	 * <p>2026-12-09 修正: メソッド全体のトランザクションをやめ、1 試合ずつ「統計 → analyze_manual_data 登録」まで終わらせる。
	 * 以前は 1 試合でも例外（例: BM_M031 キー項目が空）になると全体がロールバックされ、
	 * csv_detail_manage・analyze_manual_data に何も残らない一方で、各 Stat の保存（別トランザクション）は残っていた。
	 * そのため毎日同じ試合を取り込み直し、加算型の BM_M003（team_monthly_score_summary）が二重・三重になり、
	 * 例外の試合より後ろの試合（J3 の序盤など）はいつまでも取り込まれなかった。</p>
	 * <p>2026-12-15: 別の実行（4:00 の続き・BM_JOB=B018 の手動）と同時に動かないよう、実行全体でロックを取る。
	 * 取れなければ何もせず 0 を返す（未反映の試合は過去分も含めて全部対象なので、次の実行で拾われる）。</p>
	 * @return
	 */
	public int manualStat() {
		try (dev.application.analyze.common.lock.StatImportLock.Handle lock =
				this.statImportLock.tryLock(dev.application.analyze.common.lock.StatImportLock.NS_B018, "B018")) {
			if (lock == null) {
				this.manageLoggerComponent.debugWarnLog(
						PROJECT_NAME, CLASS_NAME, "manualStat",
						MessageCdConst.MCD00004I_OTHER_EXECUTION_GREEN_FIN,
						"別の B018 が実行中のため、今回は動かしません（次の実行で拾います）");
				return 0;
			}
			return manualStatLocked();
		} catch (java.sql.SQLException e) {
			// ロックを取れない（DB に届かない）ときは今までどおり動かす
			this.manageLoggerComponent.debugWarnLog(
					PROJECT_NAME, CLASS_NAME, "manualStat",
					MessageCdConst.MCD00004I_OTHER_EXECUTION_GREEN_FIN,
					"ロックを取れないためそのまま動かします: " + e);
			return manualStatLocked();
		}
	}

	/** {@link #manualStat()} の本体（ロックを取った後） */
	private int manualStatLocked() {
		final String METHOD_NAME = "manualStat";

		this.manageLoggerComponent.init(EXEC_MODE, null);
		this.manageLoggerComponent.debugStartInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME);

		// 1) 終了済の行（B011 が CSV にできない試合＝前半・ハーフタイム・後半・終了済が揃っていない試合。2026-11-25 変更）
		List<DataEntity> finList = bookDataRepository.getFinData();
		if (finList == null || finList.isEmpty()) {
			this.manageLoggerComponent.debugWarnLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00004I_OTHER_EXECUTION_GREEN_FIN,
					"finList not found");
			return 0;
		}

		// 2) 終了済み or PENALTY含み 一致するものだけ対象
		List<DataEntity> finishedList = finList.stream()
				.filter(this::isFinishedTarget)
				.collect(Collectors.toList());

		this.manageLoggerComponent.debugInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME, null,
						"finList=" + finList.size()
						+ ", finishedList=" + finishedList.size());

		if (finishedList.isEmpty()) {
			this.manageLoggerComponent.debugWarnLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00004I_OTHER_EXECUTION_GREEN_FIN,
					"finishedList not found");
			return 0;
		}

		// 3) 同一 match_id の重複を正規化
		List<DataEntity> normalizedFinishedList = normalizeFinishedData(finishedList);

		this.manageLoggerComponent.debugInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME, null,
				"manual target normalize: before=" + finishedList.size()
						+ ", after=" + normalizedFinishedList.size());

		if (normalizedFinishedList.isEmpty()) {
			this.manageLoggerComponent.debugWarnLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00004I_OTHER_EXECUTION_GREEN_FIN,
					"normalizedFinishedList not found");
			return 0;
		}

		// 4) matchId をユニーク抽出
		List<String> matchIds = normalizedFinishedList.stream()
				.map(DataEntity::getMatchId)
				.map(this::nvl)
				.filter(s -> !s.isEmpty())
				.distinct()
				.collect(Collectors.toList());

		// 5) analyze_manual_data に既にあるものを一括取得
		//    match_id がある場合は match_id を優先して重複判定する
		Set<String> analyzedKeySet = new HashSet<>();

		for (int i = 0; i < matchIds.size(); i += MATCH_ID_BATCH_SIZE) {
			int end = Math.min(i + MATCH_ID_BATCH_SIZE, matchIds.size());
			List<String> batch = matchIds.subList(i, end);

			List<AnalyzeManualEntity> existingList = analyzeManualDataRepository.selectByMatchIds(batch);
			if (existingList == null || existingList.isEmpty()) {
				continue;
			}

			for (AnalyzeManualEntity existing : existingList) {
				analyzedKeySet.add(buildAnalyzeKey(
						existing.getGameCategory(),
						existing.getTimes(),
						existing.getHomeTeamName(),
						existing.getAwayTeamName(),
						existing.getMatchId()));
			}
		}

		// 6) 未反映データだけを抽出
		List<DataEntity> targetList = normalizedFinishedList.stream()
				.filter(e -> !analyzedKeySet.contains(buildAnalyzeKey(
						e.getDataCategory(),
						e.getTimes(),
						e.getHomeTeamName(),
						e.getAwayTeamName(),
						e.getMatchId())))
				.collect(Collectors.toList());

		if (targetList.isEmpty()) {
			this.manageLoggerComponent.debugWarnLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00004I_OTHER_EXECUTION_GREEN_FIN,
					"targetList not found");
			return 0;
		}

		// 7) csv_detail_manage に同じ試合の行が無いこと（B011 の CSV がある・反映済みなら除く）
		List<DataEntity> analyzeTargetList = filterAnalyzeTargets(targetList);

		if (analyzeTargetList.isEmpty()) {
			this.manageLoggerComponent.debugWarnLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00004I_OTHER_EXECUTION_GREEN_FIN,
					"analyzeTargetList not found");
			return 0;
		}

		// 8) CoreStat に渡すMapを作成して実行
		List<BookDataEntity> bookDataList = analyzeTargetList.stream()
				.map(this::toBookDataEntity)
				.collect(Collectors.toList());

		Map<String, Map<String, List<BookDataEntity>>> entities =
				getStatInfo.buildStatMapFromEntities(bookDataList);

		// 試合（カテゴリ|ホーム|アウェー）→ その試合の終了済の行（analyze_manual_data に登録する）
		Map<String, List<DataEntity>> targetsByMatch = new LinkedHashMap<>();
		for (DataEntity e : analyzeTargetList) {
			targetsByMatch.computeIfAbsent(matchKeyOf(e.getDataCategory(), e.getHomeTeamName(), e.getAwayTeamName()),
					k -> new ArrayList<>()).add(e);
		}

		int processedCount = 0;
		int okMatches = 0;
		int failedMatches = 0;
		for (Map.Entry<String, Map<String, List<BookDataEntity>>> outerEntry : entities.entrySet()) {
			String outerKey = outerEntry.getKey();
			Map<String, List<BookDataEntity>> innerMap = outerEntry.getValue();

			if (innerMap == null || innerMap.isEmpty()) {
				continue;
			}

			for (Map.Entry<String, List<BookDataEntity>> innerEntry : innerMap.entrySet()) {
				String innerKey = innerEntry.getKey();
				List<BookDataEntity> singleBookDataList = innerEntry.getValue();

				if (singleBookDataList == null || singleBookDataList.isEmpty()) {
					continue;
				}
				BookDataEntity first = singleBookDataList.get(0);
				List<DataEntity> matchRows = targetsByMatch.getOrDefault(
						matchKeyOf(first.getGameTeamCategory(), first.getHomeTeamName(), first.getAwayTeamName()),
						new ArrayList<>());

				Map<String, List<BookDataEntity>> singleInnerMap = new LinkedHashMap<>();
				singleInnerMap.put(innerKey, singleBookDataList);

				Map<String, Map<String, List<BookDataEntity>>> singleEntityMap = new LinkedHashMap<>();
				singleEntityMap.put(outerKey, singleInnerMap);

				boolean register = true;
				try {
					int currentProcessedCount = coreStat.execute(singleEntityMap, true);
					processedCount += currentProcessedCount;
					okMatches++;
					// 2026-12-09: 何も反映しなかった（シーズンが引けない・すでに反映済み）試合は登録しない（次回もう一度見る）
					register = currentProcessedCount > 0;
					this.manageLoggerComponent.debugInfoLog(
							PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
							"CoreStat SUCCESS : currentProcessedCount=" + currentProcessedCount
									+ ", totalProcessedCount=" + processedCount
									+ ", outerKey=" + outerKey
									+ ", innerKey=" + innerKey);
				} catch (Exception e1) {
					// 2026-12-09: この試合だけ失敗にして次の試合へ進む（全体は止めない）。
					//   途中の Stat までは保存されている可能性があるため、取り直しで加算型の統計が二重にならないよう、
					//   この試合も analyze_manual_data に登録して次回の対象から外す（未反映データ参照で確認できる）。
					failedMatches++;
					this.manageLoggerComponent.debugErrorLog(
							PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e1,
							"coreStat error（この試合は飛ばして次へ） outerKey=" + outerKey + ", innerKey=" + innerKey);
					try {
						this.analyzeErrorRecorder.record(BM_NUMBER, dev.common.error.AnalyzeErrorType.UNEXPECTED,
								"終了済データだけの試合を統計に入れられませんでした（一部の統計だけ入っている可能性があります）: "
										+ e1.getMessage(),
								dev.common.error.AnalyzeErrorInfo.match(nvl(first.getGameTeamCategory()),
										nvl(first.getHomeTeamName()), nvl(first.getAwayTeamName())),
								null, e1);
					} catch (RuntimeException ignore) {
						// 記録に失敗しても続ける
					}
				}
				// 9) この試合を analyze_manual_data に登録（反映した・失敗した試合。失敗の扱いは上の説明のとおり）
				if (register) {
					registerManualData(matchRows);
				}
			}
		}

		this.manageLoggerComponent.debugInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
				"CoreStat FINISH : totalProcessedCount=" + processedCount
						+ ", 成功した試合=" + okMatches + ", 失敗した試合=" + failedMatches);

		this.manageLoggerComponent.debugEndInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME);
		this.manageLoggerComponent.clear();

		return 0;
	}

	/**
	 * 分析対象の最終抽出（2026-11-25 見直し）。
	 * <ul>
	 *   <li>以前: static_data にその試合の行が終了済の 1 件だけのとき。開催中データが途中まで入った試合は、
	 *       B011（4 つ揃った試合だけ CSV）でも B018 でも反映されなかった。</li>
	 *   <li>今: 前半・ハーフタイム・後半・終了済が揃っていない試合（{@link BookDataRepository#getFinData} で絞り込み済み）は、
	 *       終了済の行だけで反映する（ハーフタイム・前半・後半はその時に試合を取っていないと取れないため）。</li>
	 *   <li>csv_detail_manage に同じ試合の行がある（B011 の CSV が取り込み待ち '0'・反映済み '1'）ものは除く。</li>
	 * </ul>
	 *
	 * @param validTargetList 終了済の行（試合ごとに 1 行）
	 * @return 反映する行
	 */
	private List<DataEntity> filterAnalyzeTargets(List<DataEntity> validTargetList) {
		Map<String, String> seasonCache = new LinkedHashMap<>();
		Map<String, Boolean> csvExistsCache = new LinkedHashMap<>();

		List<DataEntity> analyzeTargetList = new ArrayList<>();

		for (DataEntity dataEntity : validTargetList) {
			String dataCategory = nvl(dataEntity.getDataCategory());
			// シーズンは試合日で決める（2026-11-25。以前はマスタの今のシーズン）
			String season = seasonCache.computeIfAbsent(
					dataCategory + "||" + nvl(dataEntity.getMatchId()),
					k -> this.matchSeasonResolver.resolve(dataCategory, dataEntity.getMatchId(),
							dataEntity.getHomeTeamName(), dataEntity.getAwayTeamName()));

			if (season.isEmpty()) {
				continue;
			}

			String csvKey = buildCsvDetailKey(
					dataEntity.getDataCategory(),
					season,
					dataEntity.getHomeTeamName(),
					dataEntity.getAwayTeamName());

			// 2026-12-09: CSV の行があっても、反映されないまま試合から FALLBACK_DAYS 日たったら終了済の行だけで補う
			//   （B011 で CSV を作れなかった・B006 で取り込めない試合）。反映済み（'1'）・中断再開（'04'）は除く。
			//   補ったら csv_detail_manage を反映済み（'1'・source_type '02'）にするので、後で B006 が CSV を取り込んで二重になることはない。
			boolean target = csvExistsCache.computeIfAbsent(csvKey, k -> isManualTarget(dataEntity, season));

			if (target) {
				analyzeTargetList.add(dataEntity);
			}
		}

		return analyzeTargetList;
	}

	/** CSV があっても反映されないまま、試合から何日たったら終了済の行だけで補うか（2026-12-09 追加） */
	static final int FALLBACK_DAYS = 3;

	/**
	 * B018 で反映するか（2026-12-09 追加）。
	 * <ul>
	 *   <li>csv_detail_manage に行が無い → 反映する（今まで通り）</li>
	 *   <li>反映済み（check_fin_flg = '1'）・中断再開（source_type = '04'）の行がある → 反映しない</li>
	 *   <li>取り込み待ち（'0'）の行がある → 試合から {@link #FALLBACK_DAYS} 日たっていれば反映する（それまでは B006 に任せる）</li>
	 * </ul>
	 */
	private boolean isManualTarget(DataEntity e, String season) {
		final String METHOD_NAME = "isManualTarget";
		List<Map<String, Object>> rows = this.csvDetailManageRepository.findFallbackGuard(
				e.getDataCategory(), season, e.getHomeTeamName(), e.getAwayTeamName());
		if (rows == null || rows.isEmpty()) {
			return true;
		}
		for (Map<String, Object> r : rows) {
			String fin = r.get("checkFinFlg") == null ? "" : String.valueOf(r.get("checkFinFlg")).trim();
			String src = r.get("sourceType") == null ? "" : String.valueOf(r.get("sourceType")).trim();
			if ("1".equals(fin) || "04".equals(src)) {
				return false;
			}
		}
		java.time.LocalDate matchDate = parseMatchDate(e.getRecordTime());
		boolean old = matchDate != null
				&& matchDate.isBefore(java.time.LocalDate.now(java.time.ZoneId.of("Asia/Tokyo")).minusDays(FALLBACK_DAYS));
		if (old) {
			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
					"統計 CSV が " + FALLBACK_DAYS + " 日たっても反映されないため、終了済の行だけで補います: "
							+ e.getDataCategory() + " " + e.getHomeTeamName() + "-" + e.getAwayTeamName()
							+ " (試合日 " + matchDate + ")");
		}
		return old;
	}

	/** 記録時刻の日付（"yyyy-MM-dd..." / "yyyy/MM/dd..."。読めなければ null） */
	private static java.time.LocalDate parseMatchDate(String recordTime) {
		if (recordTime == null || recordTime.length() < 10) {
			return null;
		}
		try {
			return java.time.LocalDate.parse(recordTime.substring(0, 10).replace('/', '-'));
		} catch (RuntimeException ex) {
			return null;
		}
	}

	/**
	 * シーズン取得
	 * @param dataCategory
	 * @return
	 */
	private String resolveSeasonSafely(String dataCategory) {
		final String METHOD_NAME = "resolveSeasonSafely";

		String country = "";
		String league = "";

		try {
			List<String> dataList = ExecuteMainUtil.getCountryLeagueByRegex(dataCategory);
			if (dataList != null && dataList.size() >= 2) {
				country = safe(dataList.get(0)).trim();
				league = safe(dataList.get(1)).trim();
			}
		} catch (Exception e) {
			this.manageLoggerComponent.debugWarnLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00099I_LOG,
					"dataCategory から country/league 抽出失敗. dataCategory=" + dataCategory);
		}

		try {
			List<String> season = countryLeagueSeasonMasterRepository.findSeasonYear(country, league);
			return safe(season.get(0)).trim();
		} catch (Exception e) {
			this.manageLoggerComponent.debugWarnLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00099I_LOG,
					"season取得失敗. country=" + country + ", league=" + league);
			return "";
		}
	}

	/**
	 * 同一 match_id の重複を正規化する。
	 *
	 * 優先順位:
	 * 1. data_category に「ラウンド」を含む方
	 * 2. update_time が新しい方
	 * 3. seq が大きい方
	 */
	private List<DataEntity> normalizeFinishedData(List<DataEntity> source) {
		if (source == null || source.isEmpty()) {
			return new ArrayList<>();
		}

		Map<String, DataEntity> normalizedMap = source.stream()
				.filter(e -> e != null)
				.collect(Collectors.toMap(
						this::buildNormalizeKey,
						e -> e,
						this::preferDataEntity,
						LinkedHashMap::new));

		return new ArrayList<>(normalizedMap.values());
	}

	/**
	 * 正規化用キー
	 * match_id がある場合は match_id を最優先。
	 * match_id が無い場合は誤統合を避けるため従来寄りのキーにする。
	 */
	private String buildNormalizeKey(DataEntity e) {
		String matchId = nvl(e.getMatchId());
		if (!matchId.isEmpty()) {
			return "MID||" + matchId;
		}
		return String.join("||",
				nvl(e.getDataCategory()),
				nvl(e.getTimes()),
				nvl(e.getHomeTeamName()),
				nvl(e.getAwayTeamName()));
	}

	/**
	 * analyze_manual_data 既存判定用キー。
	 * match_id がある場合はカテゴリ違いでも同一試合として扱う。
	 */
	private String buildAnalyzeKey(String gameCategory, String times,
			String homeTeamName, String awayTeamName, String matchId) {
		String normalizedMatchId = nvl(matchId);
		if (!normalizedMatchId.isEmpty()) {
			return "MID||" + normalizedMatchId;
		}
		return String.join("||",
				nvl(gameCategory),
				nvl(times),
				nvl(homeTeamName),
				nvl(awayTeamName),
				normalizedMatchId);
	}

	/**
	 * DataEntity の優先順位比較
	 */
	private DataEntity preferDataEntity(DataEntity a, DataEntity b) {
		if (a == null) {
			return b;
		}
		if (b == null) {
			return a;
		}

		// 1. data_category に「ラウンド」を含む方を優先
		boolean aHasRound = containsRound(a.getDataCategory());
		boolean bHasRound = containsRound(b.getDataCategory());
		if (aHasRound && !bHasRound) {
			return a;
		}
		if (!aHasRound && bHasRound) {
			return b;
		}

		// 2. update_time が新しい方
		long aUpdate = parseUpdateTimeToEpochMillis(a.getUpdateTime());
		long bUpdate = parseUpdateTimeToEpochMillis(b.getUpdateTime());
		if (aUpdate > bUpdate) {
			return a;
		}
		if (aUpdate < bUpdate) {
			return b;
		}

		return a;
	}

	private boolean containsRound(String value) {
		return nvl(value).contains("ラウンド");
	}

	private long parseUpdateTimeToEpochMillis(String updateTime) {
		String value = nvl(updateTime);
		if (value.isEmpty()) {
			return Long.MIN_VALUE;
		}

		List<DateTimeFormatter> formatters = List.of(
				DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ssX"),
				DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ssXXX"));

		for (DateTimeFormatter formatter : formatters) {
			try {
				return OffsetDateTime.parse(value, formatter).toInstant().toEpochMilli();
			} catch (Exception ignore) {
				// 次の formatter を試す
			}
		}

		return Long.MIN_VALUE;
	}

	/** 試合のキー（カテゴリ|ホーム|アウェー。前後の空白を除く。2026-12-09 追加） */
	private String matchKeyOf(String category, String home, String away) {
		return nvl(category).trim() + "|" + nvl(home).trim() + "|" + nvl(away).trim();
	}

	/**
	 * 1 試合分の終了済の行を analyze_manual_data に登録する（2026-12-09 追加。以前は全試合の最後にまとめて登録していた）。
	 */
	private void registerManualData(List<DataEntity> rows) {
		final String METHOD_NAME = "registerManualData";
		for (DataEntity entity : rows) {
			AnalyzeManualEntity manualEntity = new AnalyzeManualEntity();
			manualEntity.setGameCategory(nvl(entity.getDataCategory()));
			manualEntity.setTimes(nvl(entity.getTimes()));
			manualEntity.setHomeTeamName(nvl(entity.getHomeTeamName()));
			manualEntity.setAwayTeamName(nvl(entity.getAwayTeamName()));
			manualEntity.setMatchId(nvl(entity.getMatchId()));
			try {
				int result = analyzeManualDataRepository.insertAnalyzeManualData(manualEntity);
				this.manageLoggerComponent.debugInfoLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00005I_INSERT_SUCCESS,
						BM_NUMBER + " analyze_manual_data登録件数: " + result + "件 ("
								+ entity.getDataCategory() + ": "
								+ entity.getHomeTeamName() + "-"
								+ entity.getAwayTeamName() + ")");
			} catch (RuntimeException e) {
				this.manageLoggerComponent.debugErrorLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00007E_INSERT_FAILED, e,
						BM_NUMBER + " analyze_manual_data の登録に失敗（次の試合へ進む）: "
								+ entity.getDataCategory() + ": " + entity.getHomeTeamName() + "-" + entity.getAwayTeamName());
			}
		}
	}

	/**
	 * DataEntity -> BookDataEntity 変換
	 */
	private BookDataEntity toBookDataEntity(DataEntity src) {
		BookDataEntity dest = new BookDataEntity();

		dest.setSeq(src.getSeqKey() == null ? "" : src.getSeqKey());
		dest.setConditionResultDataSeqId(nvl(src.getConditionResultDataSeqId()));
		dest.setHomeRank(nvl(src.getHomeRank()));
		dest.setGameTeamCategory(nvl(src.getDataCategory()));
		dest.setTime(nvl(src.getTimes()));
		dest.setHomeTeamName(nvl(src.getHomeTeamName()));
		dest.setHomeScore(nvl(src.getHomeScore()));
		dest.setAwayRank(nvl(src.getAwayRank()));
		dest.setAwayTeamName(nvl(src.getAwayTeamName()));
		dest.setAwayScore(nvl(src.getAwayScore()));

		dest.setHomeExp(nvl(src.getHomeExp()));
		dest.setAwayExp(nvl(src.getAwayExp()));
		dest.setHomeInGoalExp(nvl(src.getHomeInGoalExp()));
		dest.setAwayInGoalExp(nvl(src.getAwayInGoalExp()));

		dest.setHomeBallPossesion(nvl(src.getHomeDonation()));
		dest.setAwayBallPossesion(nvl(src.getAwayDonation()));

		dest.setHomeShootAll(nvl(src.getHomeShootAll()));
		dest.setAwayShootAll(nvl(src.getAwayShootAll()));
		dest.setHomeShootIn(nvl(src.getHomeShootIn()));
		dest.setAwayShootIn(nvl(src.getAwayShootIn()));
		dest.setHomeShootOut(nvl(src.getHomeShootOut()));
		dest.setAwayShootOut(nvl(src.getAwayShootOut()));

		dest.setHomeShootBlocked(nvl(src.getHomeBlockShoot()));
		dest.setAwayShootBlocked(nvl(src.getAwayBlockShoot()));

		dest.setHomeBigChance(nvl(src.getHomeBigChance()));
		dest.setAwayBigChance(nvl(src.getAwayBigChance()));

		dest.setHomeCornerKick(nvl(src.getHomeCorner()));
		dest.setAwayCornerKick(nvl(src.getAwayCorner()));

		dest.setHomeBoxShootIn(nvl(src.getHomeBoxShootIn()));
		dest.setAwayBoxShootIn(nvl(src.getAwayBoxShootIn()));
		dest.setHomeBoxShootOut(nvl(src.getHomeBoxShootOut()));
		dest.setAwayBoxShootOut(nvl(src.getAwayBoxShootOut()));

		dest.setHomeGoalPost(nvl(src.getHomeGoalPost()));
		dest.setAwayGoalPost(nvl(src.getAwayGoalPost()));
		dest.setHomeGoalHead(nvl(src.getHomeGoalHead()));
		dest.setAwayGoalHead(nvl(src.getAwayGoalHead()));

		dest.setHomeKeeperSave(nvl(src.getHomeKeeperSave()));
		dest.setAwayKeeperSave(nvl(src.getAwayKeeperSave()));

		dest.setHomeFreeKick(nvl(src.getHomeFreeKick()));
		dest.setAwayFreeKick(nvl(src.getAwayFreeKick()));

		dest.setHomeOffSide(nvl(src.getHomeOffside()));
		dest.setAwayOffSide(nvl(src.getAwayOffside()));

		dest.setHomeFoul(nvl(src.getHomeFoul()));
		dest.setAwayFoul(nvl(src.getAwayFoul()));

		dest.setHomeYellowCard(nvl(src.getHomeYellowCard()));
		dest.setAwayYellowCard(nvl(src.getAwayYellowCard()));

		dest.setHomeRedCard(nvl(src.getHomeRedCard()));
		dest.setAwayRedCard(nvl(src.getAwayRedCard()));

		dest.setHomeSlowIn(nvl(src.getHomeSlowIn()));
		dest.setAwaySlowIn(nvl(src.getAwaySlowIn()));

		dest.setHomeBoxTouch(nvl(src.getHomeBoxTouch()));
		dest.setAwayBoxTouch(nvl(src.getAwayBoxTouch()));

		dest.setHomePassCount(nvl(src.getHomePassCount()));
		dest.setAwayPassCount(nvl(src.getAwayPassCount()));

		dest.setHomeLongPassCount(nvl(src.getHomeLongPassCount()));
		dest.setAwayLongPassCount(nvl(src.getAwayLongPassCount()));

		dest.setHomeFinalThirdPassCount(nvl(src.getHomeFinalThirdPassCount()));
		dest.setAwayFinalThirdPassCount(nvl(src.getAwayFinalThirdPassCount()));

		dest.setHomeCrossCount(nvl(src.getHomeCrossCount()));
		dest.setAwayCrossCount(nvl(src.getAwayCrossCount()));

		dest.setHomeTackleCount(nvl(src.getHomeTackleCount()));
		dest.setAwayTackleCount(nvl(src.getAwayTackleCount()));

		dest.setHomeClearCount(nvl(src.getHomeClearCount()));
		dest.setAwayClearCount(nvl(src.getAwayClearCount()));

		dest.setHomeDuelCount(nvl(src.getHomeDuelCount()));
		dest.setAwayDuelCount(nvl(src.getAwayDuelCount()));

		dest.setHomeInterceptCount(nvl(src.getHomeInterceptCount()));
		dest.setAwayInterceptCount(nvl(src.getAwayInterceptCount()));

		dest.setRecordTime(nvl(src.getRecordTime()));
		dest.setWeather(nvl(src.getWeather()));
		dest.setTemperature(nvl(src.getTemparature()));
		dest.setHumid(nvl(src.getHumid()));
		dest.setJudgeMember(nvl(src.getJudgeMember()));
		dest.setHomeManager(nvl(src.getHomeManager()));
		dest.setAwayManager(nvl(src.getAwayManager()));
		dest.setHomeFormation(nvl(src.getHomeFormation()));
		dest.setAwayFormation(nvl(src.getAwayFormation()));
		dest.setStudium(nvl(src.getStudium()));
		dest.setCapacity(nvl(src.getCapacity()));
		dest.setAudience(nvl(src.getAudience()));

		dest.setHomeMaxGettingScorer(nvl(src.getHomeMaxGettingScorer()));
		dest.setAwayMaxGettingScorer(nvl(src.getAwayMaxGettingScorer()));
		dest.setHomeMaxGettingScorerGameSituation(nvl(src.getHomeMaxGettingScorerGameSituation()));
		dest.setAwayMaxGettingScorerGameSituation(nvl(src.getAwayMaxGettingScorerGameSituation()));

		dest.setHomeTeamHomeScore(nvl(src.getHomeTeamHomeScore()));
		dest.setHomeTeamHomeLost(nvl(src.getHomeTeamHomeLost()));
		dest.setAwayTeamHomeScore(nvl(src.getAwayTeamHomeScore()));
		dest.setAwayTeamHomeLost(nvl(src.getAwayTeamHomeLost()));

		dest.setHomeTeamAwayScore(nvl(src.getHomeTeamAwayScore()));
		dest.setHomeTeamAwayLost(nvl(src.getHomeTeamAwayLost()));
		dest.setAwayTeamAwayScore(nvl(src.getAwayTeamAwayScore()));
		dest.setAwayTeamAwayLost(nvl(src.getAwayTeamAwayLost()));

		dest.setNoticeFlg(nvl(src.getNoticeFlg()));
		dest.setGoalTime(nvl(src.getGoalTime()));
		dest.setGoalTeamMember(nvl(src.getGoalTeamMember()));
		dest.setJudge(nvl(src.getJudge()));
		dest.setHomeTeamStyle(nvl(src.getHomeTeamStyle()));
		dest.setAwayTeamStyle(nvl(src.getAwayTeamStyle()));
		dest.setProbablity(nvl(src.getProbablity()));
		dest.setPredictionScoreTime(nvl(src.getPredictionScoreTime()));

		dest.setFilePath(nvl(src.getFile()));
		dest.setFileCount(src.getFileCount());

		return dest;
	}

	private String buildCsvDetailKey(String dataCategory, String season,
			String homeTeamName, String awayTeamName) {
		return String.join("||",
				nvl(dataCategory),
				nvl(season),
				nvl(homeTeamName),
				nvl(awayTeamName));
	}

	private String buildDataRestrictKey(String dataCategory,
			String homeTeamName, String awayTeamName, String matchId) {
		return String.join("||",
				nvl(dataCategory),
				nvl(homeTeamName),
				nvl(awayTeamName),
				nvl(matchId));
	}

	/**
	 * 終了済み対象判定
	 */
	private boolean isFinishedTarget(DataEntity entity) {
		String times = nvl(entity.getTimes());
		return BookMakersCommonConst.FIN.equals(times)
				|| times.contains(BookMakersCommonConst.PENALTY);
	}

	private String nvl(String value) {
		return value == null ? "" : value.trim();
	}

	private static String safe(String s) {
		return (s == null) ? "" : s;
	}
}
