package dev.web.api.bm_a043;

import lombok.Data;

/**
 * 順位の圏の設定 1 リーグ（2026-12-04 追加）
 * <p>対象はシーズン情報（country_league_season_master）の有効なリーグ。設定が無いリーグは各値が null。</p>
 * @author shiraishitoshio
 */
@Data
public class LeagueZoneDTO {

	private String country;
	private String league;

	/** リーグレベル（country_league_master.league_level。1 = 最上位。未設定は null） */
	private Integer leagueLevel;

	/** 有効なチーム数 */
	private int teamCount;

	/*
	 * 圏ごとの順位の範囲（何位〜何位。2026-12-06 変更: チーム数 → 範囲。設定が無い圏は null）。
	 * 圏どうしは連続していなくてよい（どの圏にも入らない順位があってよい）。
	 */
	/** 優勝・昇格（1 部は優勝、2 部以下は自動昇格） */
	private Integer topFrom;
	private Integer topTo;

	/** 昇格プレーオフ */
	private Integer topPoFrom;
	private Integer topPoTo;

	/** 降格プレーオフ・入れ替え戦 */
	private Integer bottomPoFrom;
	private Integer bottomPoTo;

	/** 自動降格 */
	private Integer bottomFrom;
	private Integer bottomTo;

	/** 日本時間 "yyyy-MM-dd HH:mm:ss" */
	private String updateTime;
	private String updateId;
}
