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
 * <p>未来データもリアルタイムデータも無い試合は、どの画面にも出てこない。そこで「このチームはどのラウンドが無いか」を出す。</p>
 * <ol>
 *   <li>対象: 国・リーグを指定すればそのリーグ、空ならスクレイピング対象の全リーグ（シーズン情報があるもの）。</li>
 *   <li>あるラウンド: リアルタイムデータ（そのシーズンの試合 = match_season）と、試合予定（シーズン開始から今まで）の
 *       カテゴリ「国: リーグ - ラウンド N」に出てくるチーム × ラウンド。</li>
 *   <li>確かめる範囲: 1 〜 そのリーグで出てきた一番大きいラウンド。</li>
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
		rows.add(new String[] { "国", "リーグ", "シーズン", "チーム", "欠けているラウンド", "欠けている数", "試合のあるラウンド数", "確かめた最終ラウンド", "備考" });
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
		List<TeamRound> found = new ArrayList<>();
		if (ls.seasonYear != null) {
			found.addAll(bmRepository.findDataTeamRounds(ls.country, ls.league, ls.seasonYear));
		}
		if (ls.start != null) {
			found.addAll(masterRepository.findFutureTeamRounds(ls.country, ls.league, ls.start));
		}
		int maxRound = 0;
		Map<String, TreeSet<Integer>> roundsByTeam = new HashMap<>();
		for (TeamRound t : found) {
			if (t.team == null || t.round <= 0) {
				continue;
			}
			maxRound = Math.max(maxRound, t.round);
			roundsByTeam.computeIfAbsent(key(t.team), k -> new TreeSet<>()).add(t.round);
		}
		if (maxRound == 0) {
			return out;
		}
		for (String team : masterRepository.findTeams(ls.country, ls.league)) {
			TreeSet<Integer> has = roundsByTeam.getOrDefault(key(team), new TreeSet<>());
			List<Integer> missing = new ArrayList<>();
			for (int r = 1; r <= maxRound; r++) {
				if (!has.contains(r)) {
					missing.add(r);
				}
			}
			if (missing.isEmpty()) {
				continue;
			}
			out.add(new String[] { ls.country, ls.league, nvl(ls.seasonYear), team, ranges(missing),
					String.valueOf(missing.size()), String.valueOf(has.size()), String.valueOf(maxRound),
					has.isEmpty() ? "1 ラウンドも出てこない（データのチーム名がマスタと違う・今シーズンは別のリーグ、など）" : "" });
		}
		return out;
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
