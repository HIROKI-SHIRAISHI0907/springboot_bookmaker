package dev.db.common.master;

// 2026-12-18 bookmakers-db（db-common）に移動。以前は複数のプロジェクトに同じものがあった

import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import dev.common.entity.CountryLeagueMasterEntity;

@Mapper
public interface CountryLeagueMasterBatchRepository {

	@Insert({
			"INSERT INTO country_league_master (",
			"    country,",
			"    league,",
			"    sub_league,",
			"    team,",
			"    link,",
			"    del_flg,",
			"    register_id,",
			"    register_time,",
			"    update_id,",
			"    update_time",
			") VALUES (",
			"    #{country},",
			"    #{league},",
			"    #{subLeague},",
			"    #{team},",
			"    #{link},",
			"    '0',",
			"    'SYSTEM',",
			"    CURRENT_TIMESTAMP,",
			"    'SYSTEM',",
			"    CURRENT_TIMESTAMP)",
	})
	int insert(CountryLeagueMasterEntity entity);

	@Select("""
			    SELECT
			    	id,
			        country,
			        league,
			        sub_league AS subLeague,
			        team,
			        link,
			        del_flg AS delFlg
			    FROM
			    	country_league_master
			    WHERE
			        country = #{country} AND
			        league = #{league} AND
			        team = #{team} AND
			        del_flg = '0';
			""")
	CountryLeagueMasterEntity findByCountryLeague(
			@Param("country") String country,
			@Param("league") String league,
			@Param("team") String team);

	@Select("""
			    SELECT
			    	id,
			        country,
			        league,
			        sub_league AS subLeague,
			        team,
			        link,
			        del_flg AS delFlg
			    FROM
			    	country_league_master
			    ORDER BY
			    	id;
			""")
	List<CountryLeagueMasterEntity> findData();

	/**
	 * 指定した国・リーグの「未削除（del_flg=0）」一覧を取得
	 */
	@Select("""
			    SELECT
			    	id,
			        country,
			        league,
			        sub_league AS subLeague,
			        team,
			        link,
			        del_flg AS delFlg
			    FROM
			    	country_league_master
			    WHERE
			    	country = #{country} AND
			    	league  = #{league} AND
			    	del_flg = '0';
			""")
	List<CountryLeagueMasterEntity> findActiveByCountryAndLeague(
			@Param("country") String country,
			@Param("league") String league);

	/**
	 * 指定した国の「未削除（del_flg=0）」一覧を取得
	 */
	@Select("""
			    SELECT
			    	id,
			        country,
			        league,
			        sub_league AS subLeague,
			        team,
			        link,
			        del_flg AS delFlg
			    FROM
			    	country_league_master
			    WHERE
			    	country = #{country} AND
			    	del_flg = '0';
			""")
	List<CountryLeagueMasterEntity> findActiveByCountry(
			@Param("country") String country);

	/**
	 * チーム名から未削除の国・リーグを1件取得
	 * フォールバック用
	 */
	@Select("""
			    SELECT
			    	id,
			        country,
			        league,
			        sub_league AS subLeague,
			        team,
			        link,
			        del_flg AS delFlg
			    FROM
			    	country_league_master
			    WHERE
			    	team = #{team}
			    	AND del_flg = '0'
			    ORDER BY
			    	id DESC
			    LIMIT 1
			""")
	CountryLeagueMasterEntity findActiveByTeam(@Param("team") String team);

	/**
	 * 国リーグから未削除の国・リーグを1件取得
	 * フォールバック用
	 */
	@Select("""
			    SELECT
			    	id,
			        country,
			        league,
			        sub_league AS subLeague,
			        team,
			        link,
			        del_flg AS delFlg
			    FROM
			    	country_league_master
			    WHERE
			    	country = #{country} AND
			    	league  = #{league} AND
			    	del_flg = '1'
			    ORDER BY
			    	id DESC
			""")
	List<CountryLeagueMasterEntity> findDelete(@Param("country") String country,
			@Param("league") String league);

	/**
	 * home/away の両チームが所属する共通の国・リーグを1件取得
	 * 例:
	 *   home=鹿島アントラーズ, away=浦和レッズ
	 *   -> 日本 / J1
	 */
	@Select("""
			    SELECT
			    	MAX(id) AS id,
			    	country,
			    	league,
			    	MAX(sub_league) AS subLeague,
			    	NULL AS team,
			    	MAX(link) AS link,
			    	'0' AS delFlg
			    FROM
			    	country_league_master
			    WHERE
			    	team IN (#{homeTeamName}, #{awayTeamName})
			    	AND del_flg = '0'
			    GROUP BY
			    	country,
			    	league
			    HAVING
			    	COUNT(DISTINCT team) = 2
			    ORDER BY
			    	MAX(id) DESC
			    LIMIT 1
			""")
	CountryLeagueMasterEntity findCommonCountryLeagueByTeams(
			@Param("homeTeamName") String homeTeamName,
			@Param("awayTeamName") String awayTeamName);

	@Update("""
			    UPDATE country_league_master
			    SET
			        league = #{league},
					team   = #{team},
					link   = #{link},
					update_time = CURRENT_TIMESTAMP
			    WHERE id = #{id};
			""")
	int updateById(@Param("league") String league,
			@Param("team") String team,
			@Param("link") String link,
			@Param("id") Integer id);

	@Update("""
			    UPDATE country_league_master
			    SET
					del_flg = '1',
					update_time = CURRENT_TIMESTAMP
			    WHERE id = #{id} AND del_flg = '0';
			""")
	int logicalDeleteById(@Param("id") Integer id);

