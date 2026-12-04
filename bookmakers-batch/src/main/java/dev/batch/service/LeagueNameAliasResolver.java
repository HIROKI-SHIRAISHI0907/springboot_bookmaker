package dev.batch.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import dev.batch.repository.master.LeagueNameAliasBatchRepository;
import dev.batch.repository.master.LeagueNameAliasBatchRepository.LeagueNameAliasRow;

/**
 * カテゴリのリーグ名を、いま使っている名前にそろえる（2026-12-04 追加）
 *
 * <p>リーグ名が途中で変わった（例: ブラジル「セリエ A ベターノ」→「セリエ A」）とき、取り込みで古い名前・新しい名前が
 * 混ざらないように、別名（league_name_alias）に当たる「国: 別名 …」を「国: 正しい名前 …」に直す。
 * 後ろの「 - ラウンド N」などはそのまま残す。</p>
 * <ul>
 *   <li>使う所: B008 のデータカテゴリ（DataCategoryService）、B005 の試合予定登録（FutureDBService）</li>
 *   <li>別名は「国: 別名」と完全一致、または「国: 別名 - …」のときだけ当てる（「セリエ A ベターノ 2」のような別のリーグは変えない）。長い別名を優先。</li>
 *   <li>国の付いていないカテゴリ・別名に当たらないカテゴリはそのまま返す。</li>
 *   <li>別名の一覧は 10 分ごとに読み直す。読めないときはそのまま返す（取り込みは止めない）。</li>
 * </ul>
 */
@Component
public class LeagueNameAliasResolver {

	private static final long RELOAD_MILLIS = 10 * 60 * 1000L;

	@Autowired
	private LeagueNameAliasBatchRepository repository;

	/** 国 → 別名（長い順） */
	private volatile Map<String, List<LeagueNameAliasRow>> byCountry;

	private volatile long loadedAt;

	/**
	 * @param category カテゴリ（「国: リーグ - ラウンド N」など。null 可）
	 * @return 別名を直したカテゴリ（当たらなければそのまま）
	 */
	public String apply(String category) {
		if (category == null) {
			return null;
		}
		String c = category.trim();
		int colon = c.indexOf(':');
		if (colon <= 0) {
			return category;
		}
		Map<String, List<LeagueNameAliasRow>> map = aliases();
		if (map.isEmpty()) {
			return category;
		}
		String country = c.substring(0, colon).trim();
		String rest = c.substring(colon + 1).trim();
		List<LeagueNameAliasRow> rows = map.get(country);
		if (rows == null) {
			return category;
		}
		for (LeagueNameAliasRow a : rows) {
			String alias = a.getAliasLeague();
			if (rest.equals(alias)) {
				return country + ": " + a.getLeague();
			}
			if (rest.startsWith(alias + " -")) {
				return country + ": " + a.getLeague() + rest.substring(alias.length());
			}
		}
		return category;
	}

	private Map<String, List<LeagueNameAliasRow>> aliases() {
		long now = System.currentTimeMillis();
		Map<String, List<LeagueNameAliasRow>> m = byCountry;
		if (m != null && now - loadedAt < RELOAD_MILLIS) {
			return m;
		}
		synchronized (this) {
			if (byCountry != null && now - loadedAt < RELOAD_MILLIS) {
				return byCountry;
			}
			Map<String, List<LeagueNameAliasRow>> next = new HashMap<>();
			try {
				for (LeagueNameAliasRow r : repository.findActive()) {
					if (r == null || isBlank(r.getCountry()) || isBlank(r.getAliasLeague()) || isBlank(r.getLeague())
							|| r.getAliasLeague().equals(r.getLeague())) {
						continue;
					}
					next.computeIfAbsent(r.getCountry(), k -> new ArrayList<>()).add(r);
				}
				for (List<LeagueNameAliasRow> l : next.values()) {
					l.sort(Comparator.comparingInt((LeagueNameAliasRow r) -> r.getAliasLeague().length()).reversed());
				}
			} catch (RuntimeException e) {
				// テーブルが無い・読めない → 何もしない（前に読めた分があればそれを使う）
				if (byCountry != null) {
					loadedAt = now;
					return byCountry;
				}
			}
			byCountry = next;
			loadedAt = now;
			return next;
		}
	}

	private static boolean isBlank(String s) {
		return s == null || s.isBlank();
	}
}
