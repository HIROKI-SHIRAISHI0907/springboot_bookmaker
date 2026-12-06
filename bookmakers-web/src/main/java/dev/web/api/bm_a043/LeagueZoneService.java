package dev.web.api.bm_a043;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import dev.web.api.dashboard.auth.DashboardAuthResolver;
import dev.web.repository.master.LeagueZoneWebRepository;
import lombok.RequiredArgsConstructor;

/**
 * 順位の圏の設定（管理画面 /admin/league-zone。2026-12-04 追加）
 *
 * <p>リーグごとに「優勝・昇格（1 部は優勝、2 部以下は自動昇格）」「昇格プレーオフ」「降格プレーオフ」「降格」の
 * 順位の範囲（何位〜何位）を持つ（2026-12-06 変更: チーム数 → 範囲。圏どうしは連続していなくてよい）。
 * 使わない圏は空（例: 1 部は昇格プレーオフ無し）。試合予定のアイコン（降格圏・残留争い・6ポイントマッチ など）の判定に使う。</p>
 * <p>入力チェック（1 件でもエラーなら何も保存しない）:</p>
 * <ul>
 *   <li>範囲は「始まり・終わり」の両方を入れるか両方空。1〜99 の整数で、始まり ≦ 終わり。</li>
 *   <li>終わりはチーム数以下（チーム数が分かるとき）。</li>
 *   <li>圏どうしの範囲が重ならないこと。</li>
 * </ul>
 * @author shiraishitoshio
 */
@Service
@RequiredArgsConstructor
public class LeagueZoneService {

	private static final int MAX = 99;

	private final LeagueZoneWebRepository repository;
	private final DashboardAuthResolver authResolver;

	public List<LeagueZoneDTO> findAll() {
		return repository.findAll();
	}

	public List<LeagueZoneDTO> save(LeagueZoneSaveRequest request) {
		if (request == null || request.getItems() == null || request.getItems().isEmpty()) {
			throw new IllegalArgumentException("変更がありません");
		}
		Map<String, LeagueZoneDTO> current = new HashMap<>();
		for (LeagueZoneDTO d : repository.findAll()) {
			current.put(d.getCountry() + "||" + d.getLeague(), d);
		}
		List<String> errors = new ArrayList<>();
		for (LeagueZoneSaveRequest.Item it : request.getItems()) {
			String key = trim(it.getCountry()) + "||" + trim(it.getLeague());
			LeagueZoneDTO d = current.get(key);
			String label = trim(it.getCountry()) + " / " + trim(it.getLeague());
			if (d == null) {
				errors.add(label + ": シーズン情報に無いリーグです");
				continue;
			}
			errors.addAll(validate(label, values(it), d.getTeamCount()));
		}
		if (!errors.isEmpty()) {
			throw new IllegalArgumentException(String.join("\n", errors));
		}
		String user = updateId();
		for (LeagueZoneSaveRequest.Item it : request.getItems()) {
			String c = trim(it.getCountry());
			String l = trim(it.getLeague());
			Integer[] v = values(it);
			boolean empty = true;
			for (Integer x : v) {
				empty &= x == null;
			}
			if (empty) {
				repository.delete(c, l);
			} else {
				repository.upsert(c, l, v, user);
			}
		}
		return repository.findAll();
	}

	private String updateId() {
		String name = authResolver.currentUserId();
		if (name == null || name.isBlank()) {
			return "ADMIN";
		}
		String s = name.trim();
		return s.length() > 100 ? s.substring(0, 100) : s;
	}

	/** 圏の名前（values の 2 つずつの並び） */
	private static final String[] ZONE_NAMES = { "優勝・昇格", "昇格PO", "降格PO", "降格" };

	/** [topFrom, topTo, topPoFrom, topPoTo, bottomPoFrom, bottomPoTo, bottomFrom, bottomTo]（0 は空とみなす） */
	static Integer[] values(LeagueZoneSaveRequest.Item it) {
		Integer[] v = { it.getTopFrom(), it.getTopTo(), it.getTopPoFrom(), it.getTopPoTo(),
				it.getBottomPoFrom(), it.getBottomPoTo(), it.getBottomFrom(), it.getBottomTo() };
		for (int i = 0; i < v.length; i++) {
			if (v[i] != null && v[i] == 0) {
				v[i] = null;
			}
		}
		return v;
	}

	/** 入力チェック（エラーの文言。無ければ空） */
	static List<String> validate(String label, Integer[] v, int teamCount) {
		List<String> errors = new ArrayList<>();
		List<int[]> ranges = new ArrayList<>();
		List<String> names = new ArrayList<>();
		for (int z = 0; z < ZONE_NAMES.length; z++) {
			Integer from = v[z * 2];
			Integer to = v[z * 2 + 1];
			String name = ZONE_NAMES[z];
			if (from == null && to == null) {
				continue;
			}
			if (from == null || to == null) {
				errors.add(label + ": " + name + "は始まりと終わりの両方を入れてください（1 つの順位だけなら同じ数字）");
				continue;
			}
			if (from < 1 || to < 1 || from > MAX || to > MAX) {
				errors.add(label + ": " + name + "の順位は 1〜" + MAX + " で入力してください");
				continue;
			}
			if (from > to) {
				errors.add(label + ": " + name + "の始まり（" + from + "位）が終わり（" + to + "位）より後ろです");
				continue;
			}
			if (teamCount > 0 && to > teamCount) {
				errors.add(label + ": " + name + "の終わり（" + to + "位）がチーム数（" + teamCount + "）を超えています");
				continue;
			}
			for (int i = 0; i < ranges.size(); i++) {
				int[] r = ranges.get(i);
				if (from <= r[1] && r[0] <= to) {
					errors.add(label + ": " + name + "（" + from + "〜" + to + "位）と" + names.get(i) + "（" + r[0] + "〜" + r[1]
							+ "位）の範囲が重なっています");
				}
			}
			ranges.add(new int[] { from, to });
			names.add(name);
		}
		return errors;
	}

	private static String trim(String s) {
		return s == null ? "" : s.trim();
	}
}
