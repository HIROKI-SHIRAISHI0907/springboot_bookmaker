package dev.web.api.upcomingDetail.extraStats;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import org.springframework.stereotype.Service;

import dev.web.api.upcomingDetail.extraStats.UpcomingExtraStatsDtos.ExtraStatsResponse;
import dev.web.api.upcomingDetail.extraStats.UpcomingExtraStatsDtos.RecordRow;
import dev.web.api.upcomingDetail.extraStats.UpcomingExtraStatsDtos.RedCardStats;
import dev.web.api.upcomingDetail.extraStats.UpcomingExtraStatsDtos.SegmentStats;
import dev.web.api.upcomingDetail.extraStats.UpcomingExtraStatsDtos.StatLine;
import dev.web.api.upcomingDetail.extraStats.UpcomingExtraStatsDtos.TeamExtraStats;
import dev.web.api.upcomingDetail.extraStats.UpcomingExtraStatsRepository.EndRow;
import dev.web.api.upcomingDetail.extraStats.UpcomingExtraStatsRepository.FinalRow;
import dev.web.api.upcomingDetail.extraStats.UpcomingExtraStatsRepository.Location;
import dev.web.api.upcomingDetail.extraStats.UpcomingExtraStatsRepository.SegmentRow;
import dev.web.api.upcomingDetail.extraStats.UpcomingExtraStatsRepository.SnapshotRow;
import dev.web.api.upcomingDetail.upcomingDetailDTO.TeamBadgeDTO;
import lombok.extern.slf4j.Slf4j;

/**
 * 試合予定の詳細の追加の統計（GET /v1/api/upcoming-detail/extra-stats。2026-12-13 追加・同日 順位とアイコンを追加）
 *
 * <p>元データの決め方（2026-12-13 追加。リーグごと。毎回判定するので、統計が消えれば終了済に戻る）</p>
 * <ul>
 *   <li>試合のリーグに統計 CSV から作った統計（team_match_final_stats）があれば統計だけを使う（終了済の試合からは作らない）。
 *       チームの最新シーズンで集計し、同じリーグ・シーズンの全チームを同じように集計して順位を出す。</li>
 *   <li>統計が無ければ終了済の試合（static_data）から作る。試合の一覧は順位表と同じ（StaticOverviewSource）、
 *       最終の数値は「終了済」の行、時間帯はリアルタイムの各行のスコア・カードの増えた時刻から作る（BM_M004 と同じ区切り）。</li>
 *   <li>どちらにもチームが無ければ、チームの最新の統計（別のリーグ）を使う。</li>
 * </ul>
 * <ul>
 *   <li>時間帯別の得点・失点・イエローカード: team_time_segment_stats の 11 区分。前半（0-10〜41-45）・後半（46-50〜AT）の合計も。</li>
 *   <li>イエローカード: team_match_final_stats の yellow_card / opposite_yellow_card。</li>
 *   <li>退場者が出た試合: red_card / opposite_red_card が 1 以上の試合の勝敗・得失点。
 *       時間帯別のデータがあれば、最初に退場が出た時間帯より後の得点・失点も（退場が出た時間帯の中は数えない）。</li>
 *   <li>移動距離別の成績（アウェー時）: 本拠地（team_location_master）どうしの直線距離で 4 区分。</li>
 *   <li>天気別の成績: weather（空は「不明」）。</li>
 *   <li>順位: 1 試合平均で比べる（得点・イエロー: 多い順 / 失点: 少ない順 / 状況別の成績: 勝ち点の多い順）。同じ値は同じ順位。</li>
 *   <li>アイコン: 上り調子・下り調子、立ち上がり・終盤の強さ、前半型・後半型、カードの多さ、退場時の成績、今回の距離の遠征成績。</li>
 * </ul>
 */
@Slf4j
@Service
public class UpcomingExtraStatsService {

	/** 移動距離の区分（上限 km。最後は上限なし） */
	static final int[] DISTANCE_LIMITS = { 100, 300, 600 };
	static final String[] DISTANCE_BANDS = { "NEAR", "MID", "FAR", "VERY_FAR" };
	static final String[] DISTANCE_LABELS = { "100km 未満", "100〜300km", "300〜600km", "600km 以上" };

	/** 前半の時間帯（segment_order は 0 始まりなので名前で判定する） */
	static final Set<String> FIRST_HALF = Set.of("0-10", "11-20", "21-30", "31-40", "41-45");
	/** 立ち上がり・終盤の時間帯（アイコン用） */
	static final Set<String> EARLY = Set.of("0-10", "11-20");
	static final Set<String> LATE = Set.of("71-80", "81-90", "AT");

	/** アイコンの基準 */
	static final int TOP = 3;
	static final int FORM_GAMES = 5;
	static final int FORM_MIN_GAMES = 8;
	static final double FORM_DIFF = 0.6;
	static final int HALF_MIN_GOALS = 8;
	static final double HALF_SHARE = 0.65;
	static final int SITUATION_MIN_GAMES = 2;
	static final int TRAVEL_MIN_GAMES = 3;

	/** 時間帯（BM_M004 と同じ 11 区分） */
	static final String[] SEGMENT_NAMES = { "0-10", "11-20", "21-30", "31-40", "41-45", "46-50", "51-60", "61-70", "71-80", "81-90", "AT" };

	/** 元データ */
	static final String SOURCE_STATS = "STATS";
	static final String SOURCE_FINISHED = "FINISHED";

	private final UpcomingExtraStatsRepository repository;

	public UpcomingExtraStatsService(UpcomingExtraStatsRepository repository) {
		this.repository = repository;
	}

	public ExtraStatsResponse get(String country, String league, String home, String away) {
		String h = trimToNull(home);
		String a = trimToNull(away);
		if (h == null || a == null) {
			throw new IllegalArgumentException("home と away を指定してください。");
		}
		String c = trimToNull(country);
		if ("その他".equals(c)) {
			c = null;
		}
		String l = trimToNull(league);

		Map<String, LeagueData> leagues = new HashMap<>();
		Map<String, Location> loc = new HashMap<>();
		TeamExtraStats hs = teamStats(h, c, l, leagues, loc);
		TeamExtraStats as = teamStats(a, c, l, leagues, loc);

		ExtraStatsResponse res = new ExtraStatsResponse();
		Location lh = loc.get(norm(h));
		Location la = loc.get(norm(a));
		if (lh != null && la != null) {
			int km = (int) Math.round(distanceKm(lh, la));
			res.setTravelKm(km);
			res.setTravelBand(DISTANCE_BANDS[bandIndex(km)]);
			travelBadge(as, res.getTravelBand(), km);
		}
		res.setHome(hs);
		res.setAway(as);
		return res;
	}

