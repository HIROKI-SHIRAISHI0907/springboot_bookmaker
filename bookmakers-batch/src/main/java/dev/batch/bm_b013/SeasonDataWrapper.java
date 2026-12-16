package dev.batch.bm_b013;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.batch.repository.master.CountryLeagueSeasonMasterBatchRepository;
import dev.common.config.PathConfig;
import dev.common.constant.MessageCdConst;
import dev.common.entity.CountryLeagueSeasonMasterEntity;
import dev.common.logger.ManageLoggerComponent;
import dev.common.s3.S3Operator;
import dev.common.util.DateOffsetDecisionUtil;
import dev.common.util.DateUtil;

/**
 * シーズンデータ更新Wrapper
 * @author shiraishitoshio
 *
 */
@Service
public class SeasonDataWrapper {

	private static final String PROJECT_NAME = AutoSeasonHyphenTransaction.class.getProtectionDomain()
			.getCodeSource().getLocation().getPath();

	/** クラス名 */
	private static final String CLASS_NAME = AutoSeasonHyphenTransaction.class.getName();

	private static final String FILE_PREFIX = "b025_fin_season_data";
	private static final String SEASON_READFIN_MARKER = "(season=READFIN)";
	private static final String TEAM_READFIN_MARKER = "(team=READFIN)";

	/** 全リーグのシーズン終了日時（web A021 が出力）。終了処理が済んだリーグに (season=READFIN) を付ける */
	private static final String ALL_DATA_KEY = "b025_fin_season_all_data.json";

	/** スクレイピング対象外の 国-リーグ（次シーズンを取りに行かない。2026-11-24 追加） */
	private static final String SCRAPE_EXCLUDED_KEY = "b025_scrape_excluded_leagues.json";

	/**
	 * b025_fin_season_data.json のキー（国-リーグ）の語尾（2026-11 追加）。
	 * サブリーグ保有国リーグ登録設定で「サブリーグあり」の国リーグは、別のサブリーグでシーズンが続くので、
	 * キーにこの語尾を付け、CSV・テーブルの削除（EachCsvTransaction / EachTableTransaction）をしない。
	 * この語尾が付いたエントリは JSON からも削除しない。
	 */
	public static final String SUB_LEAGUE_SUFFIX = "（サブリーグあり）";

	/**
	 * シーズン終了日から終了処理（CSV・テーブルの削除）までの猶予日数（2026-12-03: 3 日 → 15 日）。
	 * 終了済データ（B012・B010: 試合の 2〜7 日後まで取り直す）・試合詳細（B016: 7 日後まで）を取り切ってから消すため。
	 */
	@Value("${b013.grace-days:15}")
	private int graceDays;

	/**
	 * 残すシーズン数（2026-12-03 追加）。シーズン終了時に、終わったシーズンを含めて直近この数のシーズンの
	 * 試合データ（static_data・試合詳細・試合予定・統計用 CSV）を残し、それより古いものだけを消す。
	 */
	@Value("${b013.keep-seasons:4}")
	private int keepSeasons;

	private static final DateTimeFormatter CUTOFF_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	/** シーズンバッチレポジトリ */
	@Autowired
	private CountryLeagueSeasonMasterBatchRepository countryLeagueSeasonMasterBatchRepository;

	/** シーズン終了日ハイフン更新ロジック */
	@Autowired
	private AutoSeasonHyphenTransaction autoSeasonHyphenTransaction;

	/** テーブル関係の削除 */
	@Autowired
	private EachTableTransaction eachTableTransaction;

	/** CSV関係の更新 */
	@Autowired
	private EachCsvTransaction eachCsvTransaction;

	/** バケット管理 */
	@Autowired
	private PathConfig config;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private S3Operator s3Operator;

	/** ログ管理クラス */
	@Autowired
	private ManageLoggerComponent manageLoggerComponent;

	/**
	 * 実行クラス
	 * @throws Exception
	 */
	public void execute() throws Exception {
		final String METHOD_NAME = "execute";
		// ログ出力
		this.manageLoggerComponent.debugStartInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME);

		// システム日時取得
		String sysDate = DateUtil.getSysDate();
		DateTimeFormatter formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
		LocalDateTime now = LocalDateTime.parse(sysDate, formatter);

