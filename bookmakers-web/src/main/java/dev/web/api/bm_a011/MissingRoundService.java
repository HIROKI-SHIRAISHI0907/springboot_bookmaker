package dev.web.api.bm_a011;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.springframework.stereotype.Service;

import dev.web.repository.bm.MissingRoundRepository;
import dev.web.repository.master.MissingRoundMasterRepository;
import dev.web.repository.master.MissingRoundMasterRepository.LeagueSeason;
import dev.web.repository.master.MissingRoundMasterRepository.TeamRound;
import lombok.RequiredArgsConstructor;

/**
 * ラウンドが欠けているチームの一覧 CSV（突合確認参照。2026-12-04 追加）
 *
 * <p>「このチームはどのラウンドのリアルタイムデータが無いか」を出す。</p>
 * <ol>
 *   <li>対象: 国・リーグを指定すればそのリーグ、空ならスクレイピング対象の全リーグ（シーズン情報があるもの）。</li>
 *   <li>あるラウンド: リアルタイムデータ（そのシーズンの試合 = match_season。まだ match_season に無い試合は
 *       シーズン開始の 14 日前以降に取れた行）のカテゴリ「国: リーグ - ラウンド N」に出てくるチーム × ラウンド。</li>
 *   <li>試合予定（シーズン開始から今まで）にあるラウンドは「予定はあるがデータが無い」として分けて出す
 *       （2026-12-04 変更: 以前は試合予定にあれば「ある」とみなしていたため、データが取れていないラウンドが出てこなかった）。</li>
 *   <li>確かめる範囲（チームごと）: 1 〜 そのチームのデータ・終わっているはずの試合予定の一番大きいラウンド
 *       （2026-12-04 変更: リーグ全体の最大ラウンドにしていたため、まだ試合をしていない次の節まで「欠け」に出ていた）。
 *       試合予定が先（延期など）のラウンドは「予定はこれから」に分ける。</li>
 *   <li>チームマスタに無いチーム名がデータ・試合予定に出てきたら、それも行に出す（備考に書く）。</li>
 *   <li>チーム: チームマスタのそのリーグのチーム（有効な行。無ければシーズン終了で無効になった行）。
 *       1 ラウンドも出てこないチームは、チーム名の表記ゆれかもしれないので備考に書く。</li>
 * </ol>
 * <p>アペルトゥラ・クラウスーラのようにラウンドが途中から 1 に戻るリーグは、同じ番号のラウンドを区別できない（どちらかにあれば「ある」）。</p>
 * @author shiraishitoshio
 */
@Service
@RequiredArgsConstructor
public class MissingRoundService {

	private final MissingRoundMasterRepository masterRepository;
	private final MissingRoundRepository bmRepository;

	/** CSV（UTF-8 BOM 付き・CRLF） */
	public byte[] csv(String country, String league) {
		List<String[]> rows = new ArrayList<>();
		rows.add(new String[] { "国", "リーグ", "シーズン", "チーム", "欠けているラウンド", "欠けている数",
				"うち予定はあるがデータが無い", "うち予定はこれから（延期など）", "うち予定も無い", "データのあるラウンド数",
				"確かめた最終ラウンド", "備考" });
		for (LeagueSeason ls : masterRepository.findLeagueSeasons(country, league)) {
			rows.addAll(rowsOf(ls));
		}
		StringBuilder sb = new StringBuilder();
		for (String[] r : rows) {
			for (int i = 0; i < r.length; i++) {
				if (i > 0) {
					sb.append(',');
				}
				sb.append(quote(r[i]));
			}
			sb.append("\r\n");
		}
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.write(0xEF);
		out.write(0xBB);
		out.write(0xBF);
		byte[] b = sb.toString().getBytes(StandardCharsets.UTF_8);
		out.write(b, 0, b.length);
		return out.toByteArray();
	}