	/** 1 チーム分（リーグの全チームを集計して順位を付ける） */
	private TeamExtraStats teamStats(String team, String country, String league,
			Map<String, LeagueData> leagues, Map<String, Location> loc) {
		TeamExtraStats empty = new TeamExtraStats();
		empty.setTeam(team);
		try {
			if (country != null && league != null) {
				if (repository.hasLeagueStats(country, league)) {
					// 統計 CSV から作った統計があるリーグは、統計だけを使う
					String[] s = repository.findSeason(team, country, league);
					if (s != null) {
						TeamExtraStats d = statsLeague(s, leagues, loc).stats.get(norm(team));
						if (d != null) {
							return d;
						}
					}
				} else {
					// 統計が無いリーグは、終了済の試合から作る
					TeamExtraStats d = finishedLeague(country, league, leagues, loc).stats.get(norm(team));
					if (d != null) {
						return d;
					}
				}
			}
			// 試合のリーグに無い（カップ戦など）→ チームの最新の統計
			String[] s = repository.findSeason(team, null, null);
			if (s == null) {
				return empty;
			}
			TeamExtraStats d = statsLeague(s, leagues, loc).stats.get(norm(team));
			if (d == null) {
				return empty;
			}
			d.setOtherLeague(league == null || country == null
					|| !norm(s[1]).equals(norm(country)) || !norm(s[2]).equals(norm(league)));
			return d;
		} catch (Exception e) {
			log.warn("[UpcomingExtraStats] 統計を取れませんでした team={} e={}", team, e.toString());
			return empty;
		}
	}

	/** 統計（STATS）のリーグ・シーズン */
	private LeagueData statsLeague(String[] s, Map<String, LeagueData> leagues, Map<String, Location> loc) {
		String key = SOURCE_STATS + "\t" + s[0] + "\t" + s[1] + "\t" + s[2];
		LeagueData ld = leagues.get(key);
		if (ld == null) {
			ld = new LeagueData(SOURCE_STATS, s[0], s[1], s[2], repository.findLeagueFinals(s[0], s[1], s[2]),
					repository.findLeagueSegments(s[0], s[1], s[2]));
			loadLocations(ld, loc);
			ld.build(loc);
			leagues.put(key, ld);
		}
		return ld;
	}

	/** 終了済の試合（FINISHED）のリーグ */
	private LeagueData finishedLeague(String country, String league, Map<String, LeagueData> leagues, Map<String, Location> loc) {
		String key = SOURCE_FINISHED + "\t" + country + "\t" + league;
		LeagueData ld = leagues.get(key);
		if (ld == null) {
			List<FinalRow> finals = repository.findFinishedMatches(country, league);
			Set<String> ids = new LinkedHashSet<>();
			for (FinalRow f : finals) {
				if (f.matchId != null && !f.matchId.isBlank()) {
					ids.add(f.matchId.trim());
				}
			}
			applyEndRows(finals, repository.findFinishedEndRows(ids));
			List<SegmentRow> segs = segmentsFromSnapshots(repository.findFinishedSnapshots(ids));
			ld = new LeagueData(SOURCE_FINISHED, null, country, league, finals, segs);
			loadLocations(ld, loc);
			ld.build(loc);
			leagues.put(key, ld);
		}
		return ld;
	}

	private void loadLocations(LeagueData ld, Map<String, Location> loc) {
		try {
			for (Location x : repository.findLocations(ld.teams())) {
				loc.putIfAbsent(norm(x.team), x);
			}
		} catch (Exception e) {
			log.warn("[UpcomingExtraStats] 本拠地を取れませんでした e={}", e.toString());
		}
	}

	/** 終了済の行の数値を、チーム視点の行に入れる（EndRow.h / a の並びは Repository の説明どおり） */
	static void applyEndRows(List<FinalRow> finals, List<EndRow> ends) {
		Map<String, EndRow> byId = new HashMap<>();
		for (EndRow e : ends) {
			if (e.matchId != null) {
				byId.put(e.matchId.trim(), e);
			}
		}
		for (FinalRow f : finals) {
			EndRow e = f.matchId == null ? null : byId.get(f.matchId.trim());
			if (e == null) {
				continue;
			}
			boolean home = "H".equals(f.ha);
			Double[] me = home ? e.h : e.a;
			Double[] op = home ? e.a : e.h;
			f.yellow = me[0] == null ? 0 : (int) Math.round(me[0]);
			f.oppositeYellow = op[0] == null ? 0 : (int) Math.round(op[0]);
			f.redCard = me[1] == null ? 0 : (int) Math.round(me[1]);
			f.oppositeRedCard = op[1] == null ? 0 : (int) Math.round(op[1]);
			f.exp = me[2];
			f.oppExp = op[2];
			f.possession = me[3];
			f.oppPossession = op[3];
			f.shots = me[4];
			f.oppShots = op[4];
			f.shotsOn = me[5];
			f.oppShotsOn = op[5];
			f.bigChance = me[6];
			f.oppBigChance = op[6];
			f.corner = me[7];
			f.oppCorner = op[7];
			f.foul = me[8];
			f.oppFoul = op[8];
			f.offside = me.length > 9 ? me[9] : null;
			f.oppOffside = op.length > 9 ? op[9] : null;
			f.weather = e.weather;
		}
	}

