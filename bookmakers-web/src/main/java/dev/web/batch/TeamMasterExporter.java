package dev.web.batch;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import dev.common.s3.S3Operator;
import lombok.extern.slf4j.Slf4j;

/**
 * 選手データ（B002 team-member スクレイパー）が読むチーム一覧を書き出す（2026-12-05 追加）
 *
 * <p>以前はチームデータ（team スクレイパー）が出した teamData_*.csv を読んでいたが、B004 が取り込むと消えるため、
 * team が動いた直後（月 1 回）しか選手データを取れなかった。チームマスタ（country_league_master の有効なチーム・リンク）を
 * s3://aws-s3-team-member-csv/json/team_master.csv（国,リーグ,チーム,チームリンク。UTF-8 BOM）に書き、スクレイパーはそれを読む。</p>
 * <p>B002 のスクレイパーを起動する直前に呼ぶ（{@link EcsScrapeTaskRunner}）。json/ の下に置くので、
 * B002 の取り込み（バケット直下の CSV を見る）には拾われない。</p>
 * @author shiraishitoshio
 */
@Slf4j
@Component
public class TeamMasterExporter {

	private final NamedParameterJdbcTemplate masterJdbcTemplate;

	private final S3Operator s3Operator;

	private final String bucket;

	private final String key;

	public TeamMasterExporter(@Qualifier("webMasterJdbcTemplate") NamedParameterJdbcTemplate masterJdbcTemplate,
			S3Operator s3Operator,
			@Value("${process.s3.buckets.teamMemberData:aws-s3-team-member-csv}") String bucket,
			@Value("${process.teamMember.teamListKey:json/team_master.csv}") String key) {
		this.masterJdbcTemplate = masterJdbcTemplate;
		this.s3Operator = s3Operator;
		this.bucket = bucket;
		this.key = key;
	}

	/**
	 * 書き出す
	 * @return 書いたチーム数
	 */
	public int export() throws Exception {
		String sql = "SELECT DISTINCT BTRIM(country) AS country, BTRIM(league) AS league, BTRIM(team) AS team, BTRIM(link) AS link"
				+ " FROM country_league_master"
				+ " WHERE del_flg = '0' AND NULLIF(BTRIM(team), '') IS NOT NULL AND NULLIF(BTRIM(link), '') IS NOT NULL"
				+ "   AND NULLIF(BTRIM(country), '') IS NOT NULL AND NULLIF(BTRIM(league), '') IS NOT NULL"
				+ " ORDER BY 1, 2, 3";
		List<Map<String, Object>> rows = masterJdbcTemplate.queryForList(sql, new MapSqlParameterSource());
		StringBuilder sb = new StringBuilder("﻿国,リーグ,チーム,チームリンク\r\n");
		for (Map<String, Object> r : rows) {
			sb.append(csv(r.get("country"))).append(',').append(csv(r.get("league"))).append(',')
					.append(csv(r.get("team"))).append(',').append(csv(r.get("link"))).append("\r\n");
		}
		Path tmp = Files.createTempFile("team_master", ".csv");
		try {
			Files.write(tmp, sb.toString().getBytes(StandardCharsets.UTF_8));
			s3Operator.uploadFile(bucket, key, tmp);
		} finally {
			Files.deleteIfExists(tmp);
		}
		log.info("[TeamMasterExporter] s3://{}/{} にチーム {} 件を書きました", bucket, key, rows.size());
		return rows.size();
	}

	private static String csv(Object v) {
		String s = v == null ? "" : String.valueOf(v);
		if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
			return "\"" + s.replace("\"", "\"\"") + "\"";
		}
		return s;
	}
}