	private List<String[]> rowsOf(LeagueSeason ls) {
		List<String[]> out = new ArrayList<>();
		Map<String, TreeSet<Integer>> data = new HashMap<>();
		Map<String, TreeSet<Integer>> planPast = new HashMap<>();
		Map<String, TreeSet<Integer>> planLater = new HashMap<>();
		Map<String, String> nameOf = new LinkedHashMap<>();
		for (TeamRound t : bmRepository.findDataTeamRounds(ls.country, ls.league, ls.seasonYear, ls.start)) {
			put(data, nameOf, t);
		}
		if (ls.start != null) {
			for (TeamRound t : masterRepository.findFutureTeamRounds(ls.country, ls.league, ls.start)) {
				put(t.past ? planPast : planLater, nameOf, t);
			}
		}
		if (nameOf.isEmpty()) {
			out.add(new String[] { ls.country, ls.league, nvl(ls.seasonYear), "", "", "", "", "", "", "0", "0",
					"このシーズンのリアルタイムデータも試合予定も 1 件も見つからない（シーズン開始日・カテゴリのリーグ名を確認）" });
			return out;
		}
		// チーム: チームマスタ ＋ データ・試合予定にだけ出てくるチーム（マスタと名前が違う可能性）
		Map<String, String> teams = new LinkedHashMap<>();
		Map<String, String> notes = new HashMap<>();
		List<String> master = masterRepository.findTeams(ls.country, ls.league);
		for (String t : master) {
			teams.put(key(t), t);
		}
		for (Map.Entry<String, String> e : nameOf.entrySet()) {
			if (!teams.containsKey(e.getKey())) {
				teams.put(e.getKey(), e.getValue());
				notes.put(e.getKey(), master.isEmpty() ? "チームマスタにこのリーグのチームが 1 つも無い（データ・試合予定のチーム名で確認）"
						: "チームマスタに無いチーム名（データ・試合予定にだけ出てくる）");
			}
		}
		for (Map.Entry<String, String> e : teams.entrySet()) {
			String k = e.getKey();
			TreeSet<Integer> has = data.getOrDefault(k, new TreeSet<>());
			TreeSet<Integer> past = planPast.getOrDefault(k, new TreeSet<>());
			TreeSet<Integer> later = planLater.getOrDefault(k, new TreeSet<>());
			// 確かめる範囲: 1 〜 このチームのデータ・終わっているはずの試合予定の一番大きいラウンド
			// （これからの試合のラウンドは、それより前のラウンドだけ欠けとして見る。延期試合など）
			int last = Math.max(has.isEmpty() ? 0 : has.last(), past.isEmpty() ? 0 : past.last());
			List<Integer> missing = new ArrayList<>();
			List<Integer> planned = new ArrayList<>();
			List<Integer> postponed = new ArrayList<>();
			List<Integer> unplanned = new ArrayList<>();
			for (int r = 1; r <= last; r++) {
				if (has.contains(r)) {
					continue;
				}
				missing.add(r);
				if (past.contains(r)) {
					planned.add(r);
				} else if (later.contains(r)) {
					postponed.add(r);
				} else {
					unplanned.add(r);
				}
			}
			String note = notes.get(k);
			if (has.isEmpty()) {
				note = (note == null ? "" : note + "。") + "1 ラウンドもデータが無い（データのチーム名がマスタと違う・今シーズンは別のリーグ、など）";
			}
			if (missing.isEmpty() && note == null) {
				continue;
			}
			out.add(new String[] { ls.country, ls.league, nvl(ls.seasonYear), e.getValue(), ranges(missing),
					String.valueOf(missing.size()), ranges(planned), ranges(postponed), ranges(unplanned),
					String.valueOf(has.size()), String.valueOf(last), note == null ? "" : note });
		}
		return out;
	}

	private static void put(Map<String, TreeSet<Integer>> into, Map<String, String> nameOf, TeamRound t) {
		if (t.team == null || t.team.isBlank() || t.round <= 0) {
			return;
		}
		String k = key(t.team);
		nameOf.putIfAbsent(k, t.team.trim());
		into.computeIfAbsent(k, x -> new TreeSet<>()).add(t.round);
	}

	/** [1,2,3,5,7,8] → "1-3 5 7-8" */
	static String ranges(List<Integer> list) {
		StringBuilder sb = new StringBuilder();
		int i = 0;
		while (i < list.size()) {
			int j = i;
			while (j + 1 < list.size() && list.get(j + 1) == list.get(j) + 1) {
				j++;
			}
			if (sb.length() > 0) {
				sb.append(' ');
			}
			sb.append(list.get(i));
			if (j > i) {
				sb.append('-').append(list.get(j));
			}
			i = j + 1;
		}
		return sb.toString();
	}

	private static String key(String team) {
		return Normalizer.normalize(team, Normalizer.Form.NFKC).replaceAll("\\s+", "");
	}

	private static String nvl(String s) {
		return s == null ? "" : s;
	}

	private static String quote(String v) {
		String s = v == null ? "" : v;
		if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
			return "\"" + s.replace("\"", "\"\"") + "\"";
		}
		return s;
	}
}