	/** 時刻の文字 → 時間帯（0〜10。読めなければ null）。BM_M004 と同じ考え方 */
	static Integer segmentIndex(String times) {
		if (times == null) {
			return null;
		}
		String t = Normalizer.normalize(times.trim(), Normalizer.Form.NFKC);
		if (t.equals("ハーフタイム") || t.equals("第一ハーフ")) {
			return 4;
		}
		if (t.equals("終了済")) {
			return 10;
		}
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(\\d+)\\s*(?:\\+\\s*(\\d+))?").matcher(t);
		if (!m.find()) {
			return null;
		}
		int min = Integer.parseInt(m.group(1));
		boolean plus = m.group(2) != null;
		if (min == 45 && plus) {
			return 4;
		}
		if ((min == 90 && plus) || min > 90) {
			return 10;
		}
		int[] ends = { 10, 20, 30, 40, 45, 50, 60, 70, 80, 90 };
		for (int i = 0; i < ends.length; i++) {
			if (min <= ends[i]) {
				return i;
			}
		}
		return 10;
	}

	/**
	 * 終了済の試合のリアルタイムの行 → 時間帯別の行（チーム視点で 1 試合 2 × 11 行）。
	 * 行の順にスコア・カードの累計の最大を見て、増えた分をその行の時間帯に入れる。時刻が読める行が 2 行未満の試合は作らない。
	 */
	static List<SegmentRow> segmentsFromSnapshots(List<SnapshotRow> rows) {
		Map<String, List<SnapshotRow>> byMatch = new LinkedHashMap<>();
		for (SnapshotRow r : rows) {
			if (r.matchId != null) {
				byMatch.computeIfAbsent(r.matchId.trim(), k -> new ArrayList<>()).add(r);
			}
		}
		List<SegmentRow> out = new ArrayList<>();
		for (Map.Entry<String, List<SnapshotRow>> e : byMatch.entrySet()) {
			int[][] add = new int[11][6]; // hs, as, hy, ay, hr, ar
			int[] max = new int[6];
			int readable = 0;
			String home = null;
			String away = null;
			for (SnapshotRow r : e.getValue()) {
				Integer seg = segmentIndex(r.times);
				if (seg == null) {
					continue;
				}
				readable++;
				if (r.home != null) {
					home = r.home.trim();
				}
				if (r.away != null) {
					away = r.away.trim();
				}
				Integer[] v = { r.homeScore, r.awayScore, r.homeYellow, r.awayYellow, r.homeRed, r.awayRed };
				for (int k = 0; k < 6; k++) {
					if (v[k] != null && v[k] > max[k]) {
						add[seg][k] += v[k] - max[k];
						max[k] = v[k];
					}
				}
			}
			if (readable < 2 || home == null || away == null) {
				continue;
			}
			for (int seg = 0; seg < 11; seg++) {
				out.add(seg(e.getKey(), home, away, "H", seg, add[seg][0], add[seg][1], add[seg][4], add[seg][2]));
				out.add(seg(e.getKey(), away, home, "A", seg, add[seg][1], add[seg][0], add[seg][5], add[seg][3]));
			}
		}
		return out;
	}

	private static SegmentRow seg(String mid, String team, String opp, String ha, int order, int gf, int ga, int red, int yellow) {
		SegmentRow r = new SegmentRow();
		r.matchId = mid;
		r.team = team;
		r.opponent = opp;
		r.ha = ha;
		r.order = order;
		r.segment = SEGMENT_NAMES[order];
		r.goalFor = gf;
		r.goalAgainst = ga;
		r.redCard = red;
		r.yellowCard = yellow;
		return r;
	}

	// =========================================================
	// リーグ全体
	// =========================================================

	/** リーグ・シーズンの全チームの集計と順位 */
	static final class LeagueData {
		final String source;
		final String season;
		final String country;
		final String league;
		final List<FinalRow> finals;
		final List<SegmentRow> segments;
		/** norm(チーム) → 集計 */
		final Map<String, TeamExtraStats> stats = new LinkedHashMap<>();

		LeagueData(String source, String season, String country, String league, List<FinalRow> finals, List<SegmentRow> segments) {
			this.source = source;
			this.season = season;
			this.country = country;
			this.league = league;
			this.finals = finals;
			this.segments = segments;
		}

		Set<String> teams() {
			Set<String> t = new LinkedHashSet<>();
			for (FinalRow f : finals) {
				if (f.team != null) {
					t.add(f.team);
				}
				if (f.versus != null) {
					t.add(f.versus);
				}
			}
			return t;
		}

		void build(Map<String, Location> loc) {
			Map<String, List<FinalRow>> byTeam = new LinkedHashMap<>();
			Map<String, String> names = new LinkedHashMap<>();
			for (FinalRow f : finals) {
				if (f.team == null) {
					continue;
				}
				byTeam.computeIfAbsent(norm(f.team), k -> new ArrayList<>()).add(f);
				names.putIfAbsent(norm(f.team), f.team);
			}
			Map<String, List<SegmentRow>> segByTeam = new HashMap<>();
			for (SegmentRow r : segments) {
				segByTeam.computeIfAbsent(norm(r.team), k -> new ArrayList<>()).add(r);
				segByTeam.computeIfAbsent(norm(r.opponent), k -> new ArrayList<>()).add(r);
			}
			for (Map.Entry<String, List<FinalRow>> e : byTeam.entrySet()) {
				TeamCalc t = new TeamCalc(names.get(e.getKey()), e.getValue(),
						segByTeam.getOrDefault(e.getKey(), new ArrayList<>()));
				TeamExtraStats d = t.build(loc);
				d.setSeason(season);
				d.setSource(source);
				d.setCountry(country);
				d.setLeague(league);
				d.setLeagueTeams(byTeam.size());
				stats.put(e.getKey(), d);
			}
			rank();
			for (TeamExtraStats d : stats.values()) {
				badges(d);
			}
		}

