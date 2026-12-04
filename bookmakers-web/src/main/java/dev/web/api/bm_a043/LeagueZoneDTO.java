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

	/** 上位 N チーム（1 部は優勝、2 部以下は自動昇格） */
	private Integer topCount;

	/** その下 N チーム（昇格プレーオフ） */
	private Integer topPoCount;

	/** 降格圏の上 N チーム（降格プレーオフ・入れ替え戦） */
	private Integer bottomPoCount;

	/** 下位 N チーム（自動降格） */
	private Integer bottomCount;

	/** 日本時間 "yyyy-MM-dd HH:mm:ss" */
	private String updateTime;
	private String updateId;
}