		TransactionDTO dto = new TransactionDTO();

		dto.setFormatter(formatter);
		dto.setNow(now);

		// シーズン終了日リストを保持
		List<CountryLeagueSeasonMasterEntity> list = countryLeagueSeasonMasterBatchRepository.findDateList();

		// end_season_date はDB上UTCで保持されているため、以降の処理は全て日本時間(JST)に変換してから使う
		for (CountryLeagueSeasonMasterEntity entity : list) {
			String rawEndSeasonDate = entity.getEndSeasonDate();
			if (rawEndSeasonDate == null || rawEndSeasonDate.isBlank()) {
				continue;
			}

			Instant endInstant = parseFinSeasonDate(rawEndSeasonDate);
			if (endInstant == null) {
				this.manageLoggerComponent.debugInfoLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME,
						MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
						"end_season_date のJST変換に失敗、元の値のまま使用: " + rawEndSeasonDate);
				continue;
			}

			OffsetDateTime jstEndSeasonDate =
					DateOffsetDecisionUtil.toOffsetDateTimeJst(endInstant.atOffset(ZoneOffset.UTC));
			entity.setEndSeasonDate(DateOffsetDecisionUtil.toIsoJstString(jstEndSeasonDate));
		}

		// シーズン終了日をシステム日時が超えているものをMap化
		// country-league -> endSeasonDate のMap
		Map<String, String> countryLeagueMap = list.stream()
				.filter(Objects::nonNull)
				.filter(entity -> entity.getCountry() != null)
				.filter(entity -> entity.getLeague() != null)
				.filter(entity -> isBeforeNow(entity.getEndSeasonDate(), formatter, now))
				.collect(Collectors.toMap(
						entity -> entity.getCountry() + "-" + entity.getLeague(),
						CountryLeagueSeasonMasterEntity::getEndSeasonDate,
						(oldValue, newValue) -> newValue,
						LinkedHashMap::new));

		if (countryLeagueMap.isEmpty()) {
			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
					"システム日時が超えているシーズンデータがありません。");
			// Lambda が起動したのに対象 0 件 = b025_fin_season_all_data.json の終了日時が DB とずれている。
			// DB に合わせておかないと、翌日も Lambda が B013 を起動してしまう。
			syncAllData(countryLeagueMap);
			return;
		}

		dto.setCountryLeagueMap(countryLeagueMap);

		// サブリーグありの国リーグ（2026-11 追加）。JSON のキーに語尾を付け、CSV・テーブルの削除はしない
		Set<String> subLeagueKeys = findSubLeagueKeys();
		Map<String, String> jsonCountryLeagueMap = new LinkedHashMap<>();
		for (Map.Entry<String, String> e : countryLeagueMap.entrySet()) {
			String key = subLeagueKeys.contains(e.getKey()) ? e.getKey() + SUB_LEAGUE_SUFFIX : e.getKey();
			jsonCountryLeagueMap.put(key, e.getValue());
		}

		// シーズン終了データをまとめたJSONデータをupload
		String seasonFinBucket = config.getS3BucketsOutputsNextSeason();
		final String fileName = FILE_PREFIX + ".json"; // b025_fin_season_data.json
		final String jsonFolder = config.getB008JsonFolder(); // /tmp/json/
		final Path jsonFilePath = Paths.get(jsonFolder, fileName);
		final String s3Key = fileName;

		Files.createDirectories(jsonFilePath.getParent());

		// キーは "国-リーグ名" 形式(例: "アルゼンチン-スーペルリーガ")
		// 国名抽出用
		final String KEY_SEPARATOR = "-";

		// 2026-12-15: 読んでから書き戻すまでの間に、シーズン取得・チーム取得が READFIN を付けて書いていたら
		//   （If-Match で書けなかったら）読み直してマージし直す。以前は読んだ内容で上書きし、その READFIN が消えていた。
		final int maxAttempts = 5;
		for (int attempt = 1; ; attempt++) {
		String readEtag = null;
		boolean readFailed = false;
		// 1) 既存S3上のb025_fin_season_data.jsonを取得
		Map<String, String> mergedMap = new LinkedHashMap<>();
		try {
			String[] existing = s3Operator.downloadTextWithEtag(seasonFinBucket, s3Key);
			boolean exists = existing != null;

			if (exists) {
				readEtag = existing[1];
				String existingJson = existing[0];
				if (existingJson != null && !existingJson.isBlank()) {
					@SuppressWarnings("unchecked")
					Map<String, String> existingMap = objectMapper.readValue(
							existingJson, LinkedHashMap.class);
					if (existingMap != null && !existingMap.isEmpty()) {
						mergedMap.putAll(existingMap);
						this.manageLoggerComponent.debugInfoLog(
								PROJECT_NAME, CLASS_NAME, METHOD_NAME,
								MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
								"既存 b025_fin_season_data.json を取得: " + existingMap.size() + "件");
					}
				}
			}
		} catch (Exception e) {
			this.manageLoggerComponent.debugErrorLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e,
					"既存 b025_fin_season_data.json の取得に失敗。マージをスキップ。");
			mergedMap.clear();
			readFailed = true;
		}

		// 2) 新規 countryLeagueMap を国別にグルーピング(リーグ名変更検出用)
		//		    国名 -> List<{リーグキー, 日付Instant}>
		Map<String, List<Map.Entry<String, Instant>>> newByCountry = new HashMap<>();
		for (Map.Entry<String, String> e : jsonCountryLeagueMap.entrySet()) {
			String key = e.getKey();
			String country = extractCountry(key, KEY_SEPARATOR);
			if (country == null)
				continue;

			Instant inst = parseFinSeasonDate(extractDatePart(e.getValue()));
			newByCountry.computeIfAbsent(country, k -> new ArrayList<>())
					.add(new AbstractMap.SimpleEntry<>(key, inst));
		}

		// 3) 古い両READFIN付きエントリの削除
		//		    条件:
		//		      - 既存が両READFIN付き
		//		      - 同一国内で 新規に異なるリーグキーが存在
		//		      - かつ 既存日付 < 新規の該当国の最大日付
		//		    → リーグ名変更(スーペルリーガ→super Liga)と判定して削除
		int purgedCount = 0;
		Iterator<Map.Entry<String, String>> it = mergedMap.entrySet().iterator();
		while (it.hasNext()) {
			Map.Entry<String, String> e = it.next();
			String existingKey = e.getKey();
			String existingValue = e.getValue();
			if (existingValue == null)
				continue;

			// サブリーグあり（語尾付き）は削除しない（別のサブリーグでシーズンが続く）
			if (existingKey.endsWith(SUB_LEAGUE_SUFFIX))
				continue;

			// 両READFIN付きのみ削除対象
			boolean hasBothMarkers = existingValue.contains(SEASON_READFIN_MARKER)
					&& existingValue.contains(TEAM_READFIN_MARKER);
			if (!hasBothMarkers)
				continue;

			String country = extractCountry(existingKey, KEY_SEPARATOR);
			if (country == null)
				continue;

			// 新規側に同一国のエントリがあるか
			List<Map.Entry<String, Instant>> newSameCountry = newByCountry.get(country);
			if (newSameCountry == null || newSameCountry.isEmpty()) {
				// 新規側に同一国が無い → 削除しない(データ揃うまで保持)
				continue;
			}

			// 新規側に「同じキー名」があるか(あれば別リーグ扱いにはならない)
			boolean sameKeyExistsInNew = newSameCountry.stream()
					.anyMatch(ne -> existingKey.equals(ne.getKey()));
			if (sameKeyExistsInNew) {
				// 同じキー名で更新される → 既存の上書き/保持ロジックに任せる
				continue;
			}

			// 新規側に「異なるリーグ名」が存在するかを確認
			// (=同じ国だが別のキー名のエントリがある = リーグ名変更の可能性)
			boolean differentLeagueExistsInNew = newSameCountry.stream()
					.anyMatch(ne -> !existingKey.equals(ne.getKey()));
			if (!differentLeagueExistsInNew)
				continue;

			// 既存日付 vs 新規同一国の最大日付を比較
			Instant existingInstant = parseFinSeasonDate(extractDatePart(existingValue));
			if (existingInstant == null)
				continue;

			Instant newMaxInstant = newSameCountry.stream()
					.map(Map.Entry::getValue)
					.filter(Objects::nonNull)
					.max(Comparator.naturalOrder())
					.orElse(null);
			if (newMaxInstant == null)
				continue;

			if (existingInstant.isBefore(newMaxInstant)) {
				// リーグ名変更 & 既存は古い → 削除
				this.manageLoggerComponent.debugInfoLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME,
						MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
						"古い両READFIN付きエントリを削除(リーグ名変更検出): "
								+ existingKey + " = " + existingValue
								+ " (country=" + country + " 新規最新=" + newMaxInstant + ")");
				it.remove();
				purgedCount++;
			}
		}

		// 4) 新規 countryLeagueMap をマージ
		int addedCount = 0;
		int preservedCount = 0;
		int updatedCount = 0;

		for (Map.Entry<String, String> entry : jsonCountryLeagueMap.entrySet()) {
			String key = entry.getKey();
			String newValue = entry.getValue();

			if (mergedMap.containsKey(key)) {
				String existingValue = mergedMap.get(key);

				// null/空 → 置換
				if (existingValue == null || existingValue.isBlank()) {
					mergedMap.put(key, newValue);
					addedCount++;
					continue;
				}

				String existingDatePart = extractDatePart(existingValue);
				String newDatePart = extractDatePart(newValue);
				Instant existingInstant = parseFinSeasonDate(existingDatePart);
				Instant newInstant = parseFinSeasonDate(newDatePart);

				// READFIN 付き → 同じシーズンなら保持。
				// 終了日が新しい（＝次のシーズンが終わった）ときは、マーカーを外して新しい日付にする。
				// （B013 は処理したリーグの終了日を NULL にするので、同じシーズンを二度処理することはない。
				//   保持し続けると、2シーズン目以降の 45 日後の取得が永久に動かなくなる）
				if (existingValue.contains(SEASON_READFIN_MARKER)
						|| existingValue.contains(TEAM_READFIN_MARKER)) {
					if (newInstant != null && existingInstant != null
							&& newInstant.isAfter(existingInstant)) {
						mergedMap.put(key, newValue);
						updatedCount++;
						this.manageLoggerComponent.debugInfoLog(
								PROJECT_NAME, CLASS_NAME, METHOD_NAME,
								MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
								"次シーズン終了のため READFIN を外して更新: " + key
										+ " [" + existingValue + " -> " + newValue + "]");
					} else {
						preservedCount++;
					}
					continue;
				}

				// マーカー無し → 日付新旧比較

				if (newInstant != null && existingInstant != null
						&& newInstant.isAfter(existingInstant)) {
					mergedMap.put(key, newValue);
					updatedCount++;
					this.manageLoggerComponent.debugInfoLog(
							PROJECT_NAME, CLASS_NAME, METHOD_NAME,
							MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
							"日付更新(新シーズン): " + key
									+ " [" + existingDatePart + " -> " + newDatePart + "]");
				} else if (existingInstant == null && newInstant != null) {
					mergedMap.put(key, newValue);
					updatedCount++;
				} else {
					preservedCount++;
				}
			} else {
				mergedMap.put(key, newValue);
				addedCount++;
			}
		}

		// 5) ローカル出力 & S3アップロード
		objectMapper.writerWithDefaultPrettyPrinter().writeValue(jsonFilePath.toFile(), mergedMap);
		if (readFailed) {
			// 読めなかったときは以前どおり上書き（条件を付けると毎回失敗するため）
			s3Operator.uploadFile(seasonFinBucket, s3Key, jsonFilePath);
		} else if (!s3Operator.putTextIfMatch(seasonFinBucket, s3Key,
				objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(mergedMap), readEtag)) {
			if (attempt >= maxAttempts) {
				throw new IllegalStateException("b025_fin_season_data.json の書き戻しが " + maxAttempts + " 回競合しました");
			}
			this.manageLoggerComponent.debugWarnLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
					"b025_fin_season_data.json を書き戻す間に別の処理が更新したため、読み直してマージし直します（" + attempt + "/" + maxAttempts + "）");
			continue;
		}

		this.manageLoggerComponent.debugInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME,
				MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
				"b025_fin_season_data.json アップロード完了: 合計 " + mergedMap.size()
						+ " 件 (新規: " + addedCount
						+ " / 更新: " + updatedCount
						+ " / 保持: " + preservedCount
						+ " / 削除: " + purgedCount + ")");
		break;
		}

		// country-league の一覧を DTO に保持
		List<String> countryLeagueList = list.stream()
				.filter(Objects::nonNull)
				.filter(entity -> entity.getCountry() != null)
				.filter(entity -> entity.getLeague() != null)
				.filter(entity -> entity.getEndSeasonDate() != null)
				.filter(entity -> isBeforeNow(entity.getEndSeasonDate(), formatter, now))
				.map(entity -> entity.getCountry() + "-" + entity.getLeague())
				// サブリーグありの国リーグは CSV・テーブルを削除しない（2026-11 追加）
				.filter(key -> {
					if (subLeagueKeys.contains(key)) {
						this.manageLoggerComponent.debugInfoLog(
								PROJECT_NAME, CLASS_NAME, METHOD_NAME,
								MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
								"サブリーグありのため CSV・テーブルの削除をしません: " + key);
						return false;
					}
					return true;
				})
				.distinct()
				.collect(Collectors.toList());

		dto.setCountryLeague(countryLeagueList);

		// 残す期間の境目（2026-12-03 追加）: 終わったシーズンの開始日から (残すシーズン数 - 1) 年前（日本時間）
		Map<String, String> cutoffMap = new LinkedHashMap<>();
		for (CountryLeagueSeasonMasterEntity entity : list) {
			if (entity == null || entity.getCountry() == null || entity.getLeague() == null) {
				continue;
			}
			String key = entity.getCountry() + "-" + entity.getLeague();
			if (!countryLeagueList.contains(key)) {
				continue;
			}
			Instant start = parseFinSeasonDate(entity.getStartSeasonDate());
			if (start == null) {
				this.manageLoggerComponent.debugInfoLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME,
						MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
						"開始日が無いため試合データは消しません（統計用 CSV は直近 " + keepSeasons + " シーズンを残す）: " + key);
				continue;
			}
			String cutoff = start.atZone(DateOffsetDecisionUtil.getZoneId())
					.minusYears(Math.max(keepSeasons, 1) - 1L)
					.format(CUTOFF_FORMAT);
			cutoffMap.put(key, cutoff);
			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
					"シーズン終了処理: " + key + " 直近 " + keepSeasons + " シーズンを残し、" + cutoff + "（日本時間）より前の試合データだけ消す");
		}
		dto.setRetentionCutoff(cutoffMap);
		dto.setKeepSeasons(Math.max(keepSeasons, 1));

		// SeasonDataWrapper.execute() 内、末尾の3ブロックを以下の順序に変更
		try {
		    this.eachCsvTransaction.execute(dto);
		} catch (Exception e) {
		    this.manageLoggerComponent.debugErrorLog(
		            PROJECT_NAME, CLASS_NAME, METHOD_NAME,
		            MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e,
		            "eachCsvTransaction");
		    throw e;
		}

		try {
		    this.eachTableTransaction.execute(dto);
		} catch (Exception e) {
		    this.manageLoggerComponent.debugErrorLog(
		            PROJECT_NAME, CLASS_NAME, METHOD_NAME,
		            MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e,
		            "eachTableTransaction");
		    throw e;
		}

		try {
		    // CSV/テーブル削除が両方成功した後に season_end_flg を立てる（2026-11-21: 以前は end_season_date をクリアしていた）
		    this.autoSeasonHyphenTransaction.execute(dto);
		} catch (Exception e) {
		    this.manageLoggerComponent.debugErrorLog(
		            PROJECT_NAME, CLASS_NAME, METHOD_NAME,
		            MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e,
		            "autoSeasonHyphenTransaction");
		    throw e;
		}

		// b025_fin_season_all_data.json を DB に合わせ、終了処理が成功したリーグに (season=READFIN) を付ける
		syncAllData(countryLeagueMap);

		// endLog
		this.manageLoggerComponent.debugEndInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME);
	}

	/**
	 * b025_fin_season_all_data.json を DB（country_league_season_master）に合わせ、
	 * 今回終了処理したリーグに (season=READFIN) を付けて S3 に書き戻す。
	 * <ul>
	 *   <li>DB の終了日時と既存の日付が同じ → 既存の値（マーカー付き）をそのまま残す。</li>
	 *   <li>DB の終了日時が変わった → DB の値で上書き（マーカーは外れる）。</li>
	 *   <li>DB の終了日が空（終了処理済み） → 既存の値を残す（45日後の次シーズン取得の判定に使う）。</li>
	 *   <li>DB に無いリーグ（削除・del_flg=1） → 出力しない。</li>
	 *   <li>今回終了処理したリーグ → (season=READFIN) を付ける。ファイルに無ければ「終了日時 (season=READFIN)」で追加。</li>
	 * </ul>
	 * web（A021）の出力と同じ規則。既存ファイルが読めない場合は、マーカーを消さないよう書き戻さない。
	 * 終了処理は完了しているので、ここで失敗しても例外にしない（ログのみ）。
	 *
	 * @param processedMap 今回終了処理した "国-リーグ" → 終了日時（JST）。0 件なら同期だけ行う
	 */
	/**
	 * b025_fin_season_all_data.json を DB の終了日時に合わせるだけ（終了処理はしない）。
	 * B003（シーズン登録）で終了日が変わったときに呼ぶ（2026-11-21 追加。
	 * 以前は B013・web A021 だけが更新していたため、終了日の取り直しで延びた終了日が次の B013 まで反映されなかった）。
	 * 失敗しても例外にしない（ログのみ）。
	 */
	public void syncAllDataWithDb() {
		syncAllData(new LinkedHashMap<>());
	}

	private void syncAllData(Map<String, String> processedMap) {
		final String METHOD_NAME = "syncAllData";
		final String bucket = config.getS3BucketsOutputsNextSeason();

		writeScrapeExcludedLeagues(bucket);

		try {
			Map<String, String> existing = new LinkedHashMap<>();
			if (s3Operator.existsOnS3(bucket, ALL_DATA_KEY)) {
				String json = s3Operator.downloadTextUtf8(bucket, ALL_DATA_KEY);
				if (json != null && !json.isBlank()) {
					Map<String, String> read = objectMapper.readValue(
							json, new TypeReference<LinkedHashMap<String, String>>() {
							});
					if (read != null) {
						existing.putAll(read);
					}
				}
			}

			// DB の 国-リーグ → 終了日時（新しいものを後勝ち、NULL は既存が無いときだけ）
			Map<String, String> dbMap = new LinkedHashMap<>();
			for (CountryLeagueSeasonMasterEntity e : countryLeagueSeasonMasterBatchRepository.findEndSeasonDateJstList()) {
				if (e == null || e.getCountry() == null || e.getLeague() == null) {
					continue;
				}
				String key = e.getCountry() + "-" + e.getLeague();
				if (e.getEndSeasonDate() != null || !dbMap.containsKey(key)) {
					dbMap.put(key, e.getEndSeasonDate());
				}
			}

			Map<String, String> out = new LinkedHashMap<>();
			for (Map.Entry<String, String> e : dbMap.entrySet()) {
				String key = e.getKey();
				String dbValue = e.getValue();
				String oldValue = existing.get(key);

				if (dbValue == null) {
					if (oldValue != null && !oldValue.isBlank()) {
						out.put(key, oldValue);
					}
					continue;
				}
				if (oldValue != null && dbValue.equals(stripMarkers(oldValue))) {
					out.put(key, oldValue);
				} else {
					out.put(key, dbValue);
				}
			}

			int marked = 0;
			for (Map.Entry<String, String> entry : processedMap.entrySet()) {
				String key = entry.getKey();
				String value = out.get(key);
				if (value == null || value.isBlank()) {
					out.put(key, (nvl(entry.getValue()) + " " + SEASON_READFIN_MARKER).trim());
					marked++;
				} else if (!value.contains(SEASON_READFIN_MARKER)) {
					out.put(key, value.trim() + " " + SEASON_READFIN_MARKER);
					marked++;
				}
			}

			if (out.equals(existing)) {
				this.manageLoggerComponent.debugInfoLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME,
						MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
						ALL_DATA_KEY + " は変更なし（" + out.size() + " 件）");
				return;
			}

			String outJson = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(out);
			s3Operator.putJson(bucket, ALL_DATA_KEY, outJson);

			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
					ALL_DATA_KEY + " を更新しました: " + SEASON_READFIN_MARKER + " 付与 " + marked
							+ " 件 / 全 " + out.size() + " 件（更新前 " + existing.size() + " 件）");
		} catch (Exception e) {
			this.manageLoggerComponent.debugErrorLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e,
					ALL_DATA_KEY + " の更新に失敗しました（bucket=" + bucket
							+ "。403 の場合は batch のタスクロールに s3:GetObject / s3:PutObject があるか確認）");
		}
	}

	/**
	 * スクレイピング対象外の 国-リーグ を b025_scrape_excluded_leagues.json（JSON 配列）に書く（2026-11-24 追加）。
	 * Lambda next-season-data-check-json-outputs がこれを読み、対象外のリーグの次シーズンは取りに行かない。
	 * 対象に戻したリーグは次の B013 でファイルから外れ、翌日から取りに行く。失敗しても例外にしない（ログのみ）。
	 */
	private void writeScrapeExcludedLeagues(String bucket) {
		final String METHOD_NAME = "writeScrapeExcludedLeagues";
		try {
			java.util.TreeSet<String> keys = new java.util.TreeSet<>();
			for (String k : countryLeagueSeasonMasterBatchRepository.findScrapeExcludedCountryLeagueKeys()) {
				if (k != null && !k.isBlank()) {
					keys.add(k.trim());
				}
			}
			s3Operator.putJson(bucket, SCRAPE_EXCLUDED_KEY,
					objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(keys));
			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
					SCRAPE_EXCLUDED_KEY + " を更新しました: スクレイピング対象外 " + keys.size() + " 件");
		} catch (Exception e) {
			this.manageLoggerComponent.debugErrorLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e,
					SCRAPE_EXCLUDED_KEY + " の更新に失敗しました（bucket=" + bucket + "）");
		}
	}

	/**
	 * サブリーグありの 国-リーグ（2026-11 追加）。読めないときは、削除してしまわないよう例外にする
	 */
	private Set<String> findSubLeagueKeys() throws Exception {
		final String METHOD_NAME = "findSubLeagueKeys";
		try {
			Set<String> keys = new HashSet<>();
			for (String k : countryLeagueSeasonMasterBatchRepository.findSubLeagueCountryLeagueKeys()) {
				if (k != null && !k.isBlank()) {
					keys.add(k.trim());
				}
			}
			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
					"サブリーグありの国リーグ: " + keys.size() + " 件");
			return keys;
		} catch (Exception e) {
			this.manageLoggerComponent.debugErrorLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e,
					"country_league_sub_league_master の取得に失敗したため、CSV・テーブルを削除せずに終了します");
			throw e;
		}
	}

	/** 値から "(season=READFIN)" などのマーカーを除いて日付部分だけにする */
	private static String stripMarkers(String value) {
		return value == null ? "" : value.replaceAll("\\([A-Za-z]+=READFIN\\)", "").trim();
	}

	private static String nvl(String s) {
		return s == null ? "" : s;
	}

	/**
	 * endSeasonDate(JST変換済み)を過ぎてから猶予日数（graceDays。既定 15 日）経過しているか
	 * @param endSeasonDate JSTに変換済みのISO8601文字列(例: 2026-07-21T23:59:59+09:00)
	 * @param formatter 未使用(呼び出し側との互換性のため引数は残す)
	 * @param now システム日時(日本時間のLocalDateTime)
	 * @return
	 */
	private boolean isBeforeNow(String endSeasonDate, DateTimeFormatter formatter, LocalDateTime now) {
		if (endSeasonDate == null || endSeasonDate.isBlank()) {
			return false;
		}

		OffsetDateTime endDateTime;
		try {
			endDateTime = OffsetDateTime.parse(endSeasonDate.trim());
		} catch (DateTimeParseException e) {
			return false;
		}

		// endSeasonDate(JST)から猶予日数後（2026-12-03: 3 日 → graceDays）
		OffsetDateTime threeDaysAfterEnd = endDateTime.plusDays(graceDays);

		// now(システム日時)を同じ基準(JST)のOffsetDateTimeに揃えて比較する
		OffsetDateTime nowJst = now.atZone(DateOffsetDecisionUtil.getZoneId()).toOffsetDateTime();

		// 「猶予日数が経過しているものだけ」を取りたいので、now がその猶予日数後を超えているかで判定
		return !nowJst.isBefore(threeDaysAfterEnd);
	}

	/**
	 * b025値から日付部分だけを抽出する
	 * 例:
	 *   "2026-07-21 12:00:00+00" -> "2026-07-21 12:00:00+00"
	 *   "2026-07-21 12:00:00+00 (season=READFIN)" -> "2026-07-21 12:00:00+00"
	 *   "2026-07-21 12:00:00+00 (season=READFIN) (team=READFIN)" -> "2026-07-21 12:00:00+00"
	 *
	 * @param value b025 JSONの値
	 * @return 日付部分（マーカー除去後、トリム済み）
	 */
	private String extractDatePart(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		return value
				.replace(SEASON_READFIN_MARKER, "")
				.replace(TEAM_READFIN_MARKER, "")
				.trim();
	}

	/**
	 * b025値の日付部分をInstantにパースする
	 * 対応フォーマット例:
	 *   "2026-07-21 12:00:00+00"
	 *   "2026-07-21 12:00:00+0000"
	 *   "2026-07-21 12:00:00+00:00"
	 *   "2026-07-21T23:59:59+09:00"（JST変換後のISO形式）
	 *
	 * @param dateStr 日付文字列(マーカー除去済み推奨)
	 * @return パース成功: Instant / 失敗: null
	 */
	private Instant parseFinSeasonDate(String dateStr) {
		final String METHOD_NAME = "parseFinSeasonDate";
		if (dateStr == null || dateStr.isBlank()) {
			return null;
		}
		String s = dateStr.trim();

		// マーカーが残っていても除去
		s = s.replace(SEASON_READFIN_MARKER, "")
				.replace(TEAM_READFIN_MARKER, "")
				.trim();

		// "+00" -> "+00:00" に正規化（ISO_OFFSET_DATE_TIMEはコロン必須）
		// "yyyy-MM-dd HH:mm:ss+00" のような表記に対応
		// まずスペースをTに置換
		String normalized = s.replaceFirst(" ", "T");

		// オフセット末尾が "+00" や "+0900" の場合に "+00:00" 形式へ
		normalized = normalized.replaceAll("([+-]\\d{2})$", "$1:00");
		normalized = normalized.replaceAll("([+-]\\d{2})(\\d{2})$", "$1:$2");

		try {
			return OffsetDateTime.parse(normalized).toInstant();
		} catch (DateTimeParseException e1) {
			// フォールバック: よくあるパターンを個別に試す
			List<DateTimeFormatter> formatters = List.of(
					DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ssXXX"),
					DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ssX"),
					DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"),
					DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssX"));
			for (DateTimeFormatter f : formatters) {
				try {
					return OffsetDateTime.parse(s, f).toInstant();
				} catch (DateTimeParseException ignore) {
					// continue
				}
			}
			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00001I_BATCH_EXECUTION_GREEN_FIN,
					"日付パース失敗: " + dateStr);
			return null;
		}
	}

	/**
	 * "国-リーグ名" 形式のキーから国名を抽出
	 * 例: "アルゼンチン-スーペルリーガ" -> "アルゼンチン"
	 *     "日本-YBC ルヴァンカップ" -> "日本"
	 *     "アメリカ合衆国-MLS" -> "アメリカ合衆国"
	 * ※最初のハイフンで分割(リーグ名側にハイフンが含まれても問題なし)
	 */
	private String extractCountry(String key, String separator) {
		if (key == null || key.isBlank())
			return null;
		int idx = key.indexOf(separator);
		if (idx <= 0)
			return null;
		return key.substring(0, idx).trim();
	}

}