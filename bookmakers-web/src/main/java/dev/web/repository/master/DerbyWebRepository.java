package dev.web.repository.master;

import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import dev.common.util.DateOffsetDecisionUtil;
import dev.web.api.bm_a044.DerbyDTO;

/**
 * ダービーの設定（derby_master。2026-12-04 追加）
 * @author shiraishitoshio
 */
@Repository
public class DerbyWebRepository {

	private final NamedParameterJdbcTemplate masterJdbcTemplate;

	public DerbyWebRepository(@Qualifier("webMasterJdbcTemplate") NamedParameterJdbcTemplate masterJdbcTemplate) {
		this.masterJdbcTemplate = masterJdbcTemplate;
	}

	/** 有効なダービー（国 → チームの順） */
	public List<DerbyDTO> findAll() {
		String sql = "SELECT id, country, team1, team2, derby_name, update_time, update_id FROM derby_master"
				+ " WHERE del_flg = '0' ORDER BY country COLLATE \"ja-x-icu\", team1 COLLATE \"ja-x-icu\", team2 COLLATE \"ja-x-icu\"";
		return masterJdbcTemplate.query(sql, new MapSqlParameterSource(), (rs, n) -> {
			DerbyDTO d = new DerbyDTO();
			d.setId(rs.getLong("id"));
			d.setCountry(rs.getString("country"));
			d.setTeam1(rs.getString("team1"));
			d.setTeam2(rs.getString("team2"));
			d.setDerbyName(rs.getString("derby_name"));
			d.setUpdateTime(DateOffsetDecisionUtil.getJstLocalDateTimeString(rs, "update_time"));
			d.setUpdateId(rs.getString("update_id"));
			return d;
		});
	}

	/** 国のチーム（チームマスタの有効なチーム。名前の順） */
	public List<String> findTeams(String country) {
		// 2026-12-06 修正: 「ORDER BY 1 COLLATE ...」は列番号ではなく数字 1 に照合順序を付ける意味になり
		// 「collations are not supported by type integer」で失敗していた（国・チームの一覧が空になっていた）
		String sql = "SELECT team FROM (SELECT DISTINCT BTRIM(team) AS team FROM country_league_master"
				+ " WHERE BTRIM(country) = :country AND del_flg = '0' AND NULLIF(BTRIM(team), '') IS NOT NULL) x"
				+ " ORDER BY team COLLATE \"ja-x-icu\"";
		return masterJdbcTemplate.queryForList(sql, new MapSqlParameterSource("country", country), String.class);
	}

	/** 国の一覧（チームマスタの有効なチームがある国） */
	public List<String> findCountries() {
		String sql = "SELECT country FROM (SELECT DISTINCT BTRIM(country) AS country FROM country_league_master"
				+ " WHERE del_flg = '0' AND NULLIF(BTRIM(country), '') IS NOT NULL) x ORDER BY country COLLATE \"ja-x-icu\"";
		return masterJdbcTemplate.queryForList(sql, new MapSqlParameterSource(), String.class);
	}

	/** 登録（同じ組み合わせが削除済みならそれを戻して上書き） */
	public int insert(String country, String team1, String team2, String name, String user) {
		String sql = "INSERT INTO derby_master (country, team1, team2, derby_name, del_flg, register_id, register_time, update_id, update_time)"
				+ " VALUES (:country, :team1, :team2, :name, '0', :user, CURRENT_TIMESTAMP, :user, CURRENT_TIMESTAMP)"
				+ " ON CONFLICT (country, team1, team2) DO UPDATE SET derby_name = EXCLUDED.derby_name, del_flg = '0',"
				+ " update_id = EXCLUDED.update_id, update_time = CURRENT_TIMESTAMP"
				+ " WHERE derby_master.del_flg = '1'";
		return masterJdbcTemplate.update(sql, params(country, team1, team2, name, user));
	}

	/** 更新 */
	public int update(long id, String country, String team1, String team2, String name, String user) {
		String sql = "UPDATE derby_master SET country = :country, team1 = :team1, team2 = :team2, derby_name = :name,"
				+ " update_id = :user, update_time = CURRENT_TIMESTAMP WHERE id = :id AND del_flg = '0'";
		return masterJdbcTemplate.update(sql, params(country, team1, team2, name, user).addValue("id", id));
	}

	/** 削除（論理削除） */
	public int delete(long id, String user) {
		return masterJdbcTemplate.update("UPDATE derby_master SET del_flg = '1', update_id = :user, update_time = CURRENT_TIMESTAMP"
				+ " WHERE id = :id AND del_flg = '0'", new MapSqlParameterSource("id", id).addValue("user", user));
	}

	/** 同じ組み合わせが（別の id で）有効にあるか */
	public boolean existsActive(String country, String team1, String team2, Long exceptId) {
		String sql = "SELECT EXISTS (SELECT 1 FROM derby_master WHERE country = :country AND team1 = :team1 AND team2 = :team2"
				+ " AND del_flg = '0' AND (CAST(:id AS bigint) IS NULL OR id <> :id))";
		Boolean b = masterJdbcTemplate.queryForObject(sql, params(country, team1, team2, null, null).addValue("id", exceptId), Boolean.class);
		return Boolean.TRUE.equals(b);
	}

	private static MapSqlParameterSource params(String country, String team1, String team2, String name, String user) {
		return new MapSqlParameterSource().addValue("country", country).addValue("team1", team1).addValue("team2", team2)
				.addValue("name", name).addValue("user", user);
	}
}
