package dev.web.api.upcomingDetail.preMatch;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;

import dev.web.api.upcomingDetail.preMatch.PreMatchLineupResponse.Missing;
import dev.web.api.upcomingDetail.preMatch.PreMatchLineupResponse.Player;
import dev.web.api.upcomingDetail.preMatch.PreMatchLineupResponse.TeamLineup;
import dev.web.api.upcomingDetail.upcomingDetailDTO.TeamBadgeDTO;
import dev.web.repository.bm.PreMatchHistoryRepository;
import dev.web.repository.bm.PreMatchHistoryRepository.CoachRow;
import dev.web.repository.bm.PreMatchHistoryRepository.LineupRow;
import dev.web.repository.master.PreMatchMasterRepository;
import lombok.RequiredArgsConstructor;

/**
 * 試合直前のスタメン・控え・欠場者（2026-12-04 追加）
 *
 * <h2>元データ</h2>
 * スクレイパー B019（キックオフの 20 分前に 1 回。確定スタメンがまだならキックオフまで 5 分ごとに取り直す）が書く
 * s3://aws-s3-pre-match-data/lineups/&lt;試合ID&gt;.json。試合ID は試合予定マスタ（future_master）から国・ホーム・アウェー・日時で引く。
 *
 * <h2>メンバーのアイコン（チームの最近 {@value #HISTORY_MATCHES} 試合。B016 の試合詳細で取れた試合だけ）</h2>
 * <ul>
 *   <li>怪我人続出: 負傷の欠場者が {@value #INJURY_MANY} 人以上</li>
 *   <li>主力欠場: 欠場者のうち、最近の試合の半分以上（かつ {@value #KEY_MIN_STARTS} 試合以上）でスタメンだった選手</li>
 *   <li>出場停止選手あり: 理由が出場停止（カード）の欠場者がいる</li>
 *   <li>エース復帰: 確定スタメンに、最近の試合のチーム最多得点（{@value #ACE_MIN_GOALS} 点以上）で前の試合に出ていなかった選手がいる</li>
 *   <li>新監督初陣: 今回の監督が、最近の試合（{@value #COACH_MIN_HISTORY} 試合以上）の監督に 1 回もいない</li>
 *   <li>監督交代: 今回の監督が、最近の試合で途中から監督になっている（その監督の {@value #COACH_RECENT} 試合目まで）</li>
 * </ul>
 * @author shiraishitoshio
 */
@Service
@RequiredArgsConstructor
public class PreMatchLineupService {

	static final int HISTORY_MATCHES = 10;
	static final int INJURY_MANY = 3;
	static final int KEY_MIN_STARTS = 3;
	static final int ACE_MIN_GOALS = 3;
	static final int COACH_MIN_HISTORY = 3;
	static final int COACH_RECENT = 5;

	private static final String GOOD = "GOOD";
	private static final String BAD = "BAD";
	private static final String INFO = "INFO";
	private static final String CATEGORY = "メンバー";
	private static final ZoneId JST = ZoneId.of("Asia/Tokyo");

	private final PreMatchMasterRepository masterRepository;

	private final PreMatchHistoryRepository historyRepository;

	private final PreMatchLineupStore store;

	public PreMatchLineupResponse get(String country, String league, String home, String away, String at) {
		return get(country, league, home, away, at, null);
	}

	/**
	 * @param midHint 試合ID が分かっていれば（試合中の画面など。2026-12-06 追加）。無ければ試合予定マスタから引く
	 */
	public PreMatchLineupResponse get(String country, String league, String home, String away, String at, String midHint) {
		PreMatchLineupResponse res = new PreMatchLineupResponse();
		res.getHome().setTeam(home);
		res.getAway().setTeam(away);
		if (blank(home) || blank(away)) {
			return res;
		}
		String mid = !blank(midHint) ? midHint.trim() : masterRepository.findMid(country, home, away, at);
		res.setMid(mid);
		JsonNode j = store.read(mid);
		if (j == null) {
			return res;
		}
		res.setFound(true);
		res.setStatus(text(j, "status"));
		res.setFetchedAt(text(j, "fetchedAt"));
		// 2026-12-06: 試合中の出場選手
		res.setLive(j.path("live").asBoolean(false));
		res.setMatchStatus(blankToNull(j.path("matchStatus").asText("")));
		res.setFinished(j.path("finished").asBoolean(false));
		for (JsonNode s : j.path("substitutions")) {
			PreMatchLineupResponse.Substitution sub = new PreMatchLineupResponse.Substitution();
			sub.setSide(s.path("side").asText(""));
			sub.setMinute(blankToNull(s.path("minute").asText("")));
			sub.setPlayerIn(blankToNull(s.path("in").asText("")));
			sub.setPlayerOut(blankToNull(s.path("out").asText("")));
			res.getSubstitutions().add(sub);
		}
		fill(res.getHome(), j, "HOME");
		fill(res.getAway(), j, "AWAY");
		LocalDate today = LocalDate.now(JST);
		enrich(res.getHome(), names(home, text(j, "pageHome")), today, "CONFIRMED".equals(res.getStatus()));
		enrich(res.getAway(), names(away, text(j, "pageAway")), today, "CONFIRMED".equals(res.getStatus()));
		if ("PREDICTED".equals(res.getStatus())) {
			res.getNotes().add("確定スタメンはまだ出ていません（予想スタメン）。キックオフまで 5 分ごとに取り直します");
		} else if ("NONE".equals(res.getStatus())) {
			res.getNotes().add("ラインアップはまだ出ていません。キックオフまで 5 分ごとに取り直します");
		}
		return res;
	}

	private void fill(TeamLineup t, JsonNode j, String side) {
		t.setFormation(blankToNull(j.path("formations").path(side).asText("")));
		t.setCoach(blankToNull(j.path("coaches").path(side).asText("")));
		for (JsonNode p : j.path("players")) {
			if (!side.equals(p.path("side").asText())) {
				continue;
			}
			Player pl = new Player();
			pl.setNumber(blankToNull(p.path("number").asText("")));
			pl.setName(p.path("name").asText(""));
			pl.setNationality(blankToNull(p.path("nationality").asText("")));
			pl.setGk(p.path("gk").asBoolean(false));
			pl.setCaptain(p.path("captain").asBoolean(false));
			pl.setRow(intOrNull(p.path("row").asText("")));
			pl.setCol(intOrNull(p.path("col").asText("")));
			// 2026-12-06: 試合中（古い JSON には無いので、スタメン = 出場・ピッチにいる とする）
			boolean starter = "STARTER".equals(p.path("kind").asText());
			pl.setPlayed(p.has("played") ? p.path("played").asBoolean(false) : starter);
			pl.setOnPitch(p.has("onPitch") ? p.path("onPitch").asBoolean(false) : starter);
			pl.setSubInMinute(blankToNull(p.path("subInMinute").asText("")));
			pl.setSubInFor(blankToNull(p.path("subInFor").asText("")));
			pl.setSubOutMinute(blankToNull(p.path("subOutMinute").asText("")));
			pl.setSubOutBy(blankToNull(p.path("subOutBy").asText("")));
			pl.setGoals(p.path("goals").asInt(0));
			pl.setOwnGoals(p.path("ownGoals").asInt(0));
			pl.setYellow(p.path("yellow").asInt(0));
			pl.setRed(p.path("red").asInt(0));
			if (starter) {
				t.getStarters().add(pl);
			} else {
				t.getBench().add(pl);
			}
		}
		for (JsonNode m : j.path("missing")) {
			if (!side.equals(m.path("side").asText())) {
				continue;
			}
			Missing ms = new Missing();
			ms.setName(m.path("name").asText(""));
			ms.setNationality(blankToNull(m.path("nationality").asText("")));
			ms.setReason(blankToNull(m.path("reason").asText("")));
			ms.setType(m.path("type").asText("OTHER"));
			t.getMissing().add(ms);
		}
	}