		/** 順位（1 試合平均で比べる） */
		private void rank() {
			List<TeamExtraStats> all = new ArrayList<>(stats.values());
			ranks(all, d -> d.getPpg(), true, (d, r) -> d.setPpgRank(r));
			ranks(all, d -> per(d.getFirstHalfFor(), d.getSegmentGames()), true, (d, r) -> d.setFirstHalfForRank(r));
			ranks(all, d -> per(d.getFirstHalfAgainst(), d.getSegmentGames()), false, (d, r) -> d.setFirstHalfAgainstRank(r));
			ranks(all, d -> per(d.getSecondHalfFor(), d.getSegmentGames()), true, (d, r) -> d.setSecondHalfForRank(r));
			ranks(all, d -> per(d.getSecondHalfAgainst(), d.getSegmentGames()), false, (d, r) -> d.setSecondHalfAgainstRank(r));
			ranks(all, d -> per(d.getYellow(), d.getGames()), true, (d, r) -> d.setYellowRank(r));
			ranks(all, d -> per(d.getOppYellow(), d.getGames()), true, (d, r) -> d.setOppYellowRank(r));
			// 時間帯ごと
			Set<Integer> orders = new LinkedHashSet<>();
			for (TeamExtraStats d : all) {
				for (SegmentStats s : d.getSegments()) {
					orders.add(s.getOrder());
				}
			}
			for (Integer o : orders) {
				// TeamExtraStats は @Data（中身で hashCode が変わる）なので、同じオブジェクトかで引く
				Map<TeamExtraStats, SegmentStats> m = new IdentityHashMap<>();
				for (TeamExtraStats d : all) {
					for (SegmentStats s : d.getSegments()) {
						if (s.getOrder() == o) {
							m.put(d, s);
						}
					}
				}
				List<TeamExtraStats> ts = new ArrayList<>(m.keySet());
				ranks(ts, d -> per(m.get(d).getGoalsFor(), d.getSegmentGames()), true, (d, r) -> m.get(d).setGoalsForRank(r));
				ranks(ts, d -> per(m.get(d).getGoalsAgainst(), d.getSegmentGames()), false, (d, r) -> m.get(d).setGoalsAgainstRank(r));
				ranks(ts, d -> per(m.get(d).getYellow(), d.getSegmentGames()), true, (d, r) -> m.get(d).setYellowRank(r));
			}
			// 状況別の成績（その状況の試合があるチームの中で、勝ち点の多い順）
			situationRank(all, d -> d.getOwnRed());
			situationRank(all, d -> d.getOppRed());
			rowRank(all, TeamExtraStats::getDistance);
			rowRank(all, TeamExtraStats::getWeather);
			rowRank(all, TeamExtraStats::getFlow);
			ranks(all, d -> d.getFlowGames() > 0 ? (double) d.getComebackWins() / d.getFlowGames() : null, true, (d, r) -> d.setComebackWinsRank(r));
			ranks(all, d -> d.getFlowGames() > 0 ? (double) d.getLeadsLost() / d.getFlowGames() : null, false, (d, r) -> d.setLeadsLostRank(r));
			// スタッツ（自チーム: 多い順 / 相手: 少ない順）
			Map<String, Map<TeamExtraStats, StatLine>> byKey = new LinkedHashMap<>();
			for (TeamExtraStats d : all) {
				for (StatLine l : d.getStatLines()) {
					if (l.getGames() > 0) {
						byKey.computeIfAbsent(l.getKey(), k -> new IdentityHashMap<>()).put(d, l);
					}
				}
			}
			for (Map<TeamExtraStats, StatLine> m : byKey.values()) {
				List<TeamExtraStats> ts = new ArrayList<>(m.keySet());
				ranks(ts, d -> m.get(d).getForValue(), true, (d, r) -> m.get(d).setForRank(r));
				ranks(ts, d -> m.get(d).getAgainstValue(), false, (d, r) -> m.get(d).setAgainstRank(r));
			}
		}

		private static void situationRank(List<TeamExtraStats> all, Function<TeamExtraStats, RedCardStats> get) {
			List<TeamExtraStats> ts = new ArrayList<>();
			for (TeamExtraStats d : all) {
				if (get.apply(d) != null && get.apply(d).getGames() > 0) {
					ts.add(d);
				}
			}
			ranks(ts, d -> ppg(get.apply(d).getWin(), get.apply(d).getDraw(), get.apply(d).getGames()), true, (d, r) -> {
				get.apply(d).setRank(r);
				get.apply(d).setRankOf(ts.size());
			});
		}

		private static void rowRank(List<TeamExtraStats> all, Function<TeamExtraStats, List<RecordRow>> get) {
			Map<String, Map<TeamExtraStats, RecordRow>> byBand = new LinkedHashMap<>();
			for (TeamExtraStats d : all) {
				for (RecordRow r : get.apply(d)) {
					if (r.getGames() > 0) {
						byBand.computeIfAbsent(r.getBand(), k -> new IdentityHashMap<>()).put(d, r);
					}
				}
			}
			for (Map<TeamExtraStats, RecordRow> m : byBand.values()) {
				List<TeamExtraStats> ts = new ArrayList<>(m.keySet());
				ranks(ts, d -> ppg(m.get(d).getWin(), m.get(d).getDraw(), m.get(d).getGames()), true, (d, r) -> {
					m.get(d).setRank(r);
					m.get(d).setRankOf(ts.size());
				});
			}
		}

		/** 順位を付ける（値が null のチームは順位なし。同じ値は同じ順位） */
		static void ranks(List<TeamExtraStats> teams, Function<TeamExtraStats, Double> value, boolean higherIsBetter,
				java.util.function.BiConsumer<TeamExtraStats, Integer> set) {
			List<TeamExtraStats> ok = new ArrayList<>();
			for (TeamExtraStats t : teams) {
				if (value.apply(t) != null) {
					ok.add(t);
				}
			}
			Comparator<TeamExtraStats> cmp = Comparator.comparing(value::apply);
			ok.sort(higherIsBetter ? cmp.reversed() : cmp);
			Double prev = null;
			int rank = 0;
			for (int i = 0; i < ok.size(); i++) {
				Double v = value.apply(ok.get(i));
				if (prev == null || Math.abs(v - prev) > 1e-9) {
					rank = i + 1;
					prev = v;
				}
				set.accept(ok.get(i), rank);
			}
		}

		// ---------------------------------------------------------
		// アイコン
		// ---------------------------------------------------------

