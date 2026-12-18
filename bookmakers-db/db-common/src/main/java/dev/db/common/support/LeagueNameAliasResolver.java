package dev.db.common.support;

// 2026-12-18 bookmakers-db（db-common）に移動。以前は複数のプロジェクトに同じものがあった

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import dev.db.common.master.LeagueNameAliasRepository;
import dev.db.common.master.LeagueNameAliasRepository.LeagueNameAliasRow;

/**
 * 統計CSVのリーグ名を、いま使っている名前に読み替える（2026-12-08 追加）
 *
 * <p>統計CSVを作った後でリーグ名が変わった（例: 「セリエ A ベターノ」→「セリエ A」）とき、CSV は旧名のまま残る。
 * 統計（B006 / BM_M097）ではその CSV を読むときに、別名（league_name_alias）に当たる「国: 旧名 …」を
 * 「国: 今の名前 …」に読み替えて、シーズンを引き、統計も今の名前で登録する。CSV・csv_detail_manage は変えない。</p>
 * <ul>
 *   <li>別名は「国: 別名」と完全一致、または「国: 別名 - …」のときだけ当てる。長い別名を優先。後ろの「 - ラウンド N」はそのまま。</li>
 *   <li>比べるときは NFKC でそろえる（半角の「･」と全角の「・」などの表記ゆれを同じとみなす）。</li>
 *   <li>別名の一覧は 10 分ごとに読み直す。読めないときはそのまま返す（統計は止めない）。</li>
 *   <li>bookmakers-batch の LeagueNameAliasResolver（取り込み側）と同じ決め方。</li>
 * </ul>
 */
@Component
public class LeagueNameAliasResolver {

	private static final long RELOAD_MILLIS = 10 * 60 * 1000L;

	@Autowired
	private LeagueNameAliasRepository repository;

	/** 国（NFKC）→ 別名（長い順） */
	private volatile Map<String, List<LeagueNameAliasRow>> byCountry;

	private volatile long loadedAt;

	/**
	 * @param category カテゴリ（「国: リーグ - ラウンド N」など。null 可）
	 * @return 別名を今の名前に読み替えたカテゴリ（当たらなければそのまま）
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
		List<LeagueNameAliasRow> rows = map.get(nfkc(country));
		if (rows == null) {
			return category;
		}
		String restN = nfkc(rest);
		for (LeagueNameAliasRow a : rows) {
			String alias = nfkc(a.getAliasLeague());
			if (restN.equals(alias)) {
				return country + ": " + a.getLeague();
			}
			if (restN.startsWith(alias + " -")) {
				return country + ": " + a.getLeague() + restN.substring(alias.length());
			}
		}
		return category;
	}

	/**
	 * @return 別名なら今のリーグ名、違えばそのまま
	 */
	public String applyLeague(String country, String league) {
		if (country == null || league == null) {
			return league;
		}
		String r = apply(country.trim() + ": " + league.trim());
		int colon = r == null ? -1 : r.indexOf(':');
		return colon < 0 ? league : r.substring(colon + 1).trim();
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
							|| nfkc(r.getAliasLeague()).equals(nfkc(r.getLeague()))) {
						continue;
					}
					next.computeIfAbsent(nfkc(r.getCountry()), k -> new ArrayList<>()).add(r);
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

	static String nfkc(String s) {
		return s == null ? "" : Normalizer.normalize(s, Normalizer.Form.NFKC).trim();
	}

	private static boolean isBlank(String s) {
		return s == null || s.isBlank();
	}
}