	/** 最近の試合と比べて、主力・エース復帰・監督とアイコンを入れる */
	private void enrich(TeamLineup t, Set<String> teamNames, LocalDate today, boolean confirmed) {
		List<LineupRow> rows = historyRepository.findRecentLineups(teamNames, today, HISTORY_MATCHES);
		// 選手ごとの スタメン回数・得点、最新の試合に出たか
		Map<String, int[]> stat = new LinkedHashMap<>(); // name → {starts, goals}
		List<String> matchOrder = new ArrayList<>();
		for (LineupRow r : rows) {
			if (!matchOrder.contains(r.getMatchId())) {
				matchOrder.add(r.getMatchId());
			}
			int[] s = stat.computeIfAbsent(norm(r.getPlayerName()), k -> new int[2]);
			if (r.isStarter()) {
				s[0]++;
			}
			s[1] += r.getGoals();
		}
		int games = matchOrder.size();
		t.setHistoryMatches(games);
		String latest = matchOrder.isEmpty() ? null : matchOrder.get(0);
		Set<String> playedLatest = rows.stream().filter(r -> r.getMatchId().equals(latest) && r.isPlayed())
				.map(r -> norm(r.getPlayerName())).collect(Collectors.toSet());
		int topGoals = stat.values().stream().mapToInt(s -> s[1]).max().orElse(0);

		for (Player p : t.getStarters()) {
			int[] s = stat.get(norm(p.getName()));
			if (s != null) {
				p.setRecentStarts(s[0]);
				p.setRecentGoals(s[1]);
				p.setAceReturn(confirmed && latest != null && s[1] >= ACE_MIN_GOALS && s[1] == topGoals
						&& !playedLatest.contains(norm(p.getName())));
			}
		}
		for (Player p : t.getBench()) {
			int[] s = stat.get(norm(p.getName()));
			if (s != null) {
				p.setRecentStarts(s[0]);
				p.setRecentGoals(s[1]);
			}
		}
		List<String> keys = new ArrayList<>();
		for (Missing m : t.getMissing()) {
			int[] s = stat.get(norm(m.getName()));
			if (s != null) {
				m.setRecentStarts(s[0]);
				m.setRecentGoals(s[1]);
				m.setKeyPlayer(games > 0 && s[0] >= KEY_MIN_STARTS && s[0] * 2 >= games);
				if (m.isKeyPlayer() && !"DOUBTFUL".equals(m.getType())) {
					keys.add(m.getName());
				}
			}
		}

		// アイコン
		List<TeamBadgeDTO> b = t.getBadges();
		long injured = t.getMissing().stream().filter(m -> "INJURY".equals(m.getType())).count();
		if (injured >= INJURY_MANY) {
			b.add(new TeamBadgeDTO("INJURY_MANY", "怪我人続出（" + injured + "人）", BAD, CATEGORY,
					"負傷で欠場: " + t.getMissing().stream().filter(m -> "INJURY".equals(m.getType()))
							.map(m -> m.getName() + (m.getReason() == null ? "" : "（" + m.getReason() + "）"))
							.collect(Collectors.joining("、"))));
		}
		if (!keys.isEmpty()) {
			b.add(new TeamBadgeDTO("KEY_PLAYER_OUT", "主力欠場（" + String.join("・", keys.subList(0, Math.min(2, keys.size())))
					+ (keys.size() > 2 ? " ほか" : "") + "）", BAD, CATEGORY,
					"最近 " + games + " 試合の半分以上でスタメンだった選手が欠場: " + String.join("、", keys)));
		}
		List<Missing> susp = t.getMissing().stream().filter(m -> "SUSPENSION".equals(m.getType())).collect(Collectors.toList());
		if (!susp.isEmpty()) {
			b.add(new TeamBadgeDTO("SUSPENDED", "出場停止選手あり（" + susp.size() + "人）", BAD, CATEGORY,
					susp.stream().map(m -> m.getName() + (m.getReason() == null ? "" : "（" + m.getReason() + "）"))
							.collect(Collectors.joining("、"))));
		}
		for (Player p : t.getStarters()) {
			if (p.isAceReturn()) {
				b.add(new TeamBadgeDTO("ACE_RETURN", "エース復帰（" + p.getName() + "）", GOOD, CATEGORY,
						"最近 " + games + " 試合でチーム最多の " + p.getRecentGoals() + " 得点。前の試合には出ていなかった"));
				break;
			}
		}
		coachBadges(t, teamNames, today);
	}

	private void coachBadges(TeamLineup t, Set<String> teamNames, LocalDate today) {
		String coach = t.getCoach();
		if (blank(coach)) {
			return;
		}
		List<CoachRow> hist = historyRepository.findRecentCoaches(teamNames, today, HISTORY_MATCHES);
		if (hist.size() < COACH_MIN_HISTORY) {
			return;
		}
		String c = norm(coach);
		long same = hist.stream().filter(h -> norm(h.getCoach()).equals(c)).count();
		if (same == 0) {
			t.getBadges().add(new TeamBadgeDTO("NEW_COACH_DEBUT", "新監督初陣", INFO, CATEGORY,
					"監督 " + coach + "（前の試合の監督: " + hist.get(0).getCoach() + "）"));
			return;
		}
		// 新しい試合から数えて、今の監督が続いている試合数。その前に別の監督がいれば「監督交代」
		int run = 0;
		for (CoachRow h : hist) {
			if (!norm(h.getCoach()).equals(c)) {
				break;
			}
			run++;
		}
		if (run < hist.size() && run < COACH_RECENT) {
			t.getBadges().add(new TeamBadgeDTO("COACH_CHANGED", "監督交代（新監督 " + (run + 1) + "試合目）", INFO, CATEGORY,
					"監督 " + coach + "（その前の監督: " + hist.get(run).getCoach() + "）"));
		}
	}

	// =========================================================
	private static Set<String> names(String... ns) {
		Set<String> s = new LinkedHashSet<>();
		for (String n : ns) {
			if (!blank(n)) {
				s.add(norm(n));
			}
		}
		return s;
	}

	private static String text(JsonNode j, String f) {
		JsonNode n = j.get(f);
		return n == null || n.isNull() ? null : n.asText();
	}

	private static Integer intOrNull(String s) {
		try {
			return s == null || s.isBlank() ? null : Integer.valueOf(s.trim());
		} catch (NumberFormatException e) {
			return null;
		}
	}

	private static String norm(String s) {
		return s == null ? "" : Normalizer.normalize(s.trim(), Normalizer.Form.NFKC);
	}

	private static String blankToNull(String s) {
		return blank(s) ? null : s.trim();
	}

	private static boolean blank(String s) {
		return s == null || s.isBlank();
	}
}