		private void badges(TeamExtraStats d) {
			int n = d.getLeagueTeams();
			List<TeamBadgeDTO> b = d.getBadges();
			// 上り調子・下り調子（直近 5 試合の勝ち点 / 今季）
			TeamCalc.Form f = TeamCalc.form(finalsOf(d.getTeam()));
			if (f != null && d.getGames() >= FORM_MIN_GAMES && d.getPpg() != null) {
				double diff = f.ppg - d.getPpg();
				String detail = String.format("直近%d試合の勝ち点 %.2f/試合（今季 %.2f/試合）", f.games, f.ppg, d.getPpg());
				if (diff >= FORM_DIFF) {
					b.add(new TeamBadgeDTO("FORM_UP", "上り調子", "GOOD", "流れ", detail));
				} else if (diff <= -FORM_DIFF) {
					b.add(new TeamBadgeDTO("FORM_DOWN", "下り調子", "BAD", "流れ", detail));
				}
			}
			if (d.getSegmentGames() > 0) {
				int[] early = sum(d, EARLY);
				int[] late = sum(d, LATE);
				Integer earlyForRank = setRank(d, EARLY, true);
				Integer earlyAgainstRank = setRank(d, EARLY, false);
				Integer lateForRank = setRank(d, LATE, true);
				Integer lateAgainstRank = setRank(d, LATE, false);
				if (earlyForRank != null && earlyForRank <= TOP) {
					b.add(new TeamBadgeDTO("EARLY_GOALS", "立ち上がりに強い", "GOOD", "時間帯",
							"0〜20分の得点 " + early[0] + "（リーグ" + earlyForRank + "位）"));
				}
				if (earlyAgainstRank != null && earlyAgainstRank > n - TOP && n > TOP * 2) {
					b.add(new TeamBadgeDTO("EARLY_CONCEDE", "立ち上がりに失点が多い", "BAD", "時間帯",
							"0〜20分の失点 " + early[1] + "（少ない順でリーグ" + earlyAgainstRank + "位）"));
				}
				if (lateForRank != null && lateForRank <= TOP) {
					b.add(new TeamBadgeDTO("LATE_GOALS", "終盤に強い", "GOOD", "時間帯",
							"71分以降の得点 " + late[0] + "（リーグ" + lateForRank + "位）"));
				}
				if (lateAgainstRank != null && lateAgainstRank > n - TOP && n > TOP * 2) {
					b.add(new TeamBadgeDTO("LATE_CONCEDE", "終盤に失点が多い", "BAD", "時間帯",
							"71分以降の失点 " + late[1] + "（少ない順でリーグ" + lateAgainstRank + "位）"));
				}
				int goals = d.getFirstHalfFor() + d.getSecondHalfFor();
				if (goals >= HALF_MIN_GOALS) {
					double second = (double) d.getSecondHalfFor() / goals;
					if (second >= HALF_SHARE) {
						b.add(new TeamBadgeDTO("SECOND_HALF_TEAM", "後半型", "INFO", "時間帯",
								String.format("得点の %d%% が後半（%d / %d）", Math.round(second * 100), d.getSecondHalfFor(), goals)));
					} else if (1 - second >= HALF_SHARE) {
						b.add(new TeamBadgeDTO("FIRST_HALF_TEAM", "前半型", "INFO", "時間帯",
								String.format("得点の %d%% が前半（%d / %d）", Math.round((1 - second) * 100), d.getFirstHalfFor(), goals)));
					}
				}
			}
			if (d.getYellowRank() != null && d.getGames() > 0) {
				String per = String.format("イエローカード %.2f 枚/試合", (double) d.getYellow() / d.getGames());
				if (d.getYellowRank() <= TOP) {
					b.add(new TeamBadgeDTO("MANY_CARDS", "カードが多い", "BAD", "規律", per + "（多い順でリーグ" + d.getYellowRank() + "位）"));
				} else if (d.getYellowRank() > n - TOP && n > TOP * 2) {
					b.add(new TeamBadgeDTO("FEW_CARDS", "カードが少ない", "GOOD", "規律", per + "（多い順でリーグ" + d.getYellowRank() + "位）"));
				}
			}
			// 試合の流れ
			for (RecordRow r : d.getFlow()) {
				if ("SCORED_FIRST".equals(r.getBand()) && r.getGames() >= TRAVEL_MIN_GAMES && r.getGames() == r.getWin()) {
					b.add(new TeamBadgeDTO("SCORED_FIRST_ALL_WIN", "先制すれば勝つ", "GOOD", "流れ",
							String.format("先制した %d試合 %d勝%d分%d敗", r.getGames(), r.getWin(), r.getDraw(), r.getLose())));
				} else if ("SCORED_FIRST".equals(r.getBand()) && r.getGames() >= TRAVEL_MIN_GAMES && r.getLose() == 0) {
					b.add(new TeamBadgeDTO("SCORED_FIRST_UNBEATEN", "先制すれば負けない", "GOOD", "流れ",
							String.format("先制した %d試合 %d勝%d分%d敗", r.getGames(), r.getWin(), r.getDraw(), r.getLose())));
				}
			}
			if (d.getComebackWinsRank() != null && d.getComebackWinsRank() <= TOP && d.getComebackWins() >= 2) {
				b.add(new TeamBadgeDTO("COMEBACK", "逆転勝ちが多い", "GOOD", "流れ",
						"逆転勝ち " + d.getComebackWins() + "試合（リーグ" + d.getComebackWinsRank() + "位）"));
			}
			if (d.getLeadsLostRank() != null && d.getLeadsLostRank() > n - TOP && n > TOP * 2 && d.getLeadsLost() >= 2) {
				b.add(new TeamBadgeDTO("LEAD_LOST", "リードを守れない", "BAD", "流れ",
						"リードしたのに勝てなかった " + d.getLeadsLost() + "試合（少ない順でリーグ" + d.getLeadsLostRank() + "位）"));
			}
			// 決定力（得点 / 期待値）
			for (StatLine l : d.getStatLines()) {
				if ("exp".equals(l.getKey()) && l.getGames() >= FORM_MIN_GAMES && l.getForValue() != null && l.getForValue() > 0) {
					double gpg = 0;
					int g = 0;
					for (FinalRow fr : finalsOf(d.getTeam())) {
						if (fr.exp != null) {
							gpg += fr.goalsFor;
							g++;
						}
					}
					double ratio = g > 0 ? (gpg / g) / l.getForValue() : 0;
					String detail = String.format("得点 %.2f/試合・期待値 %.2f/試合", g > 0 ? gpg / g : 0, l.getForValue());
					if (ratio >= 1.25) {
						b.add(new TeamBadgeDTO("CLINICAL", "決定力が高い", "GOOD", "スタイル", detail));
					} else if (ratio <= 0.75) {
						b.add(new TeamBadgeDTO("WASTEFUL", "決定力に課題", "BAD", "スタイル", detail));
					}
				}
			}
			RedCardStats own = d.getOwnRed();
			if (own != null && own.getGames() >= SITUATION_MIN_GAMES) {
				double p = ppg(own.getWin(), own.getDraw(), own.getGames());
				if (p >= 1.5) {
					b.add(new TeamBadgeDTO("RED_RESILIENT", "退場者が出ても粘る", "GOOD", "状況",
							String.format("自チームに退場者 %d試合 %d勝%d分%d敗", own.getGames(), own.getWin(), own.getDraw(), own.getLose())));
				}
			}
			RedCardStats opp = d.getOppRed();
			if (opp != null && opp.getGames() >= SITUATION_MIN_GAMES) {
				double p = ppg(opp.getWin(), opp.getDraw(), opp.getGames());
				String detail = String.format("相手に退場者 %d試合 %d勝%d分%d敗", opp.getGames(), opp.getWin(), opp.getDraw(), opp.getLose());
				if (p >= 2.0) {
					b.add(new TeamBadgeDTO("OPP_RED_EXPLOIT", "数的優位を活かす", "GOOD", "状況", detail));
				} else if (p <= 1.0) {
					b.add(new TeamBadgeDTO("OPP_RED_WASTE", "数的優位を活かせない", "BAD", "状況", detail));
				}
			}
		}

