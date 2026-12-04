package dev.web.api.bm_a011;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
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
 *   <li>確かめる範囲: 1 〜 そのリーグのデータ・試合予定で出てきた一番大きいラウンド。</li>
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
				"うち予定はあるがデータが無い", "うち予定も無い", "データのあるラウンド数", "確かめた最終ラウンド", "備考" });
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
		Map<String, TreeSet<Integer>> scheduled = new HashMap<>();
		int maxRound = collect(bmRepository.findDataTeamRounds(ls.country, ls.league, ls.seasonYear, ls.start), data);
		if (ls.start != null) {
			maxRound = Math.max(maxRound, collect(masterRepository.findFutureTeamRounds(ls.country, ls.league, ls.start), scheduled));
		}
		if (maxRound == 0) {
			out.add(new String[] { ls.country, ls.league, nvl(ls.seasonYear), "", "", "", "", "", "0", "0",
					"このシーズンのリアルタイムデータも試合予定も 1 件も見つからない（シーズン開始日・カテゴリのリーグ名を確認）" });
			return out;
		}
		for (String team : masterRepository.findTeams(ls.country, ls.league)) {
			TreeSet<Integer> has = data.getOrDefault(key(team), new TreeSet<>());
			TreeSet<Integer> plan = scheduled.getOrDefault(key(team), new TreeSet<>());
			List<Integer> missing = new ArrayList<>();
			List<Integer> planned = new ArrayList<>();
			List<Integer> unplanned = new ArrayList<>();
			for (int r = 1; r <= maxRound; r++) {
				if (!has.contains(r)) {
					missing.add(r);
					(plan.contains(r) ? planned : unplanned).add(r);
				}
			}
			if (missing.isEmpty()) {
				continue;
			}
			out.add(new String[] { ls.country, ls.league, nvl(ls.seasonYear), team, ranges(missing),
					String.valueOf(missing.size()), ranges(planned), ranges(unplanned), String.valueOf(has.size()),
					String.valueOf(maxRound),
					has.isEmpty() ? "1 ラウンドもデータが無い（データのチーム名がマスタと違う・今シーズンは別のリーグ、など）" : "" });
		}
		return out;
	}

	/** チーム → ラウンドの集合に入れる。戻り値は一番大きいラウンド */
	private static int collect(List<TeamRound> list, Map<String, TreeSet<Integer>> into) {
		int max = 0;
		for (TeamRound t : list) {
			if (t.team == null || t.round <= 0) {
				continue;
			}
			max = Math.max(max, t.round);
			into.computeIfAbsent(key(t.team), k -> new TreeSet<>()).add(t.round);
		}
		return max;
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