	/**
	 * 指定した国の「論理削除済み（del_flg=1）」一覧を取得（新しく更新された順）。
	 * B004 で、シーズン終了（B013）などで論理削除したチームを、新シーズンで同じチームが来たときに
	 * 新規登録せず生き返らせる（UPDATE する）ために使う。
	 */
	@Select("""
			    SELECT
			    	id,
			        country,
			        league,
			        sub_league AS subLeague,
			        team,
			        link,
			        del_flg AS delFlg
			    FROM
			    	country_league_master
			    WHERE
			    	country = #{country} AND
			    	del_flg = '1'
			    ORDER BY
			    	update_time DESC NULLS LAST,
			    	id DESC;
			""")
	List<CountryLeagueMasterEntity> findDeletedByCountry(@Param("country") String country);

	/**
	 * 論理削除済みの行を生き返らせる（del_flg を 0 にして、リーグ・チーム名・リンクを今回の値にする）
	 */
	@Update("""
			    UPDATE country_league_master
			    SET
			        league = #{league},
					team   = #{team},
					link   = #{link},
					del_flg = '0',
					update_time = CURRENT_TIMESTAMP
			    WHERE id = #{id} AND del_flg = '1';
			""")
	int reactivateById(@Param("league") String league,
			@Param("team") String team,
			@Param("link") String link,
			@Param("id") Integer id);

	@Update("""
			    UPDATE country_league_master
			    SET
					del_flg = '0',
					update_time = CURRENT_TIMESTAMP
			    WHERE id = #{id} AND del_flg = '1';
			""")
	int reviveById(@Param("id") Integer id);

	@Update("""
		    UPDATE country_league_master
		    SET
				del_flg = '1',
				update_time = CURRENT_TIMESTAMP
		    WHERE country = #{country} AND league = #{league} AND del_flg = '0';
		""")
	int logicalDeleteByCountryLeague(@Param("country") String country,
			@Param("league") String league);

	/**
	 * ID指定更新
	 *
	 * 仕様:
	 * - Service 側で merge 済みデータが渡される前提
	 * - 空/null/N/A で既存値を壊さないロジックは Service 側で実施
	 */
	@Update("""
		UPDATE country_league_master
		SET
			country = #{country},
			league = #{league},
			team = #{team},
			link = #{link},
			del_flg = COALESCE(NULLIF(#{delFlg}, ''), '0'),
			update_id = 'SYSTEM',
			update_time = CURRENT_TIMESTAMP
		WHERE id = #{id}
	""")
	int updateAllId(CountryLeagueMasterEntity entity);

	/**
	 * チームから国リーグを1件取得
	 */
	@Select("""
			    SELECT
			    	id,
			        country,
			        league,
			        sub_league AS subLeague,
			        team
			    FROM
			    	country_league_master
			    WHERE
			    	normalize(team, NFKC) = normalize(#{team}, NFKC)
			    AND
			    	del_flg = '0'
			    LIMIT 1;
			""")
	CountryLeagueMasterEntity findCountryLeagueByTeam(@Param("team") String team);

	/**
	 * チームが属する「国・リーグ」をすべて取得する（同名チーム対策・2026-10 追加）。
	 * <p>チーム名は NFKC 正規化し、空白を無視して比較する（「LDU キト」と「LDUキト」を同じとみなす）。
	 * 国・リーグごとに1行。del_flg はその国・リーグに有効行が1件でもあれば '0'。</p>
	 */
	@Select("""
			    SELECT
			    	MAX(id) AS id,
			    	country,
			    	league,
			    	MAX(sub_league) AS subLeague,
			    	MAX(team) AS team,
			    	MIN(del_flg) AS delFlg
			    FROM
			    	country_league_master
			    WHERE
			    	regexp_replace(normalize(team, NFKC), '\\s+', '', 'g')
			    		= regexp_replace(normalize(#{team}, NFKC), '\\s+', '', 'g')
			    	AND country IS NOT NULL AND BTRIM(country) <> ''
			    	AND league IS NOT NULL AND BTRIM(league) <> ''
			    GROUP BY
			    	country,
			    	league
			    ORDER BY
			    	MIN(del_flg),
			    	MAX(id) DESC
			""")
	List<CountryLeagueMasterEntity> findCountryLeaguesByTeam(@Param("team") String team);


	/**
	 * スクレイピング対象（all_league_scrape_master.disp_flg = '0'）のリーグにいる有効なチーム（JSON用）
	 * <p>B009 が大会のバケットへ出力する「チーム名つき b001_country_league.json」に使う（2026-11-02 追加）。
	 * リーグ所属チーム付け替え設定（bm_a034）に表示されるチームと同じ条件（del_flg = '0'）。
	 * 同じチームの行が複数あるときは id の大きい（新しい）行を先に返す（B009 で 1 チーム 1 行にまとめる）。</p>
	 */
	@Select("""
			    SELECT
			        c.id,
			        c.country,
			        c.league,
			        c.team,
			        c.link
			    FROM
			    	country_league_master c
			    WHERE
			    	c.del_flg = '0'
			    	AND EXISTS (
			    	    SELECT 1 FROM all_league_scrape_master a
			    	     WHERE a.country = c.country
			    	       AND a.league = c.league
			    	       AND a.disp_flg = '0'
			    	)
			    ORDER BY
			    	c.country, c.league, c.team, c.id DESC;
			""")
	List<CountryLeagueMasterEntity> findActiveTeamsAtCupJson();

	/**
	 * 有効なチーム（del_flg='0'）を全件取得する（country・league・team のみ）。
	 * B017（取るべきリーグ候補の通知）で「対象リーグのチームが出場しているか」の判定に使う。
	 */
	@Select("""
			    SELECT
			        country,
			        league,
			        team
			    FROM
			    	country_league_master
			    WHERE
			        del_flg = '0'
			""")
	List<CountryLeagueMasterEntity> findAllActiveTeams();

}