		private List<FinalRow> finalsOf(String team) {
			List<FinalRow> out = new ArrayList<>();
			for (FinalRow f : finals) {
				if (norm(f.team).equals(norm(team))) {
					out.add(f);
				}
			}
			return out;
		}

		/** 区分の合計 {得点, 失点} */
		private static int[] sum(TeamExtraStats d, Set<String> segs) {
			int[] s = new int[2];
			for (SegmentStats x : d.getSegments()) {
				if (segs.contains(x.getSegment())) {
					s[0] += x.getGoalsFor();
					s[1] += x.getGoalsAgainst();
				}
			}
			return s;
		}

		/** 区分の合計（1 試合平均）でのリーグ順位（得点: 多い順 / 失点: 少ない順） */
		private Integer setRank(TeamExtraStats me, Set<String> segs, boolean goalsFor) {
			List<TeamExtraStats> all = new ArrayList<>();
			for (TeamExtraStats d : stats.values()) {
				if (d.getSegmentGames() > 0) {
					all.add(d);
				}
			}
			Map<TeamExtraStats, Integer> r = new IdentityHashMap<>();
			ranks(all, d -> per(sum(d, segs)[goalsFor ? 0 : 1], d.getSegmentGames()), goalsFor, r::put);
			return r.get(me);
		}
	}

	/** 今回の移動距離の区分の遠征成績（アウェーチームのアイコン） */
	static void travelBadge(TeamExtraStats away, String band, int km) {
		if (away == null || band == null) {
			return;
		}
		for (RecordRow r : away.getDistance()) {
			if (band.equals(r.getBand()) && r.getGames() >= TRAVEL_MIN_GAMES) {
				double p = ppg(r.getWin(), r.getDraw(), r.getGames());
				String detail = String.format("今回 約%dkm。%s のアウェー %d試合 %d勝%d分%d敗", km, r.getLabel(), r.getGames(), r.getWin(), r.getDraw(), r.getLose());
				if (p >= 1.8) {
					away.getBadges().add(new TeamBadgeDTO("TRAVEL_STRONG", "この距離の遠征に強い", "GOOD", "遠征", detail));
				} else if (p <= 0.8) {
					away.getBadges().add(new TeamBadgeDTO("TRAVEL_WEAK", "この距離の遠征に弱い", "BAD", "遠征", detail));
				}
			}
		}
	}

	// =========================================================
	// 1 チーム分
	// =========================================================

	static final class TeamCalc {
		final String team;
		final List<FinalRow> finals;
		/** 自チームの行と、相手から見た行（相手の退場の時間帯を知るため） */
		final List<SegmentRow> segments;

		TeamCalc(String team, List<FinalRow> finals, List<SegmentRow> segments) {
			this.team = team;
			this.finals = finals;
			this.segments = segments;
		}

		TeamExtraStats build(Map<String, Location> loc) {
			TeamExtraStats d = new TeamExtraStats();
			d.setTeam(team);
			d.setGames(finals.size());
			int w = 0;
			int dr = 0;
			for (FinalRow f : finals) {
				if ("WIN".equals(f.result)) {
					w++;
				} else if (!"LOSE".equals(f.result)) {
					dr++;
				}
				d.setYellow(d.getYellow() + f.yellow);
				d.setOppYellow(d.getOppYellow() + f.oppositeYellow);
			}
			d.setPpg(ppg(w, dr, finals.size()));
			buildSegments(d);
			buildRed(d);
			buildDistance(d, loc);
			buildWeather(d);
			buildStatLines(d);
			buildFlow(d);
			return d;
		}

		/** スタッツ（1 試合平均。値が分かった試合だけで割る） */
		private void buildStatLines(TeamExtraStats d) {
			addLine(d, "possession", "ボール支配率", "%", f -> f.possession, null);
			addLine(d, "exp", "期待値（xG）", "", f -> f.exp, f -> f.oppExp);
			addLine(d, "shots", "シュート", "本", f -> f.shots, f -> f.oppShots);
			addLine(d, "shotsOn", "枠内シュート", "本", f -> f.shotsOn, f -> f.oppShotsOn);
			addLine(d, "bigChance", "ビッグチャンス", "回", f -> f.bigChance, f -> f.oppBigChance);
			addLine(d, "corner", "コーナーキック", "回", f -> f.corner, f -> f.oppCorner);
			addLine(d, "foul", "ファウル", "回", f -> f.foul, f -> f.oppFoul);
			addLine(d, "offside", "オフサイド", "回", f -> f.offside, f -> f.oppOffside);
		}

