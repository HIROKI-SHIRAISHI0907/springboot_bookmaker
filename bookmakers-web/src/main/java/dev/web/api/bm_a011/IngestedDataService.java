package dev.web.api.bm_a011;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import dev.web.api.matchDetail.availability.DetailAvailabilityService;
import dev.web.repository.bm.BookDataRepository;
import dev.web.repository.bm.MatchDetailAvailabilityRepository;
import dev.web.repository.bm.MatchDetailDataWebRepository;
import dev.web.repository.master.FuturesRepository;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class IngestedDataService {

	private final BookDataRepository bookDataRepository;
	private final FuturesRepository futuresRepository;
	private final MatchDetailDataWebRepository matchDetailDataWebRepository;
	/** 2026-11-22: リーグで提供されていないデータを分母から外す */
	private final MatchDetailAvailabilityRepository matchDetailAvailabilityRepository;
	private final DetailAvailabilityService detailAvailabilityService;
	/** 2026-12-03: 終了済データ・統計詳細データの取得依頼の状況 */
	private final FetchStatusService fetchStatusService;


	/**
	 * 必ずあるはずの統計詳細データ（これがそろえば「あり」）。
	 * ゴール（0-0）・欠場者（いない）・モメンタム（リーグによってページに無い）は、無くても取り直さない。
	 * 2026-11-22: このうちリーグで提供されていないもの（DetailAvailabilityService の「提供なし」）は、無くても「あり」にする。
	 */
	private static final Set<String> DETAIL_REQUIRED_TABLES = Set.of("match", "summary", "formation", "lineup", "memberStat");

	/** 集計結果をキャッシュする時間（ページ切り替え・一括起動のページ取得で使い回す） */
	private static final long CACHE_TTL_MILLIS = 60_000L;

	/** 国・絞り込み条件 → 集計結果（ページ分けする前の全件） */
	private final Map<String, CachedResult> cache = new ConcurrentHashMap<>();

	private static final class CachedResult {
		private final long createdAt;
		private final List<IngestedRowDTO> rows;

		private CachedResult(long createdAt, List<IngestedRowDTO> rows) {
			this.createdAt = createdAt;
			this.rows = rows;
		}
	}

	/**
	 * 検索。集計結果（全件）は国・条件ごとに CACHE_TTL_MILLIS の間キャッシュし、ページ分けだけを毎回行う。
	 * 1ページ目（offset=0）は「検索」ボタンなので、キャッシュを使わず作り直す。
	 */
	public IngestedDataReferenceResponse search(IngestedDataReferenceRequest req) {
		String cacheKey = String.valueOf(trimToNull(req.getCountry())) + "|" + req.missingFilterKey();
		long now = System.currentTimeMillis();

		// 古いキャッシュを捨てる
		cache.values().removeIf(c -> now - c.createdAt > CACHE_TTL_MILLIS);

		CachedResult cached = (req.getOffset() > 0) ? cache.get(cacheKey) : null;
		List<IngestedRowDTO> merged;
		if (cached != null) {
			merged = cached.rows;
		} else {
			merged = buildAll(req);
			cache.put(cacheKey, new CachedResult(now, merged));
		}

		// ===== paging =====
		int fromIdx = Math.min(Math.max(req.getOffset(), 0), merged.size());
		int toIdx = Math.min(fromIdx + Math.max(req.getLimit(), 0), merged.size());
		List<IngestedRowDTO> paged = new ArrayList<>(merged.subList(fromIdx, toIdx));

		// 2026-12-03: 取得依頼の状況（ページの行だけ。毎回見直す）
		fetchStatusService.apply(paged);

		IngestedDataReferenceResponse res = new IngestedDataReferenceResponse();
		res.setRows(paged);
		res.setTotal(merged.size());
		return res;
	}

	/**
	 * 条件に合う行を全件集計する（ページ分けなし）。
	 */
	private List<IngestedRowDTO> buildAll(IngestedDataReferenceRequest req) {

		// groupKey -> 集約結果
		Map<String, IngestedRowDTO> grouped = new LinkedHashMap<>();

		// groupKey -> 同一試合群の data 件数
		Map<String, Integer> sameMatchDataCountByGroupKey = new HashMap<>();

		// groupKey -> data の最後の記録時刻（試合予定が無い試合の、シーズン期間の判定に使う。2026-12-04 追加）
		Map<String, Instant> dataTimeByGroupKey = new HashMap<>();

		// ===== future_master =====
		// 「国:」で始まるカテゴリの行と、その国のチーム（country_league_master）が出る行を1回の SQL で取得
		// （data_category に国が付与なしの場合を考慮。以前はチームごとに検索していた）
		List<FuturesRepository.FutureMasterIngestRow> futures =
				futuresRepository.findFutureMasterForIngest(req.getCountry());

		for (var r : futures) {
			String gk = buildGroupKeyForFuture(r);
			if (gk == null) {
				// group化できないものは seq ベースで逃がす
				gk = "FUTURE:" + r.seq;
			}

			IngestedRowDTO row = grouped.get(gk);
			if (row == null) {
				row = new IngestedRowDTO();
				row.setSeq(String.valueOf(r.seq));
				row.setTable(IngestedRowDTO.TableName.FUTURE_MASTER);
				row.setMatchKey(extractMidOrNull(r.gameLink));
				row.setFutureExists(true);
				row.setHasFinishedData(false);
				grouped.put(gk, row);
			} else {
				row.setFutureExists(true);
				if ((row.getMatchKey() == null || row.getMatchKey().isBlank())
						&& extractMidOrNull(r.gameLink) != null) {
					row.setMatchKey(extractMidOrNull(r.gameLink));
				}
			}

			FutureMasterIngestSummaryDTO current = row.getFuture();
			if (shouldReplaceFuture(current, r)) {
				FutureMasterIngestSummaryDTO s = new FutureMasterIngestSummaryDTO();
				s.setGameTeamCategory(r.gameTeamCategory);
				s.setFutureTime(r.futureTime);
				s.setHomeTeamName(r.homeTeamName);
				s.setAwayTeamName(r.awayTeamName);
				s.setGameLink(r.gameLink);
				row.setFuture(s);
			}
		}

		// ===== data =====
		// 同じ試合の行は SQL 側でまとめて取得（件数・終了済の有無つき）
		var dataRows = bookDataRepository.findDataGroupedForIngest(req.getCountry());

		for (var r : dataRows) {
			String gk = buildGroupKeyForData(r);
			if (gk == null) {
				gk = "DATA:" + r.seq;
			}

			sameMatchDataCountByGroupKey.merge(gk, r.rowCount, Integer::sum);
			if (r.recordTime != null) {
				dataTimeByGroupKey.merge(gk, r.recordTime.toInstant(), (a, b) -> a.isAfter(b) ? a : b);
			}

			IngestedRowDTO row = grouped.get(gk);
			if (row == null) {
				row = new IngestedRowDTO();
				row.setSeq(r.seq);
				row.setTable(IngestedRowDTO.TableName.DATA);
				row.setMatchKey(pickDataMatchKey(r.matchId, r.gameId, r.gameLink));
				row.setFutureExists(false);
				row.setHasFinishedData(false);
				grouped.put(gk, row);
			} else {
				// dataがあるなら代表行は DATA 扱いに寄せる
				row.setTable(IngestedRowDTO.TableName.DATA);

				if (row.getSeq() == null || row.getSeq().isBlank()) {
					row.setSeq(r.seq);
				}

				if ((row.getMatchKey() == null || row.getMatchKey().isBlank())) {
					row.setMatchKey(pickDataMatchKey(r.matchId, r.gameId, r.gameLink));
				}
			}

			if (r.finished) {
				row.setHasFinishedData(true);
			}

			DataIngestSummaryDTO current = row.getData();
			if (shouldReplaceData(current, r)) {
				DataIngestSummaryDTO s = new DataIngestSummaryDTO();
				s.setDataCategory(r.dataCategory);
				s.setHomeTeamName(r.homeTeamName);
				s.setAwayTeamName(r.awayTeamName);
				s.setGameId(r.gameId);
				s.setGameLink(r.gameLink);
				row.setData(s);
			}
		}

		// ===== enrich =====
		for (Map.Entry<String, IngestedRowDTO> e : grouped.entrySet()) {
			String gk = e.getKey();
			IngestedRowDTO row = e.getValue();

			if (row.getData() != null) {
				row.getData().setSameMatchDataCount(
						sameMatchDataCountByGroupKey.getOrDefault(gk, 1));
			}
		}

		// ===== シーズン期間の外の試合は出さない（2026-12-04 追加。指定日の試合予定一覧と同じ考え方） =====
		List<FuturesRepository.SeasonRange> seasons = futuresRepository.findSeasonRanges(req.getCountry());
		List<IngestedRowDTO> merged = new ArrayList<>();
		for (Map.Entry<String, IngestedRowDTO> e : grouped.entrySet()) {
			IngestedRowDTO row = e.getValue();
			Instant t = parseFutureInstantOrNull(row);
			if (t == null) {
				t = dataTimeByGroupKey.get(e.getKey());
			}
			if (isOutOfSeason(row, t, req.getCountry(), seasons)) {
				continue;
			}
			// 2026-12-04: プレーオフなどラウンドの無い大会の段階（「国: リーグ - 昇格プレーオフ - 決勝」）は対象外なので出さない
			if (isStageOnly(row)) {
				continue;
			}
			merged.add(row);
		}

		// ===== 未開催（試合時間がまだ来ていない）行は、チェックボックスの状態に関わらず常に除外 =====
		merged = merged.stream()
		        .filter(r -> !isNotYetStarted(r))
		        .collect(Collectors.toList());

		// ===== 統計詳細データ（9 テーブル）のうち、データがあるもの。matchKey（mid）で判定（2026-11-18 変更） =====
		Map<String, Set<String>> detailTables = matchDetailDataWebRepository.findDetailTablesByMatchIds(
				merged.stream()
						.map(r -> trimToNull(r.getMatchKey()))
						.filter(Objects::nonNull)
						.collect(Collectors.toList()));
		// 2026-11-22: リーグで提供されていないデータ（例: J2 のモメンタム）は分母から外し、取り直しの対象にもしない。
		//   ゴール（0-0）・欠場者（いない）は無くても正常。n/m の m は「その試合で取れるはずの数」。
		Map<String, String> leagueByMid = matchDetailAvailabilityRepository.findLeagueByMatchIds(detailTables.keySet());
		Map<String, Set<String>> unavailableByLeague = detailAvailabilityService.unavailableByLeague(leagueByMid.values());
		Map<String, String> dateByMid = matchDetailAvailabilityRepository.findMatchDateByMatchIds(detailTables.keySet());
		for (IngestedRowDTO r : merged) {
			String mk = trimToNull(r.getMatchKey());
			Set<String> has = (mk == null) ? java.util.Collections.emptySet()
					: detailTables.getOrDefault(mk, java.util.Collections.emptySet());
			Set<String> unavailable = (mk == null) ? Set.of()
					: unavailableByLeague.getOrDefault(leagueByMid.getOrDefault(mk, ""), Set.of());
			DetailAvailabilityService.Judge j = DetailAvailabilityService.judge(has, unavailable);
			r.setDetailTableCount(has.size());
			r.setDetailTableTotal(has.isEmpty() ? MatchDetailDataWebRepository.DETAIL_TABLES.size() : j.expected.size());
			r.setDetailMissingTables(has.isEmpty()
					? new ArrayList<>(DetailAvailabilityService.LABELS.values()) : j.missingLabels());
			r.setDetailUnavailableTables(j.unavailableLabels());
			// 必ずあるはずのデータ（提供なしは除く）がそろえば「あり」（統計詳細データ取得の対象にしない）
			boolean ok = !has.isEmpty();
			for (String k : DETAIL_REQUIRED_TABLES) {
				if (!has.contains(k) && !unavailable.contains(k)) {
					ok = false;
				}
			}
			// 2026-11-22: 取り直しの期間を過ぎて取れていないもの → 取得終了（灰色。統計詳細データ取得の対象にもしない）
			boolean expired = !has.isEmpty() && !j.missing.isEmpty()
					&& DetailAvailabilityService.isRetryExpired(dateByMid.get(mk));
			r.setDetailRetryExpired(expired);
			r.setHasDetailData(ok || expired);
		}

		// ===== チェックボックス条件（2026-11 変更: 未来・終了済・統計詳細を別々に選べる。選んだもののいずれかが無いもの） =====
		//   onlyMissingFinishedOrFuture（以前の 1 つのチェック）は 3 つ全部を選んだのと同じ
		if (req.hasMissingFilter()) {
		    String key = req.missingFilterKey();
		    boolean future = key.charAt(0) == '1';
		    boolean finished = key.charAt(1) == '1';
		    boolean detail = key.charAt(2) == '1';
		    merged = merged.stream()
		            .filter(r -> (future && Boolean.FALSE.equals(r.getFutureExists()))
		                    || (finished && Boolean.FALSE.equals(r.getHasFinishedData()))
		                    || (detail && Boolean.FALSE.equals(r.getHasDetailData())))
		            .collect(Collectors.toList());
		}

		// ===== 試合予定時間（futureTime）が新しい順にソート。futureTimeが無い行は末尾に回す =====
		merged.sort((a, b) -> {
			Instant ta = parseFutureInstantOrNull(a);
			Instant tb = parseFutureInstantOrNull(b);
			if (ta == null && tb == null) {
				return 0;
			}
			if (ta == null) {
				return 1;
			}
			if (tb == null) {
				return -1;
			}
			return tb.compareTo(ta);
		});

		return java.util.Collections.unmodifiableList(merged);
	}

	// =========================================================
	// representative selection
	// =========================================================

	private static boolean shouldReplaceFuture(FutureMasterIngestSummaryDTO current,
			FuturesRepository.FutureMasterIngestRow candidate) {
		if (current == null) {
			return true;
		}

		// gameLink があるものを優先
		String curLink = trimToNull(current.getGameLink());
		String newLink = trimToNull(candidate.gameLink);
		if (curLink == null && newLink != null) {
			return true;
		}

		// ラウンド付きカテゴリを優先
		int curPriority = categoryPriority(current.getGameTeamCategory());
		int newPriority = categoryPriority(candidate.gameTeamCategory);
		if (newPriority > curPriority) {
			return true;
		}

		return false;
	}

	private static boolean shouldReplaceData(DataIngestSummaryDTO current,
			BookDataRepository.DataIngestRow candidate) {
		if (current == null) {
			return true;
		}

		// gameLink があるものを優先
		String curLink = trimToNull(current.getGameLink());
		String newLink = trimToNull(candidate.gameLink);
		if (curLink == null && newLink != null) {
			return true;
		}

		// ラウンド付きカテゴリを優先
		int curPriority = categoryPriority(current.getDataCategory());
		int newPriority = categoryPriority(candidate.dataCategory);
		if (newPriority > curPriority) {
			return true;
		}

		return false;
	}

	// =========================================================
	// groupKey
	// =========================================================

	private static String buildGroupKeyForData(BookDataRepository.DataIngestRow r) {
		String mid = trimToNull(r.matchId);
		if (mid != null) {
			return "MID:" + mid;
		}

		String extractedMid = extractMidOrNull(r.gameLink);
		if (extractedMid != null) {
			return "MID:" + extractedMid;
		}

		String league = normalizeLeagueIgnoringRound(r.dataCategory);
		String home = trimToNull(r.homeTeamName);
		String away = trimToNull(r.awayTeamName);

		if (league == null || home == null || away == null) {
			return null;
		}

		return "PAIR:" + league + "|" + home + "|" + away;
	}

	private static String buildGroupKeyForFuture(FuturesRepository.FutureMasterIngestRow r) {
		String mid = extractMidOrNull(r.gameLink);
		if (mid != null) {
			return "MID:" + mid;
		}

		String league = normalizeLeagueIgnoringRound(r.gameTeamCategory);
		String home = trimToNull(r.homeTeamName);
		String away = trimToNull(r.awayTeamName);

		if (league == null || home == null || away == null) {
			return null;
		}

		return "PAIR:" + league + "|" + home + "|" + away;
	}

	private static String normalizeLeagueIgnoringRound(String category) {
		String dc = trimToNull(category);
		if (dc == null)
			return null;

		int idx = dc.indexOf(" - ");
		if (idx < 0)
			return dc.trim();
		return dc.substring(0, idx).trim();
	}

	// =========================================================
	// matchKey helpers
	// =========================================================

	private static String pickDataMatchKey(String matchId, String gameId, String gameLink) {
		String mid = trimToNull(matchId);
		if (mid != null)
			return mid;

		String extracted = extractMidOrNull(gameLink);
		if (trimToNull(extracted) != null)
			return extracted;

		String gid = trimToNull(gameId);
		if (gid != null)
			return gid;

		return null;
	}

	private static String extractMidOrNull(String gameLink) {
		String gl = trimToNull(gameLink);
		if (gl == null)
			return null;

		var m = java.util.regex.Pattern
				.compile("[?&]mid=([A-Za-z0-9]+)")
				.matcher(gl);

		return m.find() ? m.group(1) : null;
	}

	/**
	 * row の futureTime を Instant にパースする。取得できない／パース失敗の場合は null を返す。
	 */
	/**
	 * シーズン期間の外か（2026-12-04 追加）。
	 * <ul>
	 *   <li>カテゴリ「国: リーグ …」の国とリーグ（完全一致、または「リーグ - …」）でシーズンの行を探す。
	 *       カテゴリに国が無い（「セリエ B」など）ときは、検索した国で探す。</li>
	 *   <li>シーズンの行が無い（カップ戦など）・試合の時刻が分からない → 外にしない（出す）。</li>
	 *   <li>シーズンの行があり、どの行の開始日〜終了日にも入らない → 外（出さない）。</li>
	 *   <li>試合の時刻: 試合予定があれば試合予定時間、無ければリアルタイムデータの最後の記録時刻。</li>
	 * </ul>
	 */
	static boolean isOutOfSeason(IngestedRowDTO row, Instant time, String searchCountry,
			List<FuturesRepository.SeasonRange> seasons) {
		if (time == null || seasons == null || seasons.isEmpty()) {
			return false;
		}
		String category = row.getData() != null && trimToNull(row.getData().getDataCategory()) != null
				? row.getData().getDataCategory()
				: (row.getFuture() != null ? row.getFuture().getGameTeamCategory() : null);
		category = trimToNull(category);
		if (category == null) {
			return false;
		}
		String country;
		String rest;
		int colon = category.indexOf(':');
		if (colon >= 0) {
			country = category.substring(0, colon).trim();
			rest = category.substring(colon + 1).trim();
		} else {
			country = trimToNull(searchCountry);
			rest = category;
		}
		if (country == null) {
			return false;
		}
		boolean found = false;
		for (FuturesRepository.SeasonRange s : seasons) {
			if (s.league == null || s.start == null || s.end == null || !country.equals(s.country)) {
				continue;
			}
			if (!(rest.equals(s.league) || rest.startsWith(s.league + " -"))) {
				continue;
			}
			found = true;
			if (!time.isBefore(s.start.toInstant()) && !time.isAfter(s.end.toInstant())) {
				return false;
			}
		}
		return found;
	}

	/**
	 * プレーオフなど、ラウンドの無い段階の試合か（2026-12-04 追加）。
	 * カテゴリのリーグの後ろに「 - 」があって「ラウンド」が無いもの（例: 「ブラジル: セリエ B - 昇格プレーオフ - 決勝」）。
	 * 「国: リーグ」だけ（ラウンドがまだ付いていない）は直す対象なので出す。
	 */
	static boolean isStageOnly(IngestedRowDTO row) {
		String category = row.getData() != null && trimToNull(row.getData().getDataCategory()) != null
				? row.getData().getDataCategory()
				: (row.getFuture() != null ? row.getFuture().getGameTeamCategory() : null);
		category = trimToNull(category);
		if (category == null) {
			return false;
		}
		int colon = category.indexOf(':');
		String rest = colon >= 0 ? category.substring(colon + 1) : category;
		return rest.contains(" - ") && !rest.contains("ラウンド");
	}

	private static Instant parseFutureInstantOrNull(IngestedRowDTO row) {
		String futureTime = (row.getFuture() != null) ? row.getFuture().getFutureTime() : null;
		if (futureTime == null || futureTime.isBlank()) {
			return null;
		}
		try {
			return OffsetDateTime.parse(futureTime).toInstant();
		} catch (DateTimeParseException e) {
			return null;
		}
	}

	/**
	 * まだ試合開始時刻を迎えていない（futureTime が現在時刻より未来の）行かどうかを判定する。
	 * Instant（絶対時刻）同士の比較のため、タイムゾーンの取り違えは発生しない。
	 * futureTime が取得できない場合は false（除外しない）とする。
	 */
	private static boolean isNotYetStarted(IngestedRowDTO row) {
		Instant matchInstant = parseFutureInstantOrNull(row);
		if (matchInstant == null) {
			return false;
		}
		return matchInstant.isAfter(Instant.now());
	}

	// =========================================================
	// utils
	// =========================================================

	private static String trimToNull(String s) {
		if (s == null)
			return null;
		String t = s.trim();
		return t.isBlank() ? null : t;
	}

	private static int categoryPriority(String category) {
		String dc = trimToNull(category);
		if (dc == null)
			return 0;
		boolean hasRound = dc.contains("ラウンド") || dc.contains("Round");
		return hasRound ? 2 : 1;
	}
}