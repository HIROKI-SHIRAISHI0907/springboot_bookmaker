package dev.batch.service;


import dev.db.common.support.LeagueNameAliasResolver;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import dev.batch.repository.bm.MatchSeasonBatchRepository;
import dev.batch.repository.bm.MatchSeasonBatchRepository.MatchSeasonRow;
import dev.batch.repository.bm.MatchSeasonBatchRepository.UnassignedMatch;
import dev.batch.repository.master.MatchSeasonMasterBatchRepository;
import dev.batch.repository.master.MatchSeasonMasterBatchRepository.FutureTimeRow;
import dev.batch.repository.master.MatchSeasonMasterBatchRepository.SeasonRow;

/**
 * 試合ごとのシーズンを決めて match_season に入れる（2026-12-04 追加。B008 の最後に呼ぶ）
 *
 * <ol>
 *   <li>まだシーズンが決まっていない試合を、新しい順に {@code b008.match-season.limit} 件まで取る。
 *       ふだんは直近 {@code b008.match-season.days}（14）日に記録した試合だけ見る。
 *       今ある試合は B008_MATCHSEASON_DAYS=0（全期間）・B008_MATCHSEASON_LIMIT を大きくして流して埋める。</li>
 *   <li>試合開始日時: 試合予定（future_master。試合ID 一致）の時刻 → 無ければ試合中に記録した最初の時刻。
 *       手動取得の行しか無い試合は試合の日が分からないので、シーズンは空（UNKNOWN）で入れる（1 日ごとに決め直す）。</li>
 *   <li>国・リーグ: カテゴリ「国: リーグ …」（リーグ名の別名はそろえる）。シーズン情報のリーグ（完全一致・「リーグ - …」。長いもの優先）に当てる。</li>
 *   <li>シーズン: シーズン情報の開始日を基準に、試合の日が「開始日の 1 日前」から 1 年ごとの何番目の区間に入るかで決め、
 *       season_year の年をその分ずらす（例: 開始 2026-02-14・season_year 2026 で、試合が 2025-08-01 → 2025）。
 *       シーズン情報には今のシーズンしか無いため、前のシーズンはこのずらしで表す（B013 の「何シーズン残すか」と同じ考え方）。</li>
 * </ol>
 * 失敗しても B008 は止めない（呼び出し側で握りつぶす）。
 */
@Service
public class MatchSeasonService {

	private static final Pattern YEAR = Pattern.compile("(\\d{4})");

	@Value("${b008.match-season.limit:3000}")
	private int limit;

	/** 見る範囲（直近の日数）。0 なら全期間（今ある試合を埋めるときに環境変数 B008_MATCHSEASON_DAYS=0 で 1 回流す） */
	@Value("${b008.match-season.days:14}")
	private int days;

	@Autowired
	private MatchSeasonBatchRepository bmRepository;

	@Autowired
	private MatchSeasonMasterBatchRepository masterRepository;

	@Autowired
	private LeagueNameAliasResolver leagueNameAliasResolver;

	/** 結果の件数 */
	public static class Result {
		public int target;
		public int assigned;
		public int unknown;

		@Override
		public String toString() {
			return "対象 " + target + " / 決定 " + assigned + " / 決められず " + unknown;
		}
	}

	public Result assignMissing() {
		Result res = new Result();
		List<UnassignedMatch> targets = bmRepository.findUnassigned(limit, days);
		res.target = targets.size();
		if (targets.isEmpty()) {
			return res;
		}

		// 試合予定の時刻（試合ID ごと）
		Map<String, String> futureTimes = new HashMap<>();
		List<String> mids = new ArrayList<>();
		for (UnassignedMatch t : targets) {
			mids.add(t.getMatchId());
		}
		for (int i = 0; i < mids.size(); i += 500) {
			for (FutureTimeRow r : masterRepository.findFutureTimes(mids.subList(i, Math.min(i + 500, mids.size())))) {
				if (r.getMid() != null && r.getFutureTime() != null) {
					futureTimes.put(r.getMid(), r.getFutureTime());
				}
			}
		}

		// 国 → シーズン（リーグ名の長い順）
		Map<String, List<SeasonRow>> seasonsByCountry = new HashMap<>();
		for (SeasonRow s : masterRepository.findSeasons()) {
			if (s.getCountry() != null && s.getLeague() != null && s.getStartDate() != null) {
				seasonsByCountry.computeIfAbsent(s.getCountry(), k -> new ArrayList<>()).add(s);
			}
		}
		for (List<SeasonRow> l : seasonsByCountry.values()) {
			l.sort(Comparator.comparingInt((SeasonRow s) -> s.getLeague().length()).reversed());
		}

		for (UnassignedMatch t : targets) {
			MatchSeasonRow row = new MatchSeasonRow();
			row.setMatchId(t.getMatchId());

			String time = futureTimes.get(t.getMatchId());
			String source = "FUTURE";
			if (time == null) {
				time = t.getFirstLive();
				source = "RECORD";
			}

			String category = leagueNameAliasResolver.apply(t.getCategory());
			SeasonRow season = null;
			if (category != null) {
				String c = category.trim();
				int colon = c.indexOf(':');
				if (colon > 0) {
					String country = c.substring(0, colon).trim();
					String rest = c.substring(colon + 1).trim();
					for (SeasonRow s : seasonsByCountry.getOrDefault(country, List.of())) {
						if (rest.equals(s.getLeague()) || rest.startsWith(s.getLeague() + " -")) {
							season = s;
							break;
						}
					}
					row.setCountry(country);
					int dash = rest.indexOf(" - ");
					row.setLeague(season != null ? season.getLeague() : (dash >= 0 ? rest.substring(0, dash) : rest).trim());
				}
			}

			if (time == null || season == null) {
				row.setSource("UNKNOWN");
				row.setMatchTime(time);
				res.unknown++;
			} else {
				row.setMatchTime(time);
				row.setSource(source);
				row.setSeasonYear(seasonYearOf(season, LocalDate.parse(time.substring(0, 10))));
				res.assigned++;
			}
			bmRepository.upsert(row);
		}
		return res;
	}

	/**
	 * 試合の日のシーズン。開始日の 1 日前から 1 年ごとの区間で何番目かを数え、season_year の年をずらす。
	 */
	static String seasonYearOf(SeasonRow s, LocalDate matchDate) {
		LocalDate start = LocalDate.parse(s.getStartDate()).minusDays(1);
		int k = 0;
		while (matchDate.isBefore(start.plusYears(k)) && k > -20) {
			k--;
		}
		while (!matchDate.isBefore(start.plusYears(k + 1)) && k < 20) {
			k++;
		}
		String label = s.getSeasonYear();
		if (label == null || label.isBlank()) {
			return String.valueOf(start.plusDays(1).getYear() + k);
		}
		if (k == 0) {
			return label;
		}
		Matcher m = YEAR.matcher(label);
		StringBuilder sb = new StringBuilder();
		while (m.find()) {
			m.appendReplacement(sb, String.valueOf(Integer.parseInt(m.group(1)) + k));
		}
		m.appendTail(sb);
		return sb.toString();
	}
}
