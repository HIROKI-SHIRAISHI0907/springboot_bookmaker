package dev.web.api.upcomingDetail.bm_w001;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import dev.web.api.cupFatigue.bm_w007.CupFatigueResponse;
import dev.web.api.cupFatigue.bm_w007.CupFatigueService;
import dev.web.api.headToHead.headToHeadDTO.HeadToHeadMatchDTO;
import dev.web.api.upcomingDetail.preMatch.PreMatchLineupResponse;
import dev.web.api.upcomingDetail.preMatch.PreMatchLineupService;
import dev.web.api.upcomingDetail.upcomingDetailDTO.TeamBadgeDTO;
import dev.web.repository.bm.HeadToHeadRepository;
import dev.web.repository.bm.StaticOverviewSource;
import dev.web.repository.bm.UpcomingBadgeRepository;
import dev.web.repository.bm.UpcomingBadgeRepository.MatchRow;
import dev.web.repository.bm.UpcomingBadgeRepository.Metric;
import dev.web.repository.bm.UpcomingBadgeRepository.MetricRow;
import dev.web.repository.bm.UpcomingBadgeRepository.TableRow;
import dev.web.repository.bm.UpcomingDetailRepository;
import dev.web.repository.master.UpcomingBadgeMasterRepository;
import dev.web.repository.master.UpcomingBadgeMasterRepository.ZoneRow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 試合予定の詳細に出すチームのアイコン（2026-11-27 追加）
 *
 * <h2>元データ</h2>
 * B006（統計CSV取り込み）の surface_overview_match（チーム × 試合の結果）と、統計のビュー
 * （team_style_profile・team_attack_stats・team_efficiency_stats・team_defense_stats・team_goal_timing_stats）。
 * シーズンは試合のリーグの最新シーズン（順位表と同じ）。ラウンド番号のある試合（リーグ戦）だけ。
 *
 * <h2>ラウンドがつながっていないときは出さない</h2>
 * 予定の試合のラウンド N（URL の round「ラウンド N」）が分からないとき・N より後のラウンドがもう反映されている（延期試合）ときは、
 * 「流れ」「前節」「今季」のアイコンは出さない。
 * <ul>
 *   <li>流れ（X連勝中など）: 前節 N−1 が反映済みで、連続の始まりが確定している（1 節目から、または連続の1つ前の節が反映済み）こと。
 *       連続の途中・手前の節が欠けていれば出さない（実際より少なく数えた値を出さないため）。</li>
 *   <li>前節（初勝利など）: 前節 N−1 が反映済み。「初」の判定は 1〜N−1 節がすべて反映済みのときだけ。</li>
 *   <li>今季（ホームで負けなしなど件数で判定するもの）: 1〜N−1 節がすべて反映済みのときだけ。</li>
 *   <li>割合で判定するもの（シーズン前半戦好調・逆転勝ちが多い・先制すると負けない など）とリーグ順位は、反映済みの試合だけで判定する。</li>
 * </ul>
 *
 * <h2>リーグ順位</h2>
 * 同じシーズン・リーグで {@value #RANK_MIN_MATCHES} 試合以上あるチームが {@value #RANK_MIN_TEAMS} チーム以上のときだけ。
 * 1 位（または最少・ワースト）のときに出す。同じ値のチームがあれば「タイ」。
 *
 * <h2>順位の圏（2026-12-04 追加）</h2>
 * 管理画面「順位の圏の設定」（league_zone_master）があるリーグだけ。前節の時点の順位で
 * 優勝圏（1 部）・自動昇格圏・昇格プレーオフ圏・降格プレーオフ圏・降格圏と、圏のすぐ外（あと 1 つ・残留争い）を出す。
 * 優勝決定・優勝目前・昇格決定・昇格目前・残留確定・降格決定・優勝争いは、全チームの 1〜N−1 節が反映済みで、
 * 総ラウンド数が分かるときだけ（勝ち点を計算するため。欠けていると間違った「確定」を出してしまう）。
 *
 * <h2>この試合（2026-12-04 追加）</h2>
 * ダービーマッチ（管理画面「ダービーの設定」）・首位攻防戦・上位対決・下位対決・6ポイントマッチ・昇格争い / 残留争いの直接対決・
 * 今季の対戦・前回対戦は引き分け。
 *
 * <h2>対戦（2026-12-04 追加）</h2>
 * 過去のシーズンも含めた対戦成績（head_to_head_match）から、対戦成績で優位 / 苦手・お得意様 / 天敵・相手に X 連勝中 /
 * X 試合勝ちなし・前回対戦は大敗、今季の対戦から相手に今シーズン未勝利・リベンジマッチ。
 *
 * <h2>日程（2026-12-04 追加）</h2>
 * 試合の開始日時（at）が分かるときだけ。直前のリーグ戦・大会の試合（直近の大会出場と同じデータ）から
 * 過密日程（中 X 日）・カップ戦直後。
 *
 * <h2>メンバー（2026-12-04 追加）</h2>
 * 試合直前のラインアップ（{@link PreMatchLineupService}。キックオフの 20 分前に取得）があるときだけ。
 * 怪我人続出・主力欠場・出場停止選手あり・エース復帰・新監督初陣・監督交代。
 * @author shiraishitoshio
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UpcomingBadgeService {

	static final int STREAK_WIN = 3;
	static final int STREAK_LOSE = 3;
	static final int STREAK_UNBEATEN = 5;
	static final int STREAK_WINLESS = 5;
	static final int STREAK_DRAW = 3;
	static final int STREAK_MULTI_GOAL = 3;
	static final int STREAK_SCORING = 5;
	static final int STREAK_CLEAN_SHEET = 3;
	static final int STREAK_NO_SCORE = 3;
	static final int STREAK_CONCEDING = 5;
	/** 連続複数失点・連続先制・連続先制される（2026-12-04 追加） */
	static final int STREAK_MULTI_CONCEDED = 3;
	static final int STREAK_FIRST_GOAL = 3;
	/** ホーム / アウェーだけの連続（2026-12-04 追加） */
	static final int VENUE_STREAK_WIN = 3;
	static final int VENUE_STREAK_LOSE = 3;
	static final int VENUE_STREAK_UNBEATEN = 5;
	static final int VENUE_STREAK_WINLESS = 5;
	/** 前節で連勝・連敗が止まった（その前の連続の長さ） */
	static final int STREAK_STOPPED = 3;
	/** 大型連勝（2026-12-04 追加） */
	static final int BIG_STREAK = 5;
	/** 久々の勝利（それまでの勝ちなしの試合数。2026-12-04 追加） */
	static final int LONG_WAIT_WIN = 5;
	/** X試合ぶりの得点（それまでの無得点の試合数）・無失点（それまでの失点の試合数）（2026-12-04 追加） */
	static final int LONG_WAIT_GOAL = 3;
	static final int LONG_WAIT_CLEAN = 5;
	/** 逆襲（それまでの連敗）・復調気配（それまでの勝ちなし）（2026-12-04 追加） */
	static final int COMEBACK_RUN_LOSES = 3;
	static final int RECOVER_RUN_WINLESS = 4;
	/** 上り調子 / 下り坂（直近5試合と、その前の5試合の勝ち点の差。2026-12-04 追加） */
	static final int FORM_POINTS_DIFF = 6;
	/** 直近5試合の勝ち数 */
	static final int LAST5_WINS = 4;
	/** 直近5試合の勝ち数がこれ以下なら「低迷中」（2026-11-28 追加） */
	static final int LAST5_BAD_WINS = 1;
	/** リーグ内の得点・失点の順位を出す範囲（上位・ワースト何位まで。2026-11-28 追加） */
	static final int RANK_WITHIN = 3;
	/** 順位表の上位・下位（何チームまで。2026-11-28 追加） */
	static final int TABLE_EDGE = 3;
	/** Top5（2026-12-04 追加） */
	static final int TABLE_TOP5 = 5;
	/** 大勝・大敗（得失点差） */
	static final int BIG_MARGIN = 3;
	/** 今季未勝利（試合数） */
	static final int WINLESS_SEASON_GAMES = 5;
	/** ホーム無敗・アウェー未勝利など（その会場の試合数） */
	static final int VENUE_MIN_GAMES = 3;
	/** ホーム / アウェーで勝率高い（試合数・勝率%。2026-12-04 追加） */
	static final int VENUE_RATE_MIN_GAMES = 4;
	static final int VENUE_WIN_PCT = 60;
	/** 内弁慶（ホームの勝率%以上・アウェーの勝率%以下。2026-12-04 追加） */
	static final int HOME_BIAS_HOME_PCT = 60;
	static final int HOME_BIAS_AWAY_PCT = 20;
	/** シーズン前半戦 / 中盤戦 / 後半戦 好調・低迷（試合数・勝率%） */
	static final int PHASE_MIN_GAMES = 3;
	static final int PHASE_WIN_PCT = 70;
	static final int PHASE_BAD_WIN_PCT = 20;
	/** 逆転勝ちが多い（勝ち数・逆転勝ちの割合%） */
	static final int COMEBACK_MIN_WINS = 3;
	static final int COMEBACK_PCT = 30;
	/** 先制すると負けない（先制した試合数） */
	static final int FIRST_GOAL_MIN = 4;
	/** 先制時の勝率高い・先制されると弱い・逆境に強い（%。2026-12-04 追加） */
	static final int FIRST_GOAL_WIN_PCT = 70;
	static final int CONCEDED_FIRST_LOSE_PCT = 75;
	static final int CONCEDED_FIRST_NOT_LOSE_PCT = 50;
	/** 割合で判定するもの（完封勝ち・ドロー・接戦・ノーガード・前半 / 後半）の最低試合数（2026-12-04 追加） */
	static final int RATE_MIN_GAMES = 5;
	static final int CLEAN_WIN_PCT = 40;
	static final int DRAW_PCT = 40;
	static final int CLOSE_MIN_GAMES = 4;
	static final int CLOSE_WIN_PCT = 50;
	static final int CLOSE_LOSE_PCT = 50;
	/** ノーガード（1 試合平均の得点・失点がどちらもこれ以上） */
	static final double NO_GUARD_AVG = 1.5;
	/** 前半 / 後半に強い（1 試合平均の得失点差がこれ以上） */
	static final double HALF_DIFF_AVG = 0.5;
	/** 攻撃寄り / 守備寄り（リーグ平均との比） */
	static final double TILT_RATIO = 1.2;
	/** 上位相手に強い（勝ち点/試合）・下位相手に取りこぼし（勝てなかった割合%）（2026-12-04 追加） */
	static final int VS_MIN_GAMES = 3;
	static final double VS_UPPER_PPG = 2.0;
	static final int VS_LOWER_NOT_WIN_PCT = 50;
	/** 対戦成績（2026-12-04 追加） */
	static final int H2H_MIN = 5;
	static final int H2H_DOMINANT_PCT = 70;
	static final int H2H_EDGE_DIFF = 3;
	static final int H2H_WIN_STREAK = 3;
	static final int H2H_WINLESS = 4;
	static final int H2H_FETCH = 30;
	/** 優勝争い（首位との勝ち点差。2026-12-04 追加） */
	static final int TITLE_RACE_GAP = 6;
	static final int TITLE_RACE_RANK = 4;
	/** 6ポイントマッチ（勝ち点差。2026-12-04 追加） */
	static final int SIX_POINTER_GAP = 3;
	/** 過密日程（中 X 日以下）・カップ戦直後（何日前まで）（2026-12-04 追加） */
	static final int CONGESTED_REST_DAYS = 3;
	static final int CUP_RECENT_DAYS = 4;
	/** リーグ順位 */
	static final int RANK_MIN_MATCHES = 3;
	static final int RANK_MIN_TEAMS = 4;

	private static final String GOOD = "GOOD";
	private static final String BAD = "BAD";
	private static final String INFO = "INFO";

	private static final Pattern ROUND = Pattern.compile("(?:ラウンド|Round|第)\\s*(\\d+)");
	private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

	private final UpcomingBadgeRepository repository;

	private final UpcomingDetailRepository detailRepository;

	private final UpcomingBadgeMasterRepository masterRepository;

	private final HeadToHeadRepository headToHeadRepository;

	private final CupFatigueService cupFatigueService;

	private final PreMatchLineupService preMatchLineupService;

	/** リーグ順位のアイコンの定義 */
	private enum Rank {
		POSSESSION_TOP(Metric.POSSESSION, true, "ボール保持率リーグ1位", GOOD, "%"),
		POSSESSION_LOW(Metric.POSSESSION, false, "ボール保持率リーグ最下位", INFO, "%"),
		PASS_ACCURACY_TOP(Metric.PASS_ACCURACY, true, "パス成功率リーグ1位", GOOD, "%"),
		GOALS_FOR_TOP(Metric.GOALS_FOR, true, "得点数リーグ最多", GOOD, "点/試合", "得点力リーグ%d位"),
		GOALS_FOR_WORST(Metric.GOALS_FOR, false, "得点力リーグワースト", BAD, "点/試合", "得点力リーグワースト%d位"),
		GOALS_AGAINST_BEST(Metric.GOALS_AGAINST, false, "失点数リーグ最少", GOOD, "失点/試合", "失点数リーグ%d位（少ない順）"),
		GOALS_AGAINST_WORST(Metric.GOALS_AGAINST, true, "失点数リーグワースト", BAD, "失点/試合", "失点数リーグワースト%d位"),
		GOAL_DIFF_TOP(Metric.GOAL_DIFF, true, "得失点差リーグ1位", GOOD, "（合計）", "得失点差リーグ%d位"),
		SHOTS_TOP(Metric.SHOTS, true, "シュート数リーグ1位", GOOD, "本/90分"),
		SHOTS_ON_TARGET_TOP(Metric.SHOTS_ON_TARGET, true, "枠内シュート数リーグ1位", GOOD, "本/90分"),
		CORNERS_TOP(Metric.CORNERS, true, "コーナーキック数リーグ1位", INFO, "本/90分"),
		XG_TOP(Metric.XG, true, "xG（ゴール期待値）リーグ1位", GOOD, "/試合"),
		FINISHING_TOP(Metric.FINISHING, true, "決定力リーグ1位", GOOD, "%（ゴール÷シュート）"),
		SHOTS_CONCEDED_BEST(Metric.SHOTS_CONCEDED, false, "被シュートの少なさリーグ1位", GOOD, "本/90分"),
		SAVE_RATE_TOP(Metric.SAVE_RATE, true, "セーブ率リーグ1位", GOOD, "%"),
		SCORED_FIRST_TOP(Metric.SCORED_FIRST, true, "先制率リーグ1位", GOOD, "%"),
		LATE_GOALS_TOP(Metric.LATE_GOALS, true, "終盤の得点多い（76分〜・リーグ1位）", GOOD, "点/試合"),
		LATE_CONCEDED_WORST(Metric.LATE_CONCEDED, true, "終盤の失点多い（76分〜・リーグワースト）", BAD, "失点/試合"),
		COMEBACK_WINS_TOP(Metric.COMEBACK_WINS, true, "逆転勝ち数リーグ1位", GOOD, "試合", "逆転勝ち数リーグ%d位"),
		COMEBACK_LOSSES_WORST(Metric.COMEBACK_LOSSES, true, "逆転負け数リーグワースト", BAD, "試合", "逆転負け数リーグワースト%d位"),
		RED_CARDS_WORST(Metric.RED_CARDS, true, "退場者多い（リーグ最多）", BAD, "人", "退場者多い（リーグ%d番目）");

		final Metric metric;
		/** true: 値が大きいほど上 */
		final boolean high;
		final String label;
		final String tone;
		final String unit;
		/** 2 位以下も出すときの表記（%d = 順位）。null なら 1 位だけ（2026-11-28 追加） */
		final String labelN;

		Rank(Metric metric, boolean high, String label, String tone, String unit) {
			this(metric, high, label, tone, unit, null);
		}

		Rank(Metric metric, boolean high, String label, String tone, String unit, String labelN) {
			this.metric = metric;
			this.high = high;
			this.label = label;
			this.tone = tone;
			this.unit = unit;
			this.labelN = labelN;
		}
	}

	/** 互換（開始日時なし） */
	public UpcomingBadgeResponse get(String country, String league, String home, String away, String roundLabel) {
		return get(country, league, home, away, roundLabel, null);
	}

	/**
	 * @param at 試合の開始日時（yyyy-MM-dd HH:mm など。日程のアイコン用。無ければ日程のアイコンは出さない）
	 */
	public UpcomingBadgeResponse get(String country, String league, String home, String away, String roundLabel, String at) {
		UpcomingBadgeResponse res = new UpcomingBadgeResponse();
		res.setHome(home);
		res.setAway(away);
		Integer round = parseRound(roundLabel);
		res.setRound(round);
		if (blank(country) || blank(league) || blank(home) || blank(away)) {
			res.getNotes().add("国・リーグ・チームが分からないため、アイコンは出していません");
			return res;
		}
		String latest = detailRepository.findLatestSeason(country, league);
		final String season = latest != null ? latest : StaticOverviewSource.SEASON;
		if (latest == null) {
			// 統計がまだ無いリーグは、終了済の試合（static_data）から作ったデータで出せるものだけ出す（2026-11-28 追加）
			res.getNotes().add("このリーグの統計がまだ無いため、終了済の試合から出せるものだけ出しています（ボール保持率などのリーグ順位・シーズン前半戦/中盤戦/後半戦は統計ができてから）");
		}
		res.setSeason(StaticOverviewSource.isStatic(season) ? null : season);

		// 前節の時点の順位（チーム → {順位, 節}）。teamBadges で入れる（2026-11-28 追加）
		Map<String, int[]> lastRank = new LinkedHashMap<>();
		// チームの試合（今季の対戦などで使う。2026-12-04 追加）
		Map<String, List<MatchRow>> matches = new LinkedHashMap<>();
		res.setHomeBadges(teamBadges(country, league, season, home, "H", round, res.getNotes(), lastRank, matches));
		res.setAwayBadges(teamBadges(country, league, season, away, "A", round, res.getNotes(), lastRank, matches));

		// リーグ順位（数値はリーグ全体で 1 回だけ引く）
		Map<Metric, List<MetricRow>> cache = new LinkedHashMap<>();
		// 順位表の上位・下位（サイト表示の順位。チーム数は得点のデータがあるチーム数。2026-11-28 追加）
		int teamCount = cache.computeIfAbsent(Metric.GOALS_FOR, m -> repository.findMetric(m, country, league, season)).size();
		addTablePosition(res.getHomeBadges(), lastRank.get(norm(home)), teamCount);
		addTablePosition(res.getAwayBadges(), lastRank.get(norm(away)), teamCount);

		// 順位の圏・勝ち点表・この試合（2026-12-04 追加）
		ZoneRow zone = masterRepository.findZone(country, league);
		int zoneTeams = zone != null && zone.getTeamCount() > 0 ? zone.getTeamCount() : teamCount;
		int[] hr = lastRank.get(norm(home));
		int[] ar = lastRank.get(norm(away));
		String hz = addZone(res.getHomeBadges(), zone, hr, zoneTeams);
		String az = addZone(res.getAwayBadges(), zone, ar, zoneTeams);
		List<TableRow> table = repository.findTable(country, league, season, round);
		Map<String, TableRow> tbl = new LinkedHashMap<>();
		for (TableRow t : table) {
			tbl.put(norm(t.getTeam()), t);
		}
		Map<String, Integer> ptsRank = pointsRank(table);
		standings(res.getHomeBadges(), home, zone, table, round);
		standings(res.getAwayBadges(), away, zone, table, round);
		vsLevel(res.getHomeBadges(), matches.get(norm(home)), ptsRank, ptsRank.get(norm(home)), round);
		vsLevel(res.getAwayBadges(), matches.get(norm(away)), ptsRank, ptsRank.get(norm(away)), round);
		matchBadges(res, country, home, away, hr, ar, hz, az, zone, matches.get(norm(home)), round, tbl, zoneTeams);
		headToHead(res, home, away, matches, round);
		schedule(res, country, league, home, away, at, matches);
		members(res, country, league, home, away, at);

		for (Rank r : Rank.values()) {
			List<MetricRow> rows = cache.computeIfAbsent(r.metric, m -> repository.findMetric(m, country, league, season));
			addRank(res.getHomeBadges(), r, rows, home);
			addRank(res.getAwayBadges(), r, rows, away);
		}
		List<MetricRow> gf = cache.get(Metric.GOALS_FOR);
		List<MetricRow> ga = cache.computeIfAbsent(Metric.GOALS_AGAINST, m -> repository.findMetric(m, country, league, season));
		addTilt(res.getHomeBadges(), gf, ga, home);
		addTilt(res.getAwayBadges(), gf, ga, away);
		addStyle(res.getHomeBadges(), repository.findStyleLabel(country, league, season, home));
		addStyle(res.getAwayBadges(), repository.findStyleLabel(country, league, season, away));
		return res;
	}

	/** 順位表の上位・下位（2026-11-28 追加。Top5 は 2026-12-04 追加） */
	private void addTablePosition(List<TeamBadgeDTO> out, int[] rankRound, int teamCount) {
		if (rankRound == null || teamCount < TABLE_EDGE * 2 + 2) {
			return;
		}
		int rank = rankRound[0];
		String when = "第" + rankRound[1] + "節の時点（" + teamCount + "チーム中）";
		if (rank == 1) {
			add(out, "TABLE_TOP", "首位", GOOD, "順位", when);
		} else if (rank <= TABLE_EDGE) {
			add(out, "TABLE_UPPER", "上位（" + rank + "位）", GOOD, "順位", when);
		} else if (rank <= TABLE_TOP5 && teamCount >= TABLE_TOP5 * 2) {
			add(out, "TABLE_TOP5", "Top5（" + rank + "位）", GOOD, "順位", when);
		} else if (rank > teamCount - TABLE_EDGE) {
			add(out, "TABLE_LOWER", rank == teamCount ? "最下位" : "下位に低迷（" + rank + "位）", BAD, "順位", when);
		}
	}

	// =========================================================
	// 順位の圏・勝ち点表（2026-12-04 追加）
	// =========================================================
	/** 圏の種類（matchBadges で使う） */
	private static final String Z_TOP = "TOP";
	private static final String Z_TOP_PO = "TOP_PO";
	private static final String Z_TOP_NEAR = "TOP_NEAR";
	private static final String Z_BOTTOM = "BOTTOM";
	private static final String Z_BOTTOM_PO = "BOTTOM_PO";
	private static final String Z_BOTTOM_NEAR = "BOTTOM_NEAR";

	/**
	 * 前節の時点の順位から、圏のアイコンを出す。
	 * @return 入っている圏（{@link #Z_TOP} など。どこでもなければ null）
	 */
	private String addZone(List<TeamBadgeDTO> out, ZoneRow z, int[] rankRound, int teams) {
		if (z == null || rankRound == null || teams <= 0) {
			return null;
		}
		int rank = rankRound[0];
		if (rank > teams) {
			return null;
		}
		// 2026-12-06: 圏は順位の範囲（何位〜何位）。圏どうしは連続していなくてよい
		boolean first = isFirstDivision(z);
		boolean unknownLevel = z.getLeagueLevel() == null;
		String when = "第" + rankRound[1] + "節の時点で" + rank + "位（" + teams + "チーム中）";
		String topName = first ? "優勝圏" : unknownLevel ? "優勝・昇格圏" : "自動昇格圏";
		String poName = first ? "上位プレーオフ圏" : "昇格プレーオフ圏";

		if (z.inTop(rank)) {
			// 1 部で優勝圏が 1 位だけのときは「首位」と同じなので出さない
			if (!(first && z.getTopFrom() == 1 && z.getTopTo() == 1)) {
				add(out, "ZONE_TOP", topName + "（" + rangeLabel(z.getTopFrom(), z.getTopTo(), teams) + "）", GOOD, "順位", when);
			}
			return Z_TOP;
		}
		if (z.inTopPo(rank)) {
			add(out, "ZONE_TOP_PO", poName + "（" + rangeLabel(z.getTopPoFrom(), z.getTopPoTo(), teams) + "）", GOOD, "順位", when);
			return Z_TOP_PO;
		}
		if (z.inBottom(rank)) {
			add(out, "ZONE_BOTTOM", "降格圏（" + rangeLabel(z.getBottomFrom(), z.getBottomTo(), teams) + "）", BAD, "順位", when);
			return Z_BOTTOM;
		}
		if (z.inBottomPo(rank)) {
			add(out, "ZONE_BOTTOM_PO", "降格プレーオフ圏（" + rangeLabel(z.getBottomPoFrom(), z.getBottomPoTo(), teams) + "）",
					BAD, "順位", when);
			return Z_BOTTOM_PO;
		}
		// 圏のすぐ外（1 つ上の順位が上位の圏・1 つ下の順位が下位の圏）
		if (rank > 1 && (z.inTop(rank - 1) || z.inTopPo(rank - 1))) {
			boolean po = z.inTopPo(rank - 1);
			String target = po ? poName : topName;
			String range = po ? rangeLabel(z.getTopPoFrom(), z.getTopPoTo(), teams) : rangeLabel(z.getTopFrom(), z.getTopTo(), teams);
			add(out, "ZONE_TOP_NEAR", target + "まであと1つ", INFO, "順位", when + "・" + target + "は" + range);
			return Z_TOP_NEAR;
		}
		if (rank < teams && (z.inBottom(rank + 1) || z.inBottomPo(rank + 1))) {
			boolean po = z.inBottomPo(rank + 1);
			String target = po ? "降格プレーオフ圏" : "降格圏";
			String range = po ? rangeLabel(z.getBottomPoFrom(), z.getBottomPoTo(), teams)
					: rangeLabel(z.getBottomFrom(), z.getBottomTo(), teams);
			add(out, "ZONE_BOTTOM_NEAR", "残留争い（" + target + "の1つ上）", BAD, "順位", when + "・" + target + "は" + range);
			return Z_BOTTOM_NEAR;
		}
		return null;
	}

	/** 範囲の表示（1〜3 → "3位以内"、18〜20 で 20 チーム → "18位以下"、5〜5 → "5位"、それ以外 "3〜6位"） */
	private static String rangeLabel(Integer from, Integer to, int teams) {
		if (from == null || to == null) {
			return "";
		}
		if (from.equals(to)) {
			return from + "位";
		}
		if (from == 1) {
			return to + "位以内";
		}
		if (to >= teams) {
			return from + "位以下";
		}
		return from + "〜" + to + "位";
	}

	private static boolean isFirstDivision(ZoneRow z) {
		return z != null && z.getLeagueLevel() != null && z.getLeagueLevel() == 1;
	}

	/** 勝ち点の順位（勝ち点 → 得失点差 → 得点。チーム → 順位） */
	private static Map<String, Integer> pointsRank(List<TableRow> table) {
		List<TableRow> sorted = new ArrayList<>(table);
		sorted.sort(Comparator.comparingInt(TableRow::getPoints).thenComparingInt(TableRow::getGoalDiff)
				.thenComparingInt(TableRow::getGoalsFor).reversed());
		Map<String, Integer> m = new LinkedHashMap<>();
		for (int i = 0; i < sorted.size(); i++) {
			m.put(norm(sorted.get(i).getTeam()), i + 1);
		}
		return m;
	}

	/**
	 * 優勝決定・優勝目前・昇格決定・昇格目前・優勝争い・残留確定・降格決定。
	 * 全チームの 1〜N−1 節が反映済み（試合数 = 反映ラウンド数 = N−1）で、総ラウンド数が分かるときだけ。
	 */
	private void standings(List<TeamBadgeDTO> out, String team, ZoneRow zone, List<TableRow> table, Integer round) {
		if (round == null || round < 2 || table.size() < RANK_MIN_TEAMS) {
			return;
		}
		int played = round - 1;
		Integer total = null;
		for (TableRow t : table) {
			if (t.getPlayed() != played || t.getRounds() != played) {
				return; // 欠け・延期があると勝ち点が正しくない
			}
			if (t.getTotalRounds() != null && (total == null || t.getTotalRounds() > total)) {
				total = t.getTotalRounds();
			}
		}
		if (total == null || total <= played) {
			return;
		}
		int remaining = total - played;
		TableRow me = null;
		for (TableRow t : table) {
			if (norm(t.getTeam()).equals(norm(team))) {
				me = t;
			}
		}
		if (me == null) {
			return;
		}
		int teams = table.size();
		int myPts = me.getPoints();
		int myMax = myPts + 3 * remaining;
		String when = "第" + played + "節終了時点 勝ち点" + myPts + "（残り" + remaining + "試合・" + teams + "チーム）";

		// 優勝（1 部）・昇格（2 部以下で自動昇格の圏があるとき）
		boolean first = isFirstDivision(zone);
		// 2026-12-06: 圏は順位の範囲。昇格の決定・目前は、昇格の圏が 1 位から始まるときだけ（1〜k 位）
		int k = first ? 1
				: zone != null && zone.getLeagueLevel() != null && zone.getTopFrom() != null && zone.getTopFrom() == 1
						&& zone.getTopTo() != null ? zone.getTopTo() : 0;
		if (k > 0) {
			String name = first ? "優勝" : "昇格";
			int canReach = countOthers(table, team, t -> t.getPoints() + 3 * remaining >= myPts);
			int canReachIfWin = countOthers(table, team, t -> t.getPoints() + 3 * remaining >= myPts + 3);
			if (canReach < k) {
				add(out, "CLINCHED_TOP", name + "決定", GOOD, "順位", when);
			} else if (canReachIfWin < k) {
				add(out, "NEAR_CLINCH_TOP", name + "目前", GOOD, "順位", when + "・この試合に勝てば" + name + "決定");
			} else if (first) {
				int leader = table.stream().mapToInt(TableRow::getPoints).max().orElse(0);
				int contenders = countOthers(table, "", t -> leader - t.getPoints() <= TITLE_RACE_GAP);
				Map<String, Integer> pr = pointsRank(table);
				Integer myRank = pr.get(norm(team));
				if (leader - myPts <= TITLE_RACE_GAP && myMax >= leader && contenders >= 2 && myRank != null
						&& myRank <= TITLE_RACE_RANK && remaining * 2 <= total) {
					add(out, "TITLE_RACE", "優勝争い", INFO, "順位", when + "・首位と勝ち点差" + (leader - myPts));
				}
			}
		}
		// 降格（自動降格の圏があるとき）
		// 2026-12-06: 降格の決定・残留確定は、降格の圏が最下位まで続くときだけ（下から b チーム）
		int b = zone != null && zone.getBottomFrom() != null && zone.getBottomTo() != null && zone.getBottomTo() >= teams
				? teams - zone.getBottomFrom() + 1 : 0;
		if (b > 0 && teams > b) {
			int surelyAbove = countOthers(table, team, t -> t.getPoints() > myMax);
			int canReach = countOthers(table, team, t -> t.getPoints() + 3 * remaining >= myPts);
			Integer myRank = pointsRank(table).get(norm(team));
			if (surelyAbove >= teams - b) {
				add(out, "RELEGATED", "降格決定", BAD, "順位", when);
			} else if (canReach <= teams - b - 1 && myRank != null && myRank * 2 > teams) {
				add(out, "SURVIVED", "残留確定", GOOD, "順位", when);
			}
		}
	}

	private static int countOthers(List<TableRow> table, String team, Predicate<TableRow> cond) {
		int n = 0;
		for (TableRow t : table) {
			if (!norm(t.getTeam()).equals(norm(team)) && cond.test(t)) {
				n++;
			}
		}
		return n;
	}

	/** 上位相手に強い・下位相手に取りこぼし多い（相手の今の勝ち点の順位で、上位 3 分の 1・下位 3 分の 1） */
	private void vsLevel(List<TeamBadgeDTO> out, List<MatchRow> all, Map<String, Integer> ptsRank, Integer myRank, Integer round) {
		int teams = ptsRank.size();
		if (all == null || teams < RANK_MIN_TEAMS * 2) {
			return;
		}
		int upper = teams / 3;
		int lowerFrom = teams - teams / 3 + 1;
		int up = 0;
		int upPts = 0;
		int low = 0;
		int lowNotWin = 0;
		for (MatchRow m : all) {
			if (round != null && m.getRoundNo() >= round) {
				continue;
			}
			Integer r = ptsRank.get(norm(m.getOpponent()));
			if (r == null) {
				continue;
			}
			if (r <= upper) {
				up++;
				upPts += points(m);
			} else if (r >= lowerFrom) {
				low++;
				if (!"W".equals(m.getResult())) {
					lowNotWin++;
				}
			}
		}
		if (up >= VS_MIN_GAMES && upPts >= VS_UPPER_PPG * up) {
			add(out, "VS_UPPER_STRONG", "上位相手に強い", GOOD, "今季",
					"今の上位" + upper + "チームとの " + up + "試合で勝ち点" + upPts);
		}
		if (low >= VS_MIN_GAMES && myRank != null && myRank * 2 <= teams && lowNotWin * 100 >= VS_LOWER_NOT_WIN_PCT * low) {
			add(out, "VS_LOWER_SLIP", "下位相手に取りこぼし多い", BAD, "今季",
					"今の下位" + (teams - lowerFrom + 1) + "チームとの " + low + "試合で勝てなかったのが " + lowNotWin + "試合");
		}
	}

	// =========================================================
	// この試合（2026-12-04 追加）
	// =========================================================
	private void matchBadges(UpcomingBadgeResponse res, String country, String home, String away, int[] hr, int[] ar,
			String hz, String az, ZoneRow zone, List<MatchRow> homeMatches, Integer round, Map<String, TableRow> tbl,
			int teams) {
		List<TeamBadgeDTO> out = res.getMatchBadges();
		// ダービー
		String derby = masterRepository.findDerbyName(country, home, away);
		if (derby != null) {
			add(out, "DERBY", derby.isEmpty() ? "ダービーマッチ" : derby, INFO, "この試合",
					derby.isEmpty() ? "ダービーマッチ（同じ地域などのライバル同士）" : "ダービーマッチ: " + derby);
		}
		// 順位どうし（前節の時点の順位が両チームとも分かるときだけ）
		if (hr != null && ar != null) {
			int h = hr[0];
			int a = ar[0];
			String when = "第" + Math.min(hr[1], ar[1]) + "節の時点で " + home + " " + h + "位・" + away + " " + a + "位";
			boolean bothUpper = isUpper(hz) && isUpper(az);
			boolean bothLower = isLower(hz) && isLower(az);
			if (Math.min(h, a) == 1 && Math.max(h, a) == 2) {
				add(out, "TOP_CLASH", "首位攻防戦", INFO, "この試合", when);
			} else if (bothUpper) {
				add(out, "PROMOTION_CLASH", isFirstDivision(zone) ? "上位争いの直接対決" : "昇格争いの直接対決", INFO, "この試合", when);
			} else if (h <= TABLE_EDGE && a <= TABLE_EDGE) {
				add(out, "UPPER_CLASH", "上位対決", INFO, "この試合", when);
			}
			if (bothLower) {
				add(out, "RELEGATION_CLASH", "残留争いの直接対決", INFO, "この試合", when);
			} else if (teams >= TABLE_EDGE * 2 + 2 && h > teams - TABLE_EDGE && a > teams - TABLE_EDGE) {
				add(out, "LOWER_CLASH", "下位対決", INFO, "この試合", when);
			}
			// 6ポイントマッチ（同じ圏を争う 2 チームで、勝ち点差が小さい）
			TableRow th = tbl.get(norm(home));
			TableRow ta = tbl.get(norm(away));
			if ((bothUpper || bothLower) && th != null && ta != null
					&& Math.abs(th.getPoints() - ta.getPoints()) <= SIX_POINTER_GAP) {
				add(out, "SIX_POINTER", "6ポイントマッチ", INFO, "この試合", when + "・勝ち点 " + th.getPoints() + " と "
						+ ta.getPoints() + "（勝てば相手との差が 6 変わる）");
			}
		}
		// 今季の対戦（予定の試合より前のラウンド。ホームチームから見た結果）
		if (homeMatches != null) {
			List<MatchRow> h2h = seasonH2h(homeMatches, away, round);
			if (!h2h.isEmpty()) {
				MatchRow last = h2h.get(h2h.size() - 1);
				String where = "H".equals(last.getHa()) ? home + "のホーム" : away + "のホーム";
				String score = home + " " + last.getGoalsFor() + "-" + last.getGoalsAgainst() + " " + away;
				String winner = "W".equals(last.getResult()) ? home : "L".equals(last.getResult()) ? away : null;
				add(out, "SEASON_H2H", "今季" + (h2h.size() + 1) + "度目の対戦", INFO, "この試合", "前回 第" + last.getRoundNo()
						+ "節（" + where + "） " + score + (winner == null ? "（引き分け）" : "（" + winner + "の勝ち）"));
				if (winner != null) {
					String loser = winner.equals(home) ? away : home;
					List<TeamBadgeDTO> loserBadges = winner.equals(home) ? res.getAwayBadges() : res.getHomeBadges();
					add(loserBadges, "REVENGE", "リベンジマッチ", INFO, "対戦", "今季の前回対戦（第" + last.getRoundNo() + "節）で"
							+ loser + "が敗戦 " + score);
				}
			}
		}
	}

	private static List<MatchRow> seasonH2h(List<MatchRow> teamMatches, String opponent, Integer round) {
		return teamMatches.stream()
				.filter(m -> norm(m.getOpponent()).equals(norm(opponent)) && (round == null || m.getRoundNo() < round))
				.collect(Collectors.toList());
	}

	private static boolean isUpper(String z) {
		return Z_TOP.equals(z) || Z_TOP_PO.equals(z) || Z_TOP_NEAR.equals(z);
	}

	private static boolean isLower(String z) {
		return Z_BOTTOM.equals(z) || Z_BOTTOM_PO.equals(z) || Z_BOTTOM_NEAR.equals(z);
	}

	// =========================================================
	// 対戦（過去のシーズンも含む。2026-12-04 追加）
	// =========================================================
	private void headToHead(UpcomingBadgeResponse res, String home, String away, Map<String, List<MatchRow>> matches,
			Integer round) {
		// 相手に今シーズン未勝利（今季 2 試合以上対戦して 1 つも勝っていない）
		List<MatchRow> hm = matches.get(norm(home));
		if (hm != null) {
			List<MatchRow> s = seasonH2h(hm, away, round);
			long hw = s.stream().filter(m -> "W".equals(m.getResult())).count();
			long aw = s.stream().filter(m -> "L".equals(m.getResult())).count();
			if (s.size() >= 2 && hw == 0) {
				add(res.getHomeBadges(), "H2H_SEASON_WINLESS", "相手に今シーズン未勝利", BAD, "対戦", "今季 " + s.size() + "試合 " + aw + "敗");
			}
			if (s.size() >= 2 && aw == 0) {
				add(res.getAwayBadges(), "H2H_SEASON_WINLESS", "相手に今シーズン未勝利", BAD, "対戦", "今季 " + s.size() + "試合 " + hw + "敗");
			}
		}

		List<HeadToHeadMatchDTO> list;
		try {
			list = headToHeadRepository.findMatches(home, away, H2H_FETCH);
		} catch (Exception e) {
			log.warn("[UpcomingBadge] 対戦成績を取れませんでした e={}", e.toString());
			return;
		}
		// ホームチームから見た得点・失点（新しい順）
		List<int[]> games = new ArrayList<>();
		for (HeadToHeadMatchDTO m : list) {
			if (m.getHomeScore() == null || m.getAwayScore() == null) {
				continue;
			}
			boolean homeIsHome = norm(m.getHomeTeamName()).equals(norm(home));
			games.add(homeIsHome ? new int[] { m.getHomeScore(), m.getAwayScore() }
					: new int[] { m.getAwayScore(), m.getHomeScore() });
		}
		if (games.isEmpty()) {
			return;
		}
		int n = games.size();
		int w = 0;
		int d = 0;
		int l = 0;
		for (int[] g : games) {
			if (g[0] > g[1]) {
				w++;
			} else if (g[0] < g[1]) {
				l++;
			} else {
				d++;
			}
		}
		String rec = "過去" + n + "試合 " + home + "の" + w + "勝" + d + "分" + l + "敗";
		if (n >= H2H_MIN) {
			if (w * 100 >= H2H_DOMINANT_PCT * n) {
				add(res.getHomeBadges(), "H2H_FAVORITE", "お得意様", GOOD, "対戦", rec);
				add(res.getAwayBadges(), "H2H_NEMESIS", "天敵", BAD, "対戦", rec);
			} else if (l * 100 >= H2H_DOMINANT_PCT * n) {
				add(res.getAwayBadges(), "H2H_FAVORITE", "お得意様", GOOD, "対戦", rec);
				add(res.getHomeBadges(), "H2H_NEMESIS", "天敵", BAD, "対戦", rec);
			} else if (w - l >= H2H_EDGE_DIFF) {
				add(res.getHomeBadges(), "H2H_EDGE", "対戦成績で優位", GOOD, "対戦", rec);
				add(res.getAwayBadges(), "H2H_WEAK", "対戦成績で苦手", BAD, "対戦", rec);
			} else if (l - w >= H2H_EDGE_DIFF) {
				add(res.getAwayBadges(), "H2H_EDGE", "対戦成績で優位", GOOD, "対戦", rec);
				add(res.getHomeBadges(), "H2H_WEAK", "対戦成績で苦手", BAD, "対戦", rec);
			}
		}
		// 連続（新しい順に数える）
		int homeWin = h2hStreak(games, g -> g[0] > g[1]);
		int awayWin = h2hStreak(games, g -> g[0] < g[1]);
		int homeWinless = h2hStreak(games, g -> g[0] <= g[1]);
		int awayWinless = h2hStreak(games, g -> g[0] >= g[1]);
		if (homeWin >= H2H_WIN_STREAK) {
			add(res.getHomeBadges(), "H2H_WIN_STREAK", "相手に" + homeWin + "連勝中", GOOD, "対戦", "直近の対戦 " + homeWin + "試合連続で勝利");
		}
		if (awayWin >= H2H_WIN_STREAK) {
			add(res.getAwayBadges(), "H2H_WIN_STREAK", "相手に" + awayWin + "連勝中", GOOD, "対戦", "直近の対戦 " + awayWin + "試合連続で勝利");
		}
		if (homeWinless >= H2H_WINLESS) {
			add(res.getHomeBadges(), "H2H_WINLESS", "相手に" + homeWinless + "試合勝ちなし", BAD, "対戦", "直近の対戦 " + homeWinless + "試合 引き分けか敗戦");
		}
		if (awayWinless >= H2H_WINLESS) {
			add(res.getAwayBadges(), "H2H_WINLESS", "相手に" + awayWinless + "試合勝ちなし", BAD, "対戦", "直近の対戦 " + awayWinless + "試合 引き分けか敗戦");
		}
		// 前回対戦
		int[] last = games.get(0);
		HeadToHeadMatchDTO lm = list.get(0);
		String lastText = "前回対戦" + (lm.getMatchTime() != null ? "（" + lm.getMatchTime().substring(0, Math.min(10, lm.getMatchTime().length())) + "）" : "")
				+ " " + home + " " + last[0] + "-" + last[1] + " " + away;
		if (last[0] - last[1] <= -BIG_MARGIN) {
			add(res.getHomeBadges(), "H2H_LAST_BIG_LOSS", "前回対戦は大敗", BAD, "対戦", lastText);
		} else if (last[0] - last[1] >= BIG_MARGIN) {
			add(res.getAwayBadges(), "H2H_LAST_BIG_LOSS", "前回対戦は大敗", BAD, "対戦", lastText);
		} else if (last[0] == last[1]) {
			add(res.getMatchBadges(), "H2H_LAST_DRAW", "前回対戦は引き分け", INFO, "この試合", lastText);
		}
	}

	private static int h2hStreak(List<int[]> games, Predicate<int[]> cond) {
		int n = 0;
		for (int[] g : games) {
			if (!cond.test(g)) {
				break;
			}
			n++;
		}
		return n;
	}

	// =========================================================
	// メンバー（試合直前のラインアップ。2026-12-04 追加）
	// =========================================================
	private void members(UpcomingBadgeResponse res, String country, String league, String home, String away, String at) {
		try {
			PreMatchLineupResponse l = preMatchLineupService.get(country, league, home, away, at);
			if (!l.isFound()) {
				return;
			}
			res.getHomeBadges().addAll(l.getHome().getBadges());
			res.getAwayBadges().addAll(l.getAway().getBadges());
		} catch (Exception e) {
			log.warn("[UpcomingBadge] 試合直前のラインアップを取れませんでした e={}", e.toString());
		}
	}

	// =========================================================
	// 日程（2026-12-04 追加）
	// =========================================================
	private void schedule(UpcomingBadgeResponse res, String country, String league, String home, String away, String at,
			Map<String, List<MatchRow>> matches) {
		if (blank(at)) {
			return;
		}
		CupFatigueResponse cup = null;
		LocalDateTime base;
		try {
			cup = cupFatigueService.get(country, league, home, away, at, CUP_RECENT_DAYS);
			base = LocalDateTime.parse(cup.getBaseTime(), MINUTE);
		} catch (Exception e) {
			log.warn("[UpcomingBadge] 大会の試合を取れませんでした e={}", e.toString());
			return;
		}
		LocalDate day = base.toLocalDate();
		scheduleTeam(res.getHomeBadges(), matches.get(norm(home)), cup != null ? cup.getHome() : null, day);
		scheduleTeam(res.getAwayBadges(), matches.get(norm(away)), cup != null ? cup.getAway() : null, day);
	}

	private void scheduleTeam(List<TeamBadgeDTO> out, List<MatchRow> all, CupFatigueResponse.TeamFatigue cup, LocalDate day) {
		Long gap = null;
		String lastText = null;
		if (all != null) {
			for (MatchRow m : all) {
				if (m.getMatchDate() == null || !m.getMatchDate().isBefore(day)) {
					continue;
				}
				long dd = ChronoUnit.DAYS.between(m.getMatchDate(), day);
				if (gap == null || dd < gap) {
					gap = dd;
					lastText = "リーグ戦 第" + m.getRoundNo() + "節（" + m.getMatchDate() + "）";
				}
			}
		}
		if (cup != null) {
			for (CupFatigueResponse.CupMatch c : cup.getRecent()) {
				long dd = c.getDays();
				if (dd <= 0 || dd > CUP_RECENT_DAYS) {
					continue;
				}
				String name = nvl(c.getCompetitionName()) + (blank(c.getRound()) ? "" : " " + c.getRound());
				add(out, "AFTER_CUP", "カップ戦直後", INFO, "日程", dd + "日前に " + name.trim()
						+ (blank(c.getOpponent()) ? "" : "（vs " + c.getOpponent() + "）"));
				if (gap == null || dd < gap) {
					gap = dd;
					lastText = name.trim() + "（" + nvl(c.getKickoff()) + "）";
				}
				break; // 新しい順なので最初の 1 試合だけ
			}
		}
		if (gap != null && gap >= 1 && gap - 1 <= CONGESTED_REST_DAYS) {
			add(out, "CONGESTED", "過密日程（中" + (gap - 1) + "日）", BAD, "日程", "直前の試合: " + lastText);
		}
	}

	// =========================================================
	// チームの試合から（流れ・前節・今季）
	// =========================================================
	private List<TeamBadgeDTO> teamBadges(String country, String league, String season, String team, String venue,
			Integer round, List<String> notes, Map<String, int[]> lastRank, Map<String, List<MatchRow>> matches) {
		List<TeamBadgeDTO> out = new ArrayList<>();
		List<MatchRow> all = repository.findMatches(country, league, season, team);
		matches.put(norm(team), all);
		Map<Integer, MatchRow> byRound = new LinkedHashMap<>();
		for (MatchRow r : all) {
			byRound.put(r.getRoundNo(), r); // 同じラウンドが 2 つあれば後（新しい試合日時）
		}

		boolean ordered = round != null && round > 1;
		if (round == null) {
			addNote(notes, "ラウンドが分からないため、連勝・前節などのアイコンは出していません");
		} else if (all.stream().anyMatch(r -> r.getRoundNo() >= round)) {
			ordered = false;
			addNote(notes, team + ": 第" + round + "節より後の試合がすでにある（延期試合など）ため、連勝・前節などのアイコンは出していません");
		}

		// 予定の試合より前（ラウンド N 未満）の試合
		List<MatchRow> before = new ArrayList<>();
		for (MatchRow r : byRound.values()) {
			if (round == null || r.getRoundNo() < round) {
				before.add(r);
			}
		}

		if (ordered) {
			int prevRound = round - 1;
			MatchRow prev = byRound.get(prevRound);
			if (prev == null) {
				addNote(notes, team + ": 前節（第" + prevRound + "節）がまだ反映されていないため、連勝・前節などのアイコンは出していません");
			} else {
				boolean fullSeason = true;
				for (int r = 1; r <= prevRound; r++) {
					if (!byRound.containsKey(r)) {
						fullSeason = false;
						break;
					}
				}
				if (prev.getTeamRank() != null && prev.getTeamRank() > 0) {
					lastRank.put(norm(team), new int[] { prev.getTeamRank(), prevRound });
					// 前節から順位上昇 / 下降（前々節の順位と比べる。2026-12-04 追加）
					MatchRow prev2 = byRound.get(prevRound - 1);
					if (prev2 != null && prev2.getTeamRank() != null && prev2.getTeamRank() > 0
							&& !prev2.getTeamRank().equals(prev.getTeamRank())) {
						boolean up = prev.getTeamRank() < prev2.getTeamRank();
						add(out, up ? "RANK_UP" : "RANK_DOWN", up ? "前節から順位上昇" : "前節から順位下降", up ? GOOD : BAD, "順位",
								"第" + (prevRound - 1) + "節 " + prev2.getTeamRank() + "位 → 第" + prevRound + "節 " + prev.getTeamRank() + "位");
					}
				}
				streaks(out, byRound, prevRound, venue);
				previous(out, byRound, prev, prevRound, before, fullSeason);
				if (fullSeason) {
					season(out, before, venue);
				}
			}
		}
		rates(out, before);
		return out;
	}

	/** 流れ（連続記録） */
	private void streaks(List<TeamBadgeDTO> out, Map<Integer, MatchRow> byRound, int prevRound, String venue) {
		int win = streak(byRound, prevRound, r -> "W".equals(r.getResult()));
		int lose = streak(byRound, prevRound, r -> "L".equals(r.getResult()));
		int unbeaten = streak(byRound, prevRound, r -> !"L".equals(r.getResult()));
		int winless = streak(byRound, prevRound, r -> !"W".equals(r.getResult()));
		int draw = streak(byRound, prevRound, r -> "D".equals(r.getResult()));
		int multi = streak(byRound, prevRound, r -> r.getGoalsFor() >= 2);
		int scoring = streak(byRound, prevRound, r -> r.getGoalsFor() > 0);
		int clean = streak(byRound, prevRound, r -> r.getGoalsAgainst() == 0);
		int noScore = streak(byRound, prevRound, r -> r.getGoalsFor() == 0);
		int conceding = streak(byRound, prevRound, r -> r.getGoalsAgainst() > 0);
		int multiConceded = streak(byRound, prevRound, r -> r.getGoalsAgainst() >= 2);
		int firstFor = streak(byRound, prevRound, r -> "T".equals(r.getFirstGoal()));
		int firstAgainst = streak(byRound, prevRound, r -> "O".equals(r.getFirstGoal()));

		// 開幕から続いているときは「開幕」（2026-12-04 追加）
		if (win >= STREAK_WIN) {
			add(out, "WIN_STREAK", win == prevRound ? "開幕" + win + "連勝" : win + "連勝中", GOOD, "流れ",
					range(prevRound, win) + " " + win + "試合連続で勝利");
		}
		if (lose >= STREAK_LOSE) {
			add(out, "LOSE_STREAK", lose == prevRound ? "開幕" + lose + "連敗" : lose + "連敗中", BAD, "流れ",
					range(prevRound, lose) + " " + lose + "試合連続で敗戦");
		}
		if (unbeaten >= STREAK_UNBEATEN && unbeaten > win) {
			add(out, "UNBEATEN_STREAK", unbeaten == prevRound ? "開幕" + unbeaten + "試合無敗" : unbeaten + "試合無敗中", GOOD, "流れ",
					range(prevRound, unbeaten) + " 勝ちか引き分け");
		}
		if (winless >= STREAK_WINLESS && winless > lose) {
			add(out, "WINLESS_STREAK", winless == prevRound ? "開幕" + winless + "試合勝ちなし" : winless + "試合勝ちなし", BAD, "流れ",
					range(prevRound, winless) + " 引き分けか敗戦");
		}
		if (draw >= STREAK_DRAW) {
			add(out, "DRAW_STREAK", draw + "試合連続ドロー", INFO, "流れ", range(prevRound, draw) + " " + draw + "試合連続で引き分け");
		}
		if (multi >= STREAK_MULTI_GOAL) {
			add(out, "MULTI_GOAL_STREAK", multi + "試合連続複数得点", GOOD, "流れ", range(prevRound, multi) + " 毎試合2点以上");
		}
		if (scoring >= STREAK_SCORING && scoring > multi) {
			add(out, "SCORING_STREAK", scoring + "試合連続得点中", GOOD, "流れ", range(prevRound, scoring) + " 毎試合得点");
		}
		if (clean >= STREAK_CLEAN_SHEET) {
			add(out, "CLEAN_SHEET_STREAK", clean + "試合連続クリーンシート", GOOD, "流れ", range(prevRound, clean) + " 毎試合失点0");
		}
		if (noScore >= STREAK_NO_SCORE) {
			add(out, "NO_SCORE_STREAK", noScore + "試合無得点中", BAD, "流れ", range(prevRound, noScore) + " 毎試合得点0");
		}
		if (multiConceded >= STREAK_MULTI_CONCEDED) {
			add(out, "MULTI_CONCEDED_STREAK", multiConceded + "試合連続複数失点", BAD, "流れ", range(prevRound, multiConceded) + " 毎試合2失点以上");
		}
		if (conceding >= STREAK_CONCEDING && conceding > multiConceded) {
			add(out, "CONCEDING_STREAK", conceding + "試合連続失点中", BAD, "流れ", range(prevRound, conceding) + " 毎試合失点");
		}
		if (firstFor >= STREAK_FIRST_GOAL) {
			add(out, "FIRST_GOAL_STREAK", firstFor + "試合連続先制", GOOD, "流れ", range(prevRound, firstFor) + " 毎試合先に得点");
		}
		if (firstAgainst >= STREAK_FIRST_GOAL) {
			add(out, "CONCEDED_FIRST_STREAK", firstAgainst + "試合連続先制される", BAD, "流れ", range(prevRound, firstAgainst) + " 毎試合先に失点");
		}

		// ホーム / アウェーだけの連続（この試合の会場の分だけ。2026-12-04 追加）
		String place = "H".equals(venue) ? "ホーム" : "アウェー";
		int vw = venueStreak(byRound, prevRound, venue, r -> "W".equals(r.getResult()));
		int vl = venueStreak(byRound, prevRound, venue, r -> "L".equals(r.getResult()));
		int vu = venueStreak(byRound, prevRound, venue, r -> !"L".equals(r.getResult()));
		int vwl = venueStreak(byRound, prevRound, venue, r -> !"W".equals(r.getResult()));
		if (vw >= VENUE_STREAK_WIN) {
			add(out, venue + "_WIN_STREAK", place + vw + "連勝中", GOOD, "流れ", place + "の試合 " + vw + "試合連続で勝利");
		}
		if (vl >= VENUE_STREAK_LOSE) {
			add(out, venue + "_LOSE_STREAK", place + vl + "連敗中", BAD, "流れ", place + "の試合 " + vl + "試合連続で敗戦");
		}
		if (vu >= VENUE_STREAK_UNBEATEN && vu > vw) {
			add(out, venue + "_UNBEATEN_STREAK", place + vu + "試合無敗中", GOOD, "流れ", place + "の試合 " + vu + "試合 勝ちか引き分け");
		}
		if (vwl >= VENUE_STREAK_WINLESS && vwl > vl) {
			add(out, venue + "_WINLESS_STREAK", place + vwl + "試合勝ちなし", BAD, "流れ", place + "の試合 " + vwl + "試合 引き分けか敗戦");
		}

		// 逆襲（連敗のあとの連勝）・復調気配（長い勝ちなしのあとの負けなし）（2026-12-04 追加）
		boolean counter = false;
		if (win >= 2 && prevRound - win >= 1) {
			int l = streak(byRound, prevRound - win, r -> "L".equals(r.getResult()));
			if (l >= COMEBACK_RUN_LOSES) {
				counter = true;
				add(out, "COUNTER_ATTACK", "逆襲", GOOD, "流れ", l + "連敗のあと " + win + "連勝（" + range(prevRound, win) + "）");
			}
		}
		if (!counter && unbeaten >= 2 && unbeaten < STREAK_UNBEATEN && prevRound - unbeaten >= 1) {
			boolean anyWin = false;
			for (int r = prevRound; r > prevRound - unbeaten; r--) {
				if ("W".equals(byRound.get(r).getResult())) {
					anyWin = true;
				}
			}
			int wl = streak(byRound, prevRound - unbeaten, r -> !"W".equals(r.getResult()));
			if (anyWin && wl >= RECOVER_RUN_WINLESS) {
				add(out, "RECOVERING", "復調気配", GOOD, "流れ", wl + "試合勝ちなしのあと " + unbeaten + "試合負けなし（" + range(prevRound, unbeaten) + "）");
			}
		}

		// 直近5試合（5試合すべて反映済みのときだけ）
		boolean last5 = prevRound >= 5;
		int w5 = 0;
		for (int r = prevRound; last5 && r > prevRound - 5; r--) {
			MatchRow m = byRound.get(r);
			if (m == null) {
				last5 = false;
			} else if ("W".equals(m.getResult())) {
				w5++;
			}
		}
		if (last5 && w5 >= LAST5_WINS && win < 5) {
			add(out, "LAST5_GOOD", "直近5試合で" + w5 + "勝", GOOD, "流れ", "第" + (prevRound - 4) + "〜" + prevRound + "節");
		}
		// 低迷中（直近5試合で1勝以下。5試合勝ちなし・5連敗のアイコンが出ているときは重ねない。2026-11-28 追加）
		if (last5 && w5 <= LAST5_BAD_WINS && winless < STREAK_WINLESS && lose < 5) {
			int d5 = 0;
			int l5 = 0;
			for (int r = prevRound; r > prevRound - 5; r--) {
				String res5 = byRound.get(r).getResult();
				if ("D".equals(res5)) {
					d5++;
				} else if ("L".equals(res5)) {
					l5++;
				}
			}
			add(out, "LAST5_BAD", "低迷中", BAD, "流れ", "第" + (prevRound - 4) + "〜" + prevRound + "節 " + w5 + "勝" + d5 + "分" + l5 + "敗");
		}
		// 上り調子 / 下り坂（直近5試合とその前の5試合の勝ち点。10試合すべて反映済みのときだけ。2026-12-04 追加）
		if (prevRound >= 10) {
			int recent = 0;
			int older = 0;
			boolean ok = true;
			for (int r = prevRound; r > prevRound - 10; r--) {
				MatchRow m = byRound.get(r);
				if (m == null) {
					ok = false;
					break;
				}
				if (r > prevRound - 5) {
					recent += points(m);
				} else {
					older += points(m);
				}
			}
			String detail = "直近5試合の勝ち点" + recent + "（その前の5試合は" + older + "）";
			if (ok && recent - older >= FORM_POINTS_DIFF) {
				add(out, "FORM_UP", "上り調子", GOOD, "流れ", detail);
			} else if (ok && older - recent >= FORM_POINTS_DIFF) {
				add(out, "FORM_DOWN", "下り坂", BAD, "流れ", detail);
			}
		}
	}

	/**
	 * 前節から遡って条件が続く試合数。連続の始まりが確定しない（手前の節が欠けている）ときは 0（出さない）。
	 */
	static int streak(Map<Integer, MatchRow> byRound, int prevRound, Predicate<MatchRow> cond) {
		int n = 0;
		for (int r = prevRound; ; r--) {
			if (r <= 0) {
				return n; // 1 節目から続いている
			}
			MatchRow m = byRound.get(r);
			if (m == null) {
				return 0; // 欠けている → 本当の長さが分からない
			}
			if (!cond.test(m)) {
				return n; // 1 つ前の節で途切れている（確定）
			}
			n++;
		}
	}

	/**
	 * ホーム（またはアウェー）の試合だけで、前節から遡って条件が続く試合数（2026-12-04 追加）。
	 * 間の節が 1 つでも欠けていれば 0（その節がこの会場の試合だったか分からないため）。
	 */
	static int venueStreak(Map<Integer, MatchRow> byRound, int prevRound, String venue, Predicate<MatchRow> cond) {
		int n = 0;
		for (int r = prevRound; ; r--) {
			if (r <= 0) {
				return n;
			}
			MatchRow m = byRound.get(r);
			if (m == null) {
				return 0;
			}
			if (!venue.equals(m.getHa())) {
				continue;
			}
			if (!cond.test(m)) {
				return n;
			}
			n++;
		}
	}

	/** 前節 */
	private void previous(List<TeamBadgeDTO> out, Map<Integer, MatchRow> byRound, MatchRow prev, int prevRound,
			List<MatchRow> before, boolean fullSeason) {
		boolean won = "W".equals(prev.getResult());
		boolean lost = "L".equals(prev.getResult());
		boolean h = "H".equals(prev.getHa());
		String vs = "前節（第" + prevRound + "節）" + (h ? "ホーム" : "アウェー") + " vs "
				+ nvl(prev.getOpponent()) + " " + prev.getGoalsFor() + "-" + prev.getGoalsAgainst();
		if (won && fullSeason) {
			long wins = before.stream().filter(m -> "W".equals(m.getResult())).count();
			long haWins = before.stream().filter(m -> "W".equals(m.getResult()) && prev.getHa().equals(m.getHa())).count();
			if (wins == 1) {
				add(out, "PREV_FIRST_WIN", "今シーズン初勝利", GOOD, "前節", vs);
			} else if (haWins == 1) {
				add(out, h ? "PREV_HOME_FIRST_WIN" : "PREV_AWAY_FIRST_WIN", h ? "ホーム初勝利" : "アウェー初勝利", GOOD, "前節", vs);
			}
		}
		// 初黒星（2026-12-04 追加）
		if (lost && fullSeason) {
			long losses = before.stream().filter(m -> "L".equals(m.getResult())).count();
			long haLosses = before.stream().filter(m -> "L".equals(m.getResult()) && prev.getHa().equals(m.getHa())).count();
			if (losses == 1) {
				add(out, "PREV_FIRST_LOSS", "今シーズン初黒星", BAD, "前節", vs);
			} else if (haLosses == 1) {
				add(out, h ? "PREV_HOME_FIRST_LOSS" : "PREV_AWAY_FIRST_LOSS", h ? "ホーム初黒星" : "アウェー初黒星", BAD, "前節", vs);
			}
		}
		if (won && prev.isFlowKnown() && prev.isEverTrailed()) {
			add(out, "PREV_COMEBACK_WIN", "前節逆転勝ち", GOOD, "前節", vs);
		}
		int diff = prev.getGoalsFor() - prev.getGoalsAgainst();
		if (diff >= BIG_MARGIN) {
			add(out, "PREV_BIG_WIN", "大勝直後", GOOD, "前節", vs);
		} else if (diff <= -BIG_MARGIN) {
			add(out, "PREV_BIG_LOSS", "大敗直後", BAD, "前節", vs);
		}
		if (won && prev.getGoalsAgainst() == 0 && diff < BIG_MARGIN) {
			add(out, "PREV_CLEAN_WIN", "前節完封勝利", GOOD, "前節", vs);
		}
		if (prevRound >= 2) {
			// 久々の勝利・X試合ぶりの得点・X試合ぶりの無失点（2026-12-04 追加）
			boolean longWait = false;
			if (won) {
				int wl = streak(byRound, prevRound - 1, m -> !"W".equals(m.getResult()));
				if (wl >= LONG_WAIT_WIN) {
					longWait = true;
					add(out, "PREV_LONG_AWAITED_WIN", "久々の勝利（" + (wl + 1) + "試合ぶり）", GOOD, "前節", vs);
				}
			}
			if (prev.getGoalsFor() > 0) {
				int ns = streak(byRound, prevRound - 1, m -> m.getGoalsFor() == 0);
				if (ns >= LONG_WAIT_GOAL) {
					add(out, "PREV_LONG_AWAITED_GOAL", (ns + 1) + "試合ぶりの得点", GOOD, "前節", vs);
				}
			}
			if (prev.getGoalsAgainst() == 0) {
				int cs = streak(byRound, prevRound - 1, m -> m.getGoalsAgainst() > 0);
				if (cs >= LONG_WAIT_CLEAN) {
					add(out, "PREV_LONG_AWAITED_CLEAN", (cs + 1) + "試合ぶりの無失点", GOOD, "前節", vs);
				}
			}
			// 前節で連敗・連勝が止まった（前々節までの連続。始まりが確定しているときだけ）
			if (!lost && !longWait) {
				int l = streak(byRound, prevRound - 1, m -> "L".equals(m.getResult()));
				if (l >= STREAK_STOPPED) {
					add(out, "PREV_STOP_LOSING", "前節で連敗ストップ（" + l + "連敗）", GOOD, "前節", vs);
				}
			}
			if (!won) {
				int w = streak(byRound, prevRound - 1, m -> "W".equals(m.getResult()));
				if (w >= BIG_STREAK) {
					add(out, "PREV_STOP_WINNING", "大型連勝後の試合（" + w + "連勝ストップ）", BAD, "前節", vs);
				} else if (w >= STREAK_STOPPED) {
					add(out, "PREV_STOP_WINNING", "前節で連勝ストップ（" + w + "連勝）", BAD, "前節", vs);
				}
			}
		}
	}

	/** 今季（1〜N−1 節がすべて反映済みのときだけ） */
	private void season(List<TeamBadgeDTO> out, List<MatchRow> before, String venue) {
		long games = before.size();
		long wins = before.stream().filter(m -> "W".equals(m.getResult())).count();
		if (wins == 0 && games >= WINLESS_SEASON_GAMES) {
			add(out, "SEASON_WINLESS", "今季未勝利（" + games + "試合）", BAD, "今季", "今季まだ勝ちがない（初勝利がかかる）");
		}
		// この試合の会場（ホームチームはホーム戦、アウェーチームはアウェー戦）の成績
		String place = "H".equals(venue) ? "ホーム" : "アウェー";
		List<MatchRow> v = before.stream().filter(m -> venue.equals(m.getHa())).collect(Collectors.toList());
		long vw = v.stream().filter(m -> "W".equals(m.getResult())).count();
		long vl = v.stream().filter(m -> "L".equals(m.getResult())).count();
		long vd = v.size() - vw - vl;
		String rec = place + " " + v.size() + "試合 " + vw + "勝" + vd + "分" + vl + "敗";
		if (v.size() >= VENUE_MIN_GAMES) {
			if (vl == 0 && vw == v.size()) {
				add(out, venue + "_ALL_WIN", place + "で全勝", GOOD, "今季", rec);
			} else if (vl == 0) {
				add(out, venue + "_UNBEATEN", place + "で負けなし", GOOD, "今季", rec);
			} else if (vw == 0) {
				add(out, venue + "_WINLESS", place + "で勝ちなし", BAD, "今季", rec);
			} else if (v.size() >= VENUE_RATE_MIN_GAMES && vw * 100 >= (long) VENUE_WIN_PCT * v.size()) {
				add(out, venue + "_HIGH_WIN_RATE", place + "で勝率高い（" + (vw * 100 / v.size()) + "%）", GOOD, "今季", rec);
			}
		}
	}

	/** 割合で判定するもの（反映済みの試合だけで判定） */
	private void rates(List<TeamBadgeDTO> out, List<MatchRow> before) {
		String[][] phases = { { "FIRST", "シーズン前半戦" }, { "MID", "シーズン中盤戦" }, { "LAST", "シーズン後半戦" } };
		for (String[] p : phases) {
			List<MatchRow> ps = before.stream().filter(m -> p[0].equals(m.getPhase())).collect(Collectors.toList());
			long w = ps.stream().filter(m -> "W".equals(m.getResult())).count();
			String detail = p[1] + "（シーズンの3分の1ずつ） " + ps.size() + "試合 " + w + "勝";
			if (ps.size() >= PHASE_MIN_GAMES && w * 100 >= (long) PHASE_WIN_PCT * ps.size()) {
				add(out, "PHASE_" + p[0], p[1] + "好調", GOOD, "今季", detail);
			} else if (ps.size() >= PHASE_MIN_GAMES && w * 100 <= (long) PHASE_BAD_WIN_PCT * ps.size()) {
				add(out, "PHASE_" + p[0] + "_BAD", p[1] + "低迷", BAD, "今季", detail);
			}
		}
		List<MatchRow> wins = before.stream().filter(m -> "W".equals(m.getResult()) && m.isFlowKnown()).collect(Collectors.toList());
		long cb = wins.stream().filter(MatchRow::isEverTrailed).count();
		if (wins.size() >= COMEBACK_MIN_WINS && cb * 100 >= (long) COMEBACK_PCT * wins.size() && cb > 0) {
			add(out, "COMEBACK_STRONG", "逆転勝ち多い", GOOD, "今季", "勝ち " + wins.size() + "試合のうち逆転勝ち " + cb + "試合");
		}
		// 先制したとき
		List<MatchRow> first = before.stream().filter(m -> "T".equals(m.getFirstGoal())).collect(Collectors.toList());
		long firstLose = first.stream().filter(m -> "L".equals(m.getResult())).count();
		long firstWin = first.stream().filter(m -> "W".equals(m.getResult())).count();
		String firstRec = "先制した " + first.size() + "試合 " + firstWin + "勝" + (first.size() - firstWin - firstLose) + "分" + firstLose + "敗";
		if (first.size() >= FIRST_GOAL_MIN && firstLose == 0) {
			add(out, firstWin == first.size() ? "FIRST_GOAL_ALL_WIN" : "FIRST_GOAL_UNBEATEN",
					firstWin == first.size() ? "先制すると全勝" : "先制すると負けない", GOOD, "今季", firstRec);
		} else if (first.size() >= FIRST_GOAL_MIN && firstWin * 100 >= (long) FIRST_GOAL_WIN_PCT * first.size()) {
			add(out, "FIRST_GOAL_HIGH_WIN", "先制時の勝率高い（" + (firstWin * 100 / first.size()) + "%）", GOOD, "今季", firstRec);
		}
		// 先制されたとき（2026-12-04 追加）
		List<MatchRow> conceded = before.stream().filter(m -> "O".equals(m.getFirstGoal())).collect(Collectors.toList());
		long cLose = conceded.stream().filter(m -> "L".equals(m.getResult())).count();
		long cWin = conceded.stream().filter(m -> "W".equals(m.getResult())).count();
		String cRec = "先制された " + conceded.size() + "試合 " + cWin + "勝" + (conceded.size() - cWin - cLose) + "分" + cLose + "敗";
		if (conceded.size() >= FIRST_GOAL_MIN && cLose * 100 >= (long) CONCEDED_FIRST_LOSE_PCT * conceded.size()) {
			add(out, "CONCEDED_FIRST_WEAK", "先制されると弱い", BAD, "今季", cRec);
		} else if (conceded.size() >= FIRST_GOAL_MIN && (conceded.size() - cLose) * 100 >= (long) CONCEDED_FIRST_NOT_LOSE_PCT * conceded.size()) {
			add(out, "RESILIENT", "逆境に強い", GOOD, "今季", cRec);
		}

		int n = before.size();
		if (n >= RATE_MIN_GAMES) {
			long cleanWins = before.stream().filter(m -> "W".equals(m.getResult()) && m.getGoalsAgainst() == 0).count();
			long draws = before.stream().filter(m -> "D".equals(m.getResult())).count();
			int gf = before.stream().mapToInt(MatchRow::getGoalsFor).sum();
			int ga = before.stream().mapToInt(MatchRow::getGoalsAgainst).sum();
			if (cleanWins * 100 >= (long) CLEAN_WIN_PCT * n) {
				add(out, "CLEAN_WINS_MANY", "完封勝ち多い", GOOD, "今季", n + "試合のうち完封勝ち " + cleanWins + "試合");
			}
			if (draws * 100 >= (long) DRAW_PCT * n) {
				add(out, "DRAWS_MANY", "ドローが多い", INFO, "今季", n + "試合のうち引き分け " + draws + "試合");
			}
			if (gf >= NO_GUARD_AVG * n && ga >= NO_GUARD_AVG * n) {
				add(out, "NO_GUARD", "ノーガード", INFO, "今季", n + "試合で " + gf + "得点・" + ga + "失点（どちらも1試合平均" + NO_GUARD_AVG + "以上）");
			}
			// 接戦（1 点差以内）
			List<MatchRow> close = before.stream().filter(m -> Math.abs(m.getGoalsFor() - m.getGoalsAgainst()) <= 1)
					.collect(Collectors.toList());
			long clw = close.stream().filter(m -> "W".equals(m.getResult())).count();
			long cll = close.stream().filter(m -> "L".equals(m.getResult())).count();
			String closeRec = "1点差以内の " + close.size() + "試合 " + clw + "勝" + (close.size() - clw - cll) + "分" + cll + "敗";
			if (close.size() >= CLOSE_MIN_GAMES && clw * 100 >= (long) CLOSE_WIN_PCT * close.size() && clw > cll) {
				add(out, "CLOSE_STRONG", "接戦に強い", GOOD, "今季", closeRec);
			} else if (close.size() >= CLOSE_MIN_GAMES && cll * 100 >= (long) CLOSE_LOSE_PCT * close.size() && cll > clw) {
				add(out, "CLOSE_WEAK", "接戦に弱い", BAD, "今季", closeRec);
			}
			// 前半 / 後半（前半のスコアが分かる試合だけ）
			List<MatchRow> ht = before.stream().filter(m -> m.getGoalsFor1st() != null && m.getGoalsAgainst1st() != null)
					.collect(Collectors.toList());
			if (ht.size() >= RATE_MIN_GAMES) {
				int d1 = 0;
				int d2 = 0;
				for (MatchRow m : ht) {
					d1 += m.getGoalsFor1st() - m.getGoalsAgainst1st();
					d2 += (m.getGoalsFor() - m.getGoalsFor1st()) - (m.getGoalsAgainst() - m.getGoalsAgainst1st());
				}
				String halfRec = ht.size() + "試合で 前半の得失点差 " + signed(d1) + "・後半 " + signed(d2);
				if (d1 >= HALF_DIFF_AVG * ht.size() && d1 > d2) {
					add(out, "FIRST_HALF_STRONG", "前半に強い", GOOD, "今季", halfRec);
				} else if (d2 >= HALF_DIFF_AVG * ht.size() && d2 > d1) {
					add(out, "SECOND_HALF_STRONG", "後半に強い", GOOD, "今季", halfRec);
				}
			}
		}
		// 内弁慶（ホームは強いのにアウェーは勝てない）
		List<MatchRow> hm = before.stream().filter(m -> "H".equals(m.getHa())).collect(Collectors.toList());
		List<MatchRow> am = before.stream().filter(m -> "A".equals(m.getHa())).collect(Collectors.toList());
		long hw = hm.stream().filter(m -> "W".equals(m.getResult())).count();
		long aw = am.stream().filter(m -> "W".equals(m.getResult())).count();
		if (hm.size() >= VENUE_MIN_GAMES && am.size() >= VENUE_MIN_GAMES && hw * 100 >= (long) HOME_BIAS_HOME_PCT * hm.size()
				&& aw * 100 <= (long) HOME_BIAS_AWAY_PCT * am.size()) {
			add(out, "HOME_BIAS", "内弁慶", INFO, "今季", "ホーム " + hm.size() + "試合 " + hw + "勝・アウェー " + am.size() + "試合 " + aw + "勝");
		}
	}

	// =========================================================
	// リーグ順位・スタイル
	// =========================================================
	private void addRank(List<TeamBadgeDTO> out, Rank def, List<MetricRow> rows, String team) {
		List<MetricRow> valid = rows.stream().filter(r -> r.getMatchCount() >= RANK_MIN_MATCHES).collect(Collectors.toList());
		if (valid.size() < RANK_MIN_TEAMS) {
			return;
		}
		MetricRow mine = null;
		for (MetricRow r : valid) {
			if (norm(r.getTeam()).equals(norm(team))) {
				mine = r;
				break;
			}
		}
		if (mine == null) {
			return;
		}
		// 多いほうの順位で、値が 0 以下（逆転勝ち 0 回など）のときは出さない（2026-12-04 追加）
		if (def.high && mine.getValue().signum() <= 0) {
			return;
		}
		BigDecimal best = null;
		for (MetricRow r : valid) {
			if (best == null || (def.high ? r.getValue().compareTo(best) > 0 : r.getValue().compareTo(best) < 0)) {
				best = r.getValue();
			}
		}
		if (best == null) {
			return;
		}
		if (mine.getValue().compareTo(best) != 0) {
			// 2 位以下（labelN があるものだけ。RANK_WITHIN 位まで。2026-11-28 追加）
			if (def.labelN == null) {
				return;
			}
			final BigDecimal mv = mine.getValue();
			long better = valid.stream()
					.filter(r -> def.high ? r.getValue().compareTo(mv) > 0 : r.getValue().compareTo(mv) < 0).count();
			int pos = (int) better + 1;
			if (pos > RANK_WITHIN) {
				return;
			}
			long same = valid.stream().filter(r -> r.getValue().compareTo(mv) == 0).count();
			add(out, def.name(), String.format(def.labelN, pos) + (same > 1 ? "（タイ）" : ""), def.tone, "リーグ順位",
					fmt(mine.getValue()) + " " + def.unit + "（" + valid.size() + "チーム中・" + mine.getMatchCount() + "試合）");
			return;
		}
		final BigDecimal top = best;
		long ties = valid.stream().filter(r -> r.getValue().compareTo(top) == 0).count();
		String label = def.label + (ties > 1 ? "（タイ）" : "");
		add(out, def.name(), label, def.tone, "リーグ順位",
				fmt(mine.getValue()) + " " + def.unit + "（" + valid.size() + "チーム中・" + mine.getMatchCount() + "試合）");
	}

	/** 攻撃寄り / 守備寄り（得点・失点の 1 試合平均をリーグ平均と比べる。2026-12-04 追加） */
	private void addTilt(List<TeamBadgeDTO> out, List<MetricRow> gf, List<MetricRow> ga, String team) {
		if (gf == null || ga == null) {
			return;
		}
		double avgF = avg(gf);
		double avgA = avg(ga);
		MetricRow f = find(gf, team);
		MetricRow a = find(ga, team);
		if (avgF <= 0 || avgA <= 0 || f == null || a == null || f.getMatchCount() < RATE_MIN_GAMES) {
			return;
		}
		double tf = f.getValue().doubleValue();
		double ta = a.getValue().doubleValue();
		String detail = "1試合平均 " + fmt(f.getValue()) + "得点・" + fmt(a.getValue()) + "失点（リーグ平均 "
				+ fmt(BigDecimal.valueOf(avgF)) + "・" + fmt(BigDecimal.valueOf(avgA)) + "）";
		if (tf >= avgF * TILT_RATIO && ta >= avgA) {
			add(out, "TILT_ATTACK", "攻撃寄りのチーム", INFO, "スタイル", detail);
		} else if (ta * TILT_RATIO <= avgA && tf <= avgF) {
			add(out, "TILT_DEFENSE", "守備寄りのチーム", INFO, "スタイル", detail);
		}
	}

	private static double avg(List<MetricRow> rows) {
		List<MetricRow> v = rows.stream().filter(r -> r.getMatchCount() >= RANK_MIN_MATCHES).collect(Collectors.toList());
		if (v.size() < RANK_MIN_TEAMS) {
			return 0;
		}
		return v.stream().mapToDouble(r -> r.getValue().doubleValue()).average().orElse(0);
	}

	private static MetricRow find(List<MetricRow> rows, String team) {
		for (MetricRow r : rows) {
			if (norm(r.getTeam()).equals(norm(team))) {
				return r;
			}
		}
		return null;
	}

	private void addStyle(List<TeamBadgeDTO> out, String style) {
		if (!blank(style)) {
			add(out, "STYLE", "スタイル: " + style.trim(), INFO, "スタイル", "今季の試合のボール保持・パス・守備の数値から分類");
		}
	}

	// =========================================================
	// 小物
	// =========================================================
	private static void add(List<TeamBadgeDTO> out, String code, String label, String tone, String category, String detail) {
		out.add(new TeamBadgeDTO(code, label, tone, category, detail));
	}

	private static void addNote(List<String> notes, String note) {
		if (!notes.contains(note)) {
			notes.add(note);
		}
	}

	private static int points(MatchRow m) {
		return "W".equals(m.getResult()) ? 3 : "D".equals(m.getResult()) ? 1 : 0;
	}

	private static String signed(int v) {
		return v > 0 ? "+" + v : String.valueOf(v);
	}

	private static String range(int prevRound, int n) {
		return n <= 1 ? "第" + prevRound + "節" : "第" + (prevRound - n + 1) + "〜" + prevRound + "節";
	}

	static Integer parseRound(String label) {
		if (label == null) {
			return null;
		}
		String s = Normalizer.normalize(label, Normalizer.Form.NFKC);
		Matcher m = ROUND.matcher(s);
		if (m.find()) {
			return Integer.valueOf(m.group(1));
		}
		return s.trim().matches("\\d+") ? Integer.valueOf(s.trim()) : null;
	}

	private static String fmt(BigDecimal v) {
		return v.setScale(v.abs().compareTo(BigDecimal.TEN) >= 0 ? 1 : 2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
	}

	private static String norm(String s) {
		return s == null ? "" : Normalizer.normalize(s.trim(), Normalizer.Form.NFKC);
	}

	private static String nvl(String s) {
		return s == null ? "" : s;
	}

	private static boolean blank(String s) {
		return s == null || s.isBlank();
	}
}
