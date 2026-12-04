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
 * <p>リーグごとに、上位から「優勝・昇格（1 部は優勝、2 部以下は自動昇格）」「昇格プレーオフ」、下位から「降格」「降格プレーオフ」の
 * チーム数を持つ。使わない圏は空（例: 1 部は昇格プレーオフ無し）。試合予定のアイコン（降格圏・残留争い・6ポイントマッチ など）の判定に使う。</p>
 * <p>入力チェック: 0〜99 の整数。上位（優勝・昇格＋昇格PO）と下位（降格PO＋降格）の合計がチーム数を超えないこと。
 * 1 件でもエラーなら何も保存しない。</p>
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
			Integer[] v = { it.getTopCount(), it.getTopPoCount(), it.getBottomPoCount(), it.getBottomCount() };
			for (Integer x : v) {
				if (x != null && (x < 0 || x > MAX)) {
					errors.add(label + ": チーム数は 0〜" + MAX + " で入力してください");
					break;
				}
			}
			int top = nz(v[0]) + nz(v[1]);
			int bottom = nz(v[2]) + nz(v[3]);
			if (d.getTeamCount() > 0 && top + bottom > d.getTeamCount()) {
				errors.add(label + ": 上位（" + top + "）と下位（" + bottom + "）の合計がチーム数（" + d.getTeamCount() + "）を超えています");
			}
		}
		if (!errors.isEmpty()) {
			throw new IllegalArgumentException(String.join("\n", errors));
		}
		String user = updateId();
		for (LeagueZoneSaveRequest.Item it : request.getItems()) {
			String c = trim(it.getCountry());
			String l = trim(it.getLeague());
			if (it.getTopCount() == null && it.getTopPoCount() == null && it.getBottomPoCount() == null && it.getBottomCount() == null) {
				repository.delete(c, l);
			} else {
				repository.upsert(c, l, zeroToNull(it.getTopCount()), zeroToNull(it.getTopPoCount()),
						zeroToNull(it.getBottomPoCount()), zeroToNull(it.getBottomCount()), user);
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

	private static Integer zeroToNull(Integer v) {
		return v == null || v == 0 ? null : v;
	}

	private static int nz(Integer v) {
		return v == null ? 0 : v;
	}

	private static String trim(String s) {
		return s == null ? "" : s.trim();
	}
}
