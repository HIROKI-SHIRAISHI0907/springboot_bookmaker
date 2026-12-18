package dev.db.common.master;

// 2026-12-18 bookmakers-db（db-common）に移動。以前は複数のプロジェクトに同じものがあった

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/**
 * リーグ名の別名（league_name_alias。soccer_bm_master。2026-12-08 追加）
 * <p>web のデータカテゴリ統一管理画面「リーグ名の置き換え」で、旧名 → 新名が登録される。
 * 統計（B006 / BM_M097）で、旧名のまま作られた統計CSVのリーグ名を今の名前に読み替えるのに使う。</p>
 */
@Mapper
public interface LeagueNameAliasRepository {

	/** 有効な別名（国・別名・正しいリーグ名） */
	@Select("""
			    SELECT BTRIM(country) AS country, BTRIM(alias_league) AS aliasLeague, BTRIM(league) AS league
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