		private void addLine(TeamExtraStats d, String key, String label, String unit,
				Function<FinalRow, Double> me, Function<FinalRow, Double> opp) {
			double sm = 0;
			double so = 0;
			int n = 0;
			int no = 0;
			for (FinalRow f : finals) {
				Double v = me.apply(f);
				if (v != null) {
					sm += v;
					n++;
				}
				Double o = opp == null ? null : opp.apply(f);
				if (o != null) {
					so += o;
					no++;
				}
			}
			if (n == 0) {
				return;
			}
			StatLine l = new StatLine();
			l.setKey(key);
			l.setLabel(label);
			l.setUnit(unit);
			l.setGames(n);
			l.setForValue(sm / n);
			l.setAgainstValue(no > 0 ? so / no : null);
			d.getStatLines().add(l);
		}

		/** 試合の流れ（時間帯別のデータがある試合だけ） */
		private void buildFlow(TeamExtraStats d) {
			Map<String, List<SegmentRow>> byMatch = new LinkedHashMap<>();
			for (SegmentRow r : segments) {
				if (isSelf(r)) {
					byMatch.computeIfAbsent(key(r.matchId, r.opponent, r.ha), k -> new ArrayList<>()).add(r);
				}
			}
			Map<String, FinalRow> fin = new HashMap<>();
			for (FinalRow f : finals) {
				fin.put(key(f.matchId, f.versus, f.ha), f);
			}
			String[][] defs = { { "SCORED_FIRST", "先制した試合" }, { "CONCEDED_FIRST", "先制された試合" },
					{ "LEAD_AT_HT", "前半をリードで終えた試合" }, { "DRAW_AT_HT", "前半を同点で終えた試合" }, { "TRAIL_AT_HT", "前半をリードされて終えた試合" } };
			Map<String, RecordRow> rows = new LinkedHashMap<>();
			for (String[] df : defs) {
				RecordRow r = new RecordRow();
				r.setBand(df[0]);
				r.setLabel(df[1]);
				rows.put(df[0], r);
			}
			int games = 0;
			for (Map.Entry<String, List<SegmentRow>> e : byMatch.entrySet()) {
				FinalRow f = fin.get(e.getKey());
				if (f == null) {
					continue;
				}
				games++;
				List<SegmentRow> list = e.getValue();
				list.sort((x, y) -> Integer.compare(x.order, y.order));
				String first = null;
				int gf = 0;
				int ga = 0;
				boolean led = false;
				boolean trailed = false;
				Integer htDiff = null;
				for (SegmentRow r : list) {
					if (first == null && (r.goalFor > 0 || r.goalAgainst > 0)) {
						first = r.goalFor > 0 && r.goalAgainst == 0 ? "SCORED_FIRST"
								: r.goalAgainst > 0 && r.goalFor == 0 ? "CONCEDED_FIRST" : "";
					}
					gf += r.goalFor;
					ga += r.goalAgainst;
					led |= gf > ga;
					trailed |= gf < ga;
					if (r.segment != null && FIRST_HALF.contains(r.segment.trim())) {
						htDiff = gf - ga;
					}
				}
				if (first != null && !first.isEmpty()) {
					add(rows.get(first), f);
				}
				if (htDiff != null) {
					add(rows.get(htDiff > 0 ? "LEAD_AT_HT" : htDiff < 0 ? "TRAIL_AT_HT" : "DRAW_AT_HT"), f);
				}
				if (trailed && "WIN".equals(f.result)) {
					d.setComebackWins(d.getComebackWins() + 1);
				}
				if (led && !"WIN".equals(f.result)) {
					d.setLeadsLost(d.getLeadsLost() + 1);
				}
			}
			d.setFlowGames(games);
			d.setFlow(new ArrayList<>(rows.values()));
		}

		/** 直近の調子 */
		static final class Form {
			int games;
			double ppg;
		}

		/** 直近 {@value UpcomingExtraStatsService#FORM_GAMES} 試合（ラウンドの新しい順。ラウンドが無ければ null） */
		static Form form(List<FinalRow> finals) {
			List<FinalRow> list = new ArrayList<>();
			for (FinalRow f : finals) {
				if (f.roundNo != null) {
					list.add(f);
				}
			}
			if (list.size() < FORM_GAMES) {
				return null;
			}
			list.sort((x, y) -> Integer.compare(y.roundNo, x.roundNo));
			int w = 0;
			int d = 0;
			for (FinalRow f : list.subList(0, FORM_GAMES)) {
				if ("WIN".equals(f.result)) {
					w++;
				} else if (!"LOSE".equals(f.result)) {
					d++;
				}
			}
			Form fm = new Form();
			fm.games = FORM_GAMES;
			fm.ppg = ppg(w, d, FORM_GAMES);
			return fm;
		}

		/** 試合のキー（match_id、無ければ 相手|H/A） */
		private static String key(String matchId, String opponent, String ha) {
			return matchId != null && !matchId.isBlank() ? matchId.trim() : norm(opponent) + "|" + ha;
		}

		private boolean isSelf(SegmentRow r) {
			return norm(r.team).equals(norm(team));
		}

		private void buildSegments(TeamExtraStats d) {
			Map<Integer, SegmentStats> byOrder = new TreeMap<>();
			Set<String> matches = new LinkedHashSet<>();
			for (SegmentRow r : segments) {
				if (!isSelf(r)) {
					continue;
				}
				matches.add(key(r.matchId, r.opponent, r.ha));
				SegmentStats s = byOrder.computeIfAbsent(r.order, o -> {
					SegmentStats x = new SegmentStats();
					x.setOrder(o);
					x.setSegment(r.segment == null ? "" : r.segment.trim());
					return x;
				});
				s.setGoalsFor(s.getGoalsFor() + r.goalFor);
				s.setGoalsAgainst(s.getGoalsAgainst() + r.goalAgainst);
				s.setYellow(s.getYellow() + r.yellowCard);
				if (r.segment != null && FIRST_HALF.contains(r.segment.trim())) {
					d.setFirstHalfFor(d.getFirstHalfFor() + r.goalFor);
					d.setFirstHalfAgainst(d.getFirstHalfAgainst() + r.goalAgainst);
				} else {
					d.setSecondHalfFor(d.getSecondHalfFor() + r.goalFor);
					d.setSecondHalfAgainst(d.getSecondHalfAgainst() + r.goalAgainst);
				}
			}
			d.setSegmentGames(matches.size());
			d.setSegments(new ArrayList<>(byOrder.values()));
		}

