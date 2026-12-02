package dev.web.api.bm_a012;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.common.config.PathConfig;
import dev.common.constant.B008OutputLockKeysConst;
import dev.common.lock.PgAdvisoryLock;
import dev.common.s3.S3Operator;
import dev.web.repository.bm.FetchRequestStatusRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 終了済データ不足用の JSON 作成
 *
 * <ol>
 *   <li>fin/b008_fin_getting_data_N.json（B010 の入力）を作る（既存の処理）。</li>
 *   <li>2026-11 追加: 試合ごとの needFinished・needDetail で、取るものを分ける。
 *       終了済データがもうある試合は fin の JSON に入れず、統計詳細データがもうある試合は B016 の JSON に入れない
 *       （画面で「統計詳細データなし」だけで絞って起動したときに、終了済データを取り直さないため）。
 *       入れる試合が 1 件も無い JSON は作らない。</li>
 *   <li>b016_game_detail_path_&lt;連番&gt;.json（B016 試合詳細スクレイピングの入力）を aws-s3-detail-data-csv の直下に作る
 *       （2026-10 追加。2026-11 連番にした）。{@link #uploadGameDetailPath} を参照。</li>
 * </ol>
 */
@Slf4j
@Service
@Transactional
@RequiredArgsConstructor
public class FinGettingService {
	private static final String S3_PREFIX = "fin/";
	private static final String FILE_PREFIX = "b008_fin_getting_data_";
	private static final Pattern FILE_PATTERN = Pattern.compile(
			"^" + Pattern.quote(S3_PREFIX + FILE_PREFIX) + "(\\d+)\\.json$"
	);
	/** B016 の入力 JSON（以前の形。連番なし。スクレイパーは残っていれば読む） */
	public static final String GAME_DETAIL_PATH_KEY = "b016_game_detail_path.json";

	/** B016 の入力 JSON（aws-s3-detail-data-csv の直下。b016_game_detail_path_&lt;連番&gt;.json。2026-11 追加） */
	public static final String GAME_DETAIL_PATH_PREFIX = "b016_game_detail_path_";

	/** B016 の入力 JSON の連番（_cup など連番でないものは数えない） */
	private static final Pattern GAME_DETAIL_PATH_PATTERN = Pattern.compile(
			"^" + Pattern.quote(GAME_DETAIL_PATH_PREFIX) + "(\\d+)\\.json$");

	/** 同じ名前のファイルが既にあったときに次の連番で取り直す回数 */
	private static final int GAME_DETAIL_PATH_RETRY = 5;

	/** matchUrl が相対パスのときに付けるサイト */
	private static final String SITE = "https://www.flashscore.co.jp";

	/** URL の mid= */
	private static final Pattern MID_PATTERN = Pattern.compile("[?&]mid=([A-Za-z0-9]+)");

	/** 古い形式の URL: /match/&lt;試合ID 8 文字&gt;/ */
	private static final Pattern LEGACY_MID_PATTERN = Pattern.compile("/match/([A-Za-z0-9]{8})/?(?:[?#].*)?$");

	private final ObjectMapper objectMapper;
	private final PathConfig pathConfig;
	private final S3Operator s3Operator;
	private final PgAdvisoryLock advisoryLock;
	/** 2026-12-03: 取得依頼の状況（試合が JSON に入ったか） */
	private final FetchRequestStatusRepository fetchRequestStatusRepository;
	/**
	 * FinGettingRequest(matches) を
	 * { "yyyy-MM-dd": [ {matchKey, matchUrl?}, ... ] } に変換し、
	 * 連番付きファイル名で JSON 出力 → S3へアップロードする。
	 *
	 * 既存matchKeyの読み取り〜アップロードまでは、RealFinDataConvertJsonStat(バッチ側)と
	 * 同じロックキー(B008OutputLockKeys.B008_FIN_GETTING_JSON)で排他制御する。
	 *
	 * 続けて b016_game_detail_path.json（B016 の入力）も作る（{@link #uploadGameDetailPath}）。
	 *
	 * @return アップロードしたS3 key（fin の JSON。終了済データを取る試合が無ければ null）
	 */
	public String convertAndUpload(FinGettingRequest req) throws Exception {
		// 1) 入力チェック(S3状態に依存しないためロック外)
		if (req == null || req.getMatches() == null || req.getMatches().isEmpty()) {
			throw new IllegalArgumentException("matches がありません（または空です）");
		}
		final String outputBucket = pathConfig.getS3BucketsOutputsFin();

		// 終了済データを取る試合（needFinished が false のものは入れない）
		final List<FinGettingRequest.Item> finItems = req.getMatches().stream()
				.filter(it -> it != null && it.wantsFinished())
				.collect(Collectors.toList());
		// 統計詳細データを取る試合（needDetail が false のものは入れない）
		final List<FinGettingRequest.Item> detailItems = req.getMatches().stream()
				.filter(it -> it != null && it.wantsDetail())
				.collect(Collectors.toList());
		log.info("[A012] リクエスト {} 試合（終了済データを取る {}・統計詳細データを取る {}）",
				req.getMatches().size(), finItems.size(), detailItems.size());

		// 2)〜5) 既存matchKeyの読み取りからアップロードまでを排他制御する
		final String finKey = finItems.isEmpty() ? null
				: advisoryLock.runExclusive(B008OutputLockKeysConst.B008_FIN_GETTING_JSON, () -> {
			Set<String> existingMatchKeys = loadExistingMatchKeys(outputBucket);

			Map<String, List<Map<String, Object>>> out = toOutputMap(finItems, existingMatchKeys);
			if (out.isEmpty()) {
				log.info("[A012] fin の JSON に入れる試合がありません（すべて処理待ちの JSON にあります）");
				recordStatus(FetchRequestStatusRepository.KIND_FINISHED, List.of(), null, midsOf(finItems));
				return null;
			}

			final int nextSeq = s3Operator.findNextSequenceNumber(
					outputBucket,
					S3_PREFIX + FILE_PREFIX,
					FILE_PATTERN
			);
			final String fileName = FILE_PREFIX + nextSeq + ".json";

			final String jsonFolder = pathConfig.getB008JsonFolder(); // 例: /tmp/json/
			final Path jsonFilePath = Paths.get(jsonFolder, fileName);
			Files.createDirectories(jsonFilePath.getParent());
			objectMapper.writerWithDefaultPrettyPrinter().writeValue(jsonFilePath.toFile(), out);

			final String s3Key = S3_PREFIX + fileName;
			s3Operator.uploadFile(outputBucket, s3Key, jsonFilePath);

			// 2026-12-03: JSON に入れた試合を「依頼中」に。既に処理待ちの JSON にあって入れなかった試合は、状況が無いときだけ入れる
			List<String> queued = new ArrayList<>();
			for (List<Map<String, Object>> rows : out.values()) {
				for (Map<String, Object> row : rows) {
					queued.add(String.valueOf(row.get("matchKey")));
				}
			}
			recordStatus(FetchRequestStatusRepository.KIND_FINISHED, queued, s3Key, midsOf(finItems));
			return s3Key;
		});

		// 6) B016 試合詳細スクレイピングの入力 JSON も作る（fin の JSON とは独立。失敗したら例外で知らせる）
		if (!detailItems.isEmpty()) {
			uploadGameDetailPath(detailItems);
		}

		return finKey;
	}

	/**
	 * b016_game_detail_path_&lt;連番&gt;.json（B016 試合詳細スクレイピングの入力）を作り、aws-s3-detail-data-csv の直下に置く。
	 *
	 * <ul>
	 *   <li>対象: リクエストの matches のうち、matchUrl があり試合ID（?mid= または古い形式 /match/&lt;試合ID&gt;/）が分かるもの。
	 *       matchUrl が無い・試合ID が分からないものは入れない（ログに出す）。</li>
	 *   <li>matchUrl の mid と matchId が違うものは入れない（別の試合のページを取らないように）。</li>
	 *   <li>リクエストごとに新しいファイル（次の連番）を作る（2026-11 変更）。以前は 1 つのファイルに上書きしていたため、
	 *       「全件で B008 一括起動」で続けて送ると、スクレイパーが読む前に前の分が消えていた。</li>
	 *   <li>連番を決めて書くまでは advisory lock（{@link B008OutputLockKeysConst#B016_GAME_DETAIL_PATH_JSON}）で排他する
 *       （続けて届いたリクエスト同士で同じ連番にならないように）。念のため、書く前に同じ名前が無いことも確かめる。
 *       S3 の条件付き書き込み（If-None-Match）は、web の AWS SDK が古く使えないため使わない。</li>
	 *   <li>スクレイパー（MatchDetailData_aws_S3.py）は直下の b016_game_detail_path*.json をまとめて読み、読み終わったものを消す。
	 *       同じ試合が複数のファイルにあっても 1 回だけ取る。</li>
	 *   <li>形: { "yyyy-MM-dd": [ {"url": ..., "matchKey": ...}, ... ] }（日付キーの昇順）</li>
	 * </ul>
	 *
	 * @param items リクエストの matches
	 * @return 書いた試合数（0 なら何もしない）
	 */
	public int uploadGameDetailPath(List<FinGettingRequest.Item> items) throws Exception {
		final String bucket = pathConfig.getS3BucketsDetailData();

		// matchKey → {date, row}（同じ試合は 1 件。後のものを優先）
		Map<String, String> dateByMid = new LinkedHashMap<>();
		Map<String, Map<String, Object>> rowByMid = new LinkedHashMap<>();

		int noUrl = 0;
		int mismatch = 0;
		for (FinGettingRequest.Item it : items) {
			if (it == null || it.getMatchDate() == null) {
				continue;
			}
			String url = normalizeUrl(it.getMatchUrl());
			String mid = extractMid(url);
			if (mid == null) {
				noUrl++;
				log.info("[A012] matchUrl が無い・試合ID が分からないため B016 の JSON に入れません: matchId={} url={}",
						it.getMatchId(), it.getMatchUrl());
				continue;
			}
			String matchId = it.getMatchId() == null ? "" : it.getMatchId().trim();
			if (!matchId.isEmpty() && !matchId.equals(mid)) {
				mismatch++;
				log.info("[A012] matchUrl の mid が matchId と違うため B016 の JSON に入れません: matchId={} url={}",
						matchId, url);
				continue;
			}
			Map<String, Object> row = new LinkedHashMap<>();
			row.put("url", url);
			row.put("matchKey", mid);
			dateByMid.remove(mid);
			rowByMid.remove(mid);
			dateByMid.put(mid, it.getMatchDate().toString());
			rowByMid.put(mid, row);
		}

		if (rowByMid.isEmpty()) {
			log.info("[A012] B016 の JSON に入れる試合がありません（matchUrl なし={}, mid 不一致={}）", noUrl, mismatch);
			return 0;
		}

		// 日付キー（昇順）→ [{url, matchKey}, ...]
		Map<String, List<Map<String, Object>>> out = new TreeMap<>();
		for (Map.Entry<String, Map<String, Object>> e : rowByMid.entrySet()) {
			out.computeIfAbsent(dateByMid.get(e.getKey()), k -> new ArrayList<>()).add(e.getValue());
		}
		String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(out);

		// 次の連番で新しく作る（連番を決めて書くまでを排他する）
		final int matches = rowByMid.size();
		final int noUrlCount = noUrl;
		final int mismatchCount = mismatch;
		return advisoryLock.runExclusive(B008OutputLockKeysConst.B016_GAME_DETAIL_PATH_JSON, () -> {
			int seq = s3Operator.findNextSequenceNumber(bucket, GAME_DETAIL_PATH_PREFIX, GAME_DETAIL_PATH_PATTERN);
			for (int attempt = 1; attempt <= GAME_DETAIL_PATH_RETRY; attempt++, seq++) {
				String key = GAME_DETAIL_PATH_PREFIX + seq + ".json";
				if (s3Operator.existsOnS3(bucket, key)) {
					log.info("[A012] {} が既にあるため次の連番にします（{}/{}）", key, attempt, GAME_DETAIL_PATH_RETRY);
					continue;
				}
				s3Operator.putJson(bucket, key, json);
				// 2026-12-03: JSON に入れた試合を「依頼中」に
				recordStatus(FetchRequestStatusRepository.KIND_DETAIL, new ArrayList<>(rowByMid.keySet()), key, List.of());
				log.info("[A012] アップロード完了: s3://{}/{} 試合数={}（matchUrl なし {}・mid 不一致 {}）",
						bucket, key, matches, noUrlCount, mismatchCount);
				return matches;
			}
			throw new IllegalStateException("B016 の入力 JSON の連番を決められませんでした（" + GAME_DETAIL_PATH_RETRY
					+ " 回続けて同じ名前のファイルがありました）。もう一度実行してください。");
		});
	}

	/**
	 * 取得依頼の状況を残す（2026-12-03 追加）。失敗しても取得の起動は止めない（ログだけ）。
	 *
	 * @param kind     種類
	 * @param queued   JSON に入れた試合
	 * @param jsonKey  入れた JSON の S3 キー
	 * @param all      依頼された試合（queued に無いもの = 既に処理待ちの JSON にあった試合）
	 */
	private void recordStatus(String kind, List<String> queued, String jsonKey, List<String> all) {
		try {
			fetchRequestStatusRepository.upsertQueued(kind, queued, jsonKey);
			Set<String> done = new HashSet<>(queued);
			List<String> rest = new ArrayList<>();
			for (String mid : all) {
				if (mid != null && !done.contains(mid)) {
					rest.add(mid);
				}
			}
			fetchRequestStatusRepository.insertQueuedIfAbsent(kind, rest);
		} catch (Exception e) {
			log.warn("[A012] 取得依頼の状況を残せませんでした（取得は起動しています）: kind={} {}", kind, e.toString());
		}
	}

	/** 依頼の試合ID（前後の空白を除く。空は除く） */
	private static List<String> midsOf(List<FinGettingRequest.Item> items) {
		List<String> out = new ArrayList<>();
		for (FinGettingRequest.Item it : items) {
			if (it != null && it.getMatchId() != null && !it.getMatchId().isBlank()) {
				out.add(it.getMatchId().trim());
			}
		}
		return out;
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

	/** 試合ID: ?mid= を優先、無ければ古い形式 /match/&lt;試合ID&gt;/。どちらも無ければ null */
	static String extractMid(String url) {
		if (url == null || url.isEmpty()) {
			return null;
		}
		Matcher m = MID_PATTERN.matcher(url);
		if (m.find()) {
			return m.group(1);
		}
		Matcher legacy = LEGACY_MID_PATTERN.matcher(url);
		return legacy.find() ? legacy.group(1) : null;
	}

	/**
	 * S3上の fin/b008_fin_getting_*.json を全て読み取り、
	 * 各ファイル内の "matchKey" 値を集めた集合を返す。
	 * ファイルが1件も無い場合は空集合を返す。
	 */
	private Set<String> loadExistingMatchKeys(String bucket) {
		Set<String> existingMatchKeys = new HashSet<>();
		List<String> existingKeys;
		try {
			existingKeys = s3Operator.listKeys(bucket, S3_PREFIX + FILE_PREFIX).stream()
					.filter(key -> FILE_PATTERN.matcher(key).matches())
					.collect(Collectors.toList());
		} catch (Exception e) {
			return existingMatchKeys;
		}
		for (String key : existingKeys) {
			try {
				String content = s3Operator.downloadTextUtf8(bucket, key);
				if (content == null || content.isBlank()) {
					continue;
				}
				Map<String, List<Map<String, Object>>> existingMap = objectMapper.readValue(
						content,
						new TypeReference<LinkedHashMap<String, List<Map<String, Object>>>>() {}
				);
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
				// 1ファイルの読み取り・パースに失敗しても全体は止めず、警告のみ出して継続する
			}
		}
		return existingMatchKeys;
	}

	/**
	 * JSONファイルを作成する上で必要なデータ構築を行う
	 * @param items
	 * @param existingMatchKeys
	 * @return
	 */
	private Map<String, List<Map<String, Object>>> toOutputMap(List<FinGettingRequest.Item> items,
			Set<String> existingMatchKeys) {
		Map<String, List<Map<String, Object>>> out = new LinkedHashMap<>();
		for (int i = 0; i < items.size(); i++) {
			FinGettingRequest.Item it = items.get(i);
			LocalDate matchDate = it.getMatchDate();
			String matchId = it.getMatchId();
			String matchUrl = it.getMatchUrl();
			if (matchDate == null) {
				throw new IllegalArgumentException("matchDate がありません: index=" + i);
			}
			if (matchId == null || matchId.isBlank()) {
				throw new IllegalArgumentException("matchId がありません: index=" + i);
			}
			String trimmedMatchId = matchId.trim();
			// 既にキュー(未処理の他ファイル)に同じmatchIdが存在する場合はスキップ（重複投入防止）
			if (existingMatchKeys.contains(trimmedMatchId)) {
			    continue;
			}

			String dateKey = matchDate.toString();
			Map<String, Object> row = new HashMap<>();
			row.put("matchKey", matchId.trim());
			if (matchUrl != null && !matchUrl.isBlank()) {
				row.put("matchUrl", matchUrl.trim());
			}
			out.computeIfAbsent(dateKey, k -> new ArrayList<>()).add(row);
		}
		return out;
	}
}