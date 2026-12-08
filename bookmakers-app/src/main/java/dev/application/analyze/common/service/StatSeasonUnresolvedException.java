package dev.application.analyze.common.service;

/**
 * 統計の取り込み（B006）で、CSV の国・リーグのシーズンが country_league_season_master から引けないとき（2026-12-09 追加）。
 * <p>CoreStat はどの Stat も動かさずにこの例外を投げ、csv_detail_manage は未反映（check_fin_flg = '0'）のまま残す。
 * MainStat は「未反映データ参照」に記録して次の CSV に進み、次回の実行でもう一度取り込む
 * （マスタを直せば手で戻さなくても取り込まれる）。</p>
 */
public class StatSeasonUnresolvedException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final String category;
	private final String country;
	private final String league;

	public StatSeasonUnresolvedException(String category, String country, String league, Throwable cause) {
		super("シーズンが引けないため取り込みを保留します（マスタを直すと次回取り込まれます）: category=" + category
				+ ", country=" + country + ", league=" + league
				+ (cause == null ? "" : " / " + cause.getMessage()), cause);
		this.category = category;
		this.country = country;
		this.league = league;
	}

	public String getCategory() {
		return category;
	}

	public String getCountry() {
		return country;
	}

	public String getLeague() {
		return league;
	}
}