		private void buildRed(TeamExtraStats d) {
			Map<String, Integer> ownFirst = new HashMap<>();
			Map<String, Integer> oppFirst = new HashMap<>();
			Map<String, List<SegmentRow>> selfRows = new HashMap<>();
			for (SegmentRow r : segments) {
				boolean self = isSelf(r);
				// 相手から見た行は、相手の相手（= 自チーム）とホーム・アウェーが逆
				String k = self ? key(r.matchId, r.opponent, r.ha) : key(r.matchId, r.team, "H".equals(r.ha) ? "A" : "H");
				if (self) {
					selfRows.computeIfAbsent(k, x -> new ArrayList<>()).add(r);
				}
				if (r.redCard > 0) {
					(self ? ownFirst : oppFirst).merge(k, r.order, Math::min);
				}
			}
			RedCardStats own = new RedCardStats();
			RedCardStats opp = new RedCardStats();
			for (FinalRow f : finals) {
				String k = key(f.matchId, f.versus, f.ha);
				if (f.redCard > 0) {
					addRecord(own, f, ownFirst.get(k), selfRows.get(k));
				}
				if (f.oppositeRedCard > 0) {
					addRecord(opp, f, oppFirst.get(k), selfRows.get(k));
				}
			}
			d.setOwnRed(own);
			d.setOppRed(opp);
		}

		private static void addRecord(RedCardStats s, FinalRow f, Integer firstOrder, List<SegmentRow> rows) {
			s.setGames(s.getGames() + 1);
			if ("WIN".equals(f.result)) {
				s.setWin(s.getWin() + 1);
			} else if ("LOSE".equals(f.result)) {
				s.setLose(s.getLose() + 1);
			} else {
				s.setDraw(s.getDraw() + 1);
			}
			s.setGoalsFor(s.getGoalsFor() + f.goalsFor);
			s.setGoalsAgainst(s.getGoalsAgainst() + f.goalsAgainst);
			if (firstOrder != null && rows != null) {
				s.setTimedGames(s.getTimedGames() + 1);
				for (SegmentRow r : rows) {
					if (r.order > firstOrder) {
						s.setAfterFor(s.getAfterFor() + r.goalFor);
						s.setAfterAgainst(s.getAfterAgainst() + r.goalAgainst);
					}
				}
			}
		}

		private void buildDistance(TeamExtraStats d, Map<String, Location> loc) {
			Location me = loc.get(norm(team));
			if (me == null) {
				d.setNoLocation(true);
				return;
			}
			Map<String, RecordRow> rows = new LinkedHashMap<>();
			for (int i = 0; i < DISTANCE_BANDS.length; i++) {
				RecordRow r = new RecordRow();
				r.setBand(DISTANCE_BANDS[i]);
				r.setLabel(DISTANCE_LABELS[i]);
				rows.put(DISTANCE_BANDS[i], r);
			}
			for (FinalRow f : finals) {
				if (!"A".equals(f.ha)) {
					continue;
				}
				Location host = loc.get(norm(f.versus));
				if (host == null) {
					continue;
				}
				add(rows.get(DISTANCE_BANDS[bandIndex(distanceKm(me, host))]), f);
			}
			d.setDistance(new ArrayList<>(rows.values()));
		}

		private void buildWeather(TeamExtraStats d) {
			Map<String, RecordRow> rows = new LinkedHashMap<>();
			for (FinalRow f : finals) {
				String w = f.weather == null || f.weather.isBlank() ? "不明" : f.weather.trim();
				RecordRow r = rows.computeIfAbsent(w, x -> {
					RecordRow n = new RecordRow();
					n.setBand(x);
					n.setLabel(x);
					return n;
				});
				add(r, f);
			}
			List<RecordRow> list = new ArrayList<>(rows.values());
			list.sort((x, y) -> Integer.compare(y.getGames(), x.getGames()));
			d.setWeather(list);
		}

		private static void add(RecordRow r, FinalRow f) {
			r.setGames(r.getGames() + 1);
			if ("WIN".equals(f.result)) {
				r.setWin(r.getWin() + 1);
			} else if ("LOSE".equals(f.result)) {
				r.setLose(r.getLose() + 1);
			} else {
				r.setDraw(r.getDraw() + 1);
			}
			r.setGoalsFor(r.getGoalsFor() + f.goalsFor);
			r.setGoalsAgainst(r.getGoalsAgainst() + f.goalsAgainst);
		}
	}

	// =========================================================
	// 共通
	// =========================================================

	/** 1 試合平均（試合が無ければ null = 順位を付けない） */
	static Double per(int n, int games) {
		return games > 0 ? (double) n / games : null;
	}

	/** 勝ち点の 1 試合平均（試合が無ければ null） */
	static Double ppg(int win, int draw, int games) {
		return games > 0 ? (3.0 * win + draw) / games : null;
	}

	/** 2 点間の距離（km。大円距離） */
	static double distanceKm(Location a, Location b) {
		double r = 6371.0;
		double dLat = Math.toRadians(b.lat - a.lat);
		double dLon = Math.toRadians(b.lon - a.lon);
		double x = Math.sin(dLat / 2) * Math.sin(dLat / 2)
				+ Math.cos(Math.toRadians(a.lat)) * Math.cos(Math.toRadians(b.lat)) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
		return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(x)));
	}

	static int bandIndex(double km) {
		for (int i = 0; i < DISTANCE_LIMITS.length; i++) {
			if (km < DISTANCE_LIMITS[i]) {
				return i;
			}
		}
		return DISTANCE_LIMITS.length;
	}

	static String norm(String s) {
		return s == null ? "" : Normalizer.normalize(s.trim(), Normalizer.Form.NFKC);
	}

	private static String trimToNull(String s) {
		if (s == null) {
			return null;
		}
		String v = s.trim();
		return v.isEmpty() ? null : v;
	}
}
