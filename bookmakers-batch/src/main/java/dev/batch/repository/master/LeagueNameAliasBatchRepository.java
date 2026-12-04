package dev.batch.repository.master;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/**
 * リーグ名の別名（league_name_alias。2026-12-04 追加）
 * <p>例: ブラジル「セリエ A ベターノ」→「セリエ A」。web のデータカテゴリ統一管理画面「リーグ名の置き換え」で登録される。</p>
 */
@Mapper
public interface LeagueNameAliasBatchRepository {

	/** 有効な別名（国・別名・正しいリーグ名） */
	@Select("""
			    SELECT BTRIM(country) AS country, BTRIM(alias_league) AS aliasleague, BTRIM(league) AS league
			    FROM league_name_alias
			    WHERE del_flg = '0'
			""")
	List<LeagueNameAliasRow> findActive();

	/** 1 行 */
	class LeagueNameAliasRow {
		private String country;
		private String aliasLeague;
		private String league;

		public String getCountry() {
			return country;
		}

		public void setCountry(String country) {
			this.country = country;
		}

		public String getAliasLeague() {
			return aliasLeague;
		}

		public void setAliasLeague(String aliasLeague) {
			this.aliasLeague = aliasLeague;
		}

		public String getLeague() {
			return league;
		}

		public void setLeague(String league) {
			this.league = league;
		}
	}
}
