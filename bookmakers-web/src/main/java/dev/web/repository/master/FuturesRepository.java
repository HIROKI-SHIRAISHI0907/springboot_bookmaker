package dev.web.repository.master;

import java.sql.ResultSet;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import dev.common.util.DateOffsetDecisionUtil;
import lombok.Data;

/**
 * FuturesRepositoryクラス
 * ※ future_time を timestamp without time zone（JST壁時計）として扱う前提
 *
 * <p>2026-10 追加: findByFutureDate / countByFutureDate（指定日の試合予定一覧: bm_a030）</p>
 * @author shiraishitoshio
 *
 */
@Repository
public class FuturesRepository {

	private final NamedParameterJdbcTemplate masterJdbcTemplate;

	public FuturesRepository(
			@Qualifier("webMasterJdbcTemplate") NamedParameterJdbcTemplate masterJdbcTemplate) {
		this.masterJdbcTemplate = masterJdbcTemplate;
	}

	// --------------------------------------------------------
	// 一覧: GET /api/future/:country/:league/:team（チーム取得）
	// --------------------------------------------------------
	public String findTeamJa(String country, String league, String teamSlug) {
		String sql = """
				SELECT team
				FROM country_league_master
				WHERE country = :country
				  AND league  = :league
				  AND link LIKE :link
				LIMIT 1
				""";

		MapSqlParameterSource params = new MapSqlParameterSource()
				.addValue("country", country)
				.addValue("league", league)
				.addValue("link", "/team/" + teamSlug + "/%");

		List<String> results = masterJdbcTemplate.query(
				sql,
				params,
				(rs, rowNum) -> rs.getString("team"));

		return results.isEmpty() ? teamSlug : results.get(0);
	}


	public List<FutureMatchRow> findByIds(List<Long> ids) {
		if (ids == null || ids.isEmpty()) {
			return List.of();
		}

		String sql = """
				SELECT
				  seq AS id,
				  home_team_name,
				  away_team_name,
				  future_time
				FROM future_master
				WHERE seq IN (:ids)
				""";

		return masterJdbcTemplate.query(sql, Map.of("ids", ids), (rs, rowNum) -> {
			FutureMatchRow r = new FutureMatchRow();
			r.id = rs.getLong("id");
			r.homeTeamName = rs.getString("home_team_name");
			r.awayTeamName = rs.getString("away_team_name");

			OffsetDateTime ft = DateOffsetDecisionUtil.getOffsetDateTime(rs, "future_time");
			r.matchStartTime = DateOffsetDecisionUtil.toOffsetDateTimeJst(ft);

			return r;
		});
	}


	// ========= future_master =========
	public List<FutureMasterIngestRow> findFutureMasterByRegisterTime(String country, String team) {
		StringBuilder sql = new StringBuilder("""
				SELECT
					seq,
					game_team_category,
					future_time,
					home_team_name,
					away_team_name,
					game_link,
					start_flg
				FROM future_master
				WHERE 1 = 1
				""");

		MapSqlParameterSource params = new MapSqlParameterSource();

		if (country != null && !country.isBlank()) {
			sql.append("""
					AND game_team_category LIKE :countryLike
					""");
			params.addValue("countryLike", country.trim() + ":%");
		}

		if (team != null && !team.isBlank()) {
			sql.append("""
					AND
					(
						normalize(home_team_name, NFKC) = normalize(:homeTeamName, NFKC)
					OR
						normalize(away_team_name, NFKC) = normalize(:awayTeamName, NFKC)
					)
					""");
			params.addValue("homeTeamName", team);
			params.addValue("awayTeamName", team);
		}

		sql.append("""
				ORDER BY future_time ASC, seq ASC
				""");

		return masterJdbcTemplate.query(sql.toString(), params, (rs, rowNum) -> {
			FutureMasterIngestRow r = new FutureMasterIngestRow();
			r.seq = rs.getLong("seq");
			r.gameTeamCategory = rs.getString("game_team_category");

			OffsetDateTime ft = DateOffsetDecisionUtil.getOffsetDateTime(rs, "future_time");
			r.futureTime = DateOffsetDecisionUtil.toIsoJstString(ft);

			r.homeTeamName = rs.getString("home_team_name");
			r.awayTeamName = rs.getString("away_team_name");
			r.gameLink = rs.getString("game_link");
			r.startFlg = rs.getString("start_flg");

			return r;
		});
	}

	/**
	 * 突合確認参照（bm_a011）用: 指定国の future_master を1回の SQL で取得する。
	 * <ul>
	 *   <li>game_team_category が「国:」で始まる行</li>
	 *   <li>または、home / away チームがその国の country_league_master のチーム（NFKC 正規化で一致）の行
	 *       （game_team_category に国が付いていない行も拾うため）</li>
	 * </ul>
	 * 以前はチームごとに検索していた（チーム数ぶん future_master を全件走査）のを1回にまとめたもの。
	 * country が空なら全件。
	 *
	 * @param country 国名（例: 日本）
	 */
	public List<FutureMasterIngestRow> findFutureMasterForIngest(String country) {
		StringBuilder sql = new StringBuilder();
		MapSqlParameterSource params = new MapSqlParameterSource();

		if (country != null && !country.isBlank()) {
			// 2026-11 修正: チーム一覧を「x IN (SELECT ...)」で照らすと、future_master を全件読んで
			// 1 行ずつ normalize() を計算する（Seq Scan）。チーム一覧を配列（ARRAY(SELECT ...)）にして
			// 「= ANY(配列)」で照らすと、3 つの条件がそれぞれインデックスで引けて BitmapOr でまとまる。
			//   カテゴリ: idx_future_master_category_prefix（text_pattern_ops）
			//   ホーム  : idx_future_master_home_norm（normalize(home_team_name, NFKC)）
			//   アウェー: idx_future_master_away_norm（normalize(away_team_name, NFKC)）
			sql.append("""
					SELECT
						f.seq,
						f.game_team_category,
						f.future_time,
						f.home_team_name,
						f.away_team_name,
						f.game_link,
						f.start_flg
					FROM future_master f
					WHERE f.game_team_category LIKE :countryLike
					   OR normalize(f.home_team_name, NFKC) = ANY (ARRAY(
					          SELECT DISTINCT normalize(team, NFKC)
					          FROM country_league_master
					          WHERE country = :country AND team IS NOT NULL))
					   OR normalize(f.away_team_name, NFKC) = ANY (ARRAY(
					          SELECT DISTINCT normalize(team, NFKC)
					          FROM country_league_master
					          WHERE country = :country AND team IS NOT NULL))
					""");
			params.addValue("country", country.trim());
			params.addValue("countryLike", country.trim() + ":%");
		} else {
			sql.append("""
					SELECT
						f.seq,
						f.game_team_category,
						f.future_time,
						f.home_team_name,
						f.away_team_name,
						f.game_link,
						f.start_flg
					FROM future_master f
					""");
		}

		sql.append("""
				ORDER BY f.future_time ASC, f.seq ASC
				""");

		return masterJdbcTemplate.query(sql.toString(), params, (rs, rowNum) -> {
			FutureMasterIngestRow r = new FutureMasterIngestRow();
			r.seq = rs.getLong("seq");
			r.gameTeamCategory = rs.getString("game_team_category");

			OffsetDateTime ft = DateOffsetDecisionUtil.getOffsetDateTime(rs, "future_time");
			r.futureTime = DateOffsetDecisionUtil.toIsoJstString(ft);

			r.homeTeamName = rs.getString("home_team_name");
			r.awayTeamName = rs.getString("away_team_name");
			r.gameLink = rs.getString("game_link");
			r.startFlg = rs.getString("start_flg");

			return r;
		});
	}

	/**
	 * 互換用オーバーロード
	 */
	public List<FutureMasterIngestRow> findFutureMasterByRegisterTime(String country, String keyword,
			String team) {
		return findFutureMasterByRegisterTime(country, team);
	}

	// ========= 指定日の試合予定一覧（bm_a030） =========

	/**
	 * 指定日（日本時間 0:00〜翌 0:00）の条件。境目は DateOffsetDecisionUtil で日本時間の 0:00 を
	 * OffsetDateTime にして渡す（接続のタイムゾーンに左右されない。2026-11-04 Util に変更）。
	 */
	/**
	 * 指定日の条件。
	 * 2026-11-21: 国・リーグのシーズン期間（country_league_season_master）の外の試合は表示しない
	 * （例: コロンビア プリメーラ A のクラウスーラ終了後のプレーオフ）。
	 * <ul>
	 *   <li>カテゴリ「国: リーグ …」の 国 と、リーグ（完全一致、または「リーグ - …」）でシーズンの行を探す。</li>
	 *   <li>シーズンの行が無い（カップ戦など）・開始日か終了日が無い → 表示する（判断できないため）。</li>
	 *   <li>開始日〜終了日に試合開始日時が入る行が1つでもあれば表示する。</li>
	 *   <li>シーズンが終わっても終了日は残る（season_end_flg を立てる。2026-11-21）ので、終了日より前の試合は表示される。</li>
	 * </ul>
	 * バッチ（B005 の future_master 登録）の SeasonRangeChecker と同じ考え方。
	 */
	private static final String FUTURE_DATE_WHERE = """
			WHERE f.future_time >= :fromTime
			  AND f.future_time <  :toTime
			  AND NOT (
			    EXISTS (
			      SELECT 1 FROM country_league_season_master s
			      WHERE %1$s
			        AND s.start_season_date IS NOT NULL
			        AND s.end_season_date IS NOT NULL
			    )
			    AND NOT EXISTS (
			      SELECT 1 FROM country_league_season_master s
			      WHERE %1$s
			        AND s.start_season_date IS NOT NULL
			        AND s.end_season_date IS NOT NULL
			        AND f.future_time >= s.start_season_date
			        AND f.future_time <= s.end_season_date
			    )
			  )
			""".formatted("""
			s.del_flg = '0'
			        AND s.country = BTRIM(split_part(f.game_team_category, ':', 1))
			        AND left(BTRIM(substr(f.game_team_category, strpos(f.game_team_category, ':') + 1)), length(s.league)) = s.league
			        AND (length(BTRIM(substr(f.game_team_category, strpos(f.game_team_category, ':') + 1))) = length(s.league)
			             OR substr(BTRIM(substr(f.game_team_category, strpos(f.game_team_category, ':') + 1)), length(s.league) + 1, 2) = ' -')""");

	/** 指定日の条件のパラメータ（日本時間の 0:00 と翌日 0:00） */
	private static MapSqlParameterSource futureDateParams(LocalDate date) {
		return new MapSqlParameterSource()
				.addValue("fromTime", DateOffsetDecisionUtil.toStartOfDayJstOffsetDateTime(date.toString()))
				.addValue("toTime", DateOffsetDecisionUtil.toNextStartOfDayJstOffsetDateTime(date.toString()));
	}

	/**
	 * 指定日の試合予定を、試合開始日時順に1ページ分取得する。
	 *
	 * @param date 対象日（日本時間）
	 * @param offset 取得開始位置
	 * @param limit 取得件数
	 */
	public List<FutureMatchDateRow> findByFutureDate(LocalDate date, int offset, int limit) {
		String sql = """
				SELECT
				  f.seq,
				  f.game_team_category,
				  f.future_time,
				  f.home_team_name,
				  f.away_team_name,
				  NULLIF(BTRIM(f.game_link), '') AS game_link,
				  (regexp_match(f.game_link, 'mid=([A-Za-z0-9]+)'))[1] AS mid,
				  CAST((regexp_match(f.game_team_category, '(ラウンド|Round)\\s*([0-9]+)'))[2] AS INT) AS round_no,
				  f.start_flg
				FROM future_master f
				%s
				ORDER BY f.future_time ASC, f.seq ASC
				OFFSET :offset
				LIMIT :limit
				""".formatted(FUTURE_DATE_WHERE);

		MapSqlParameterSource params = futureDateParams(date)
				.addValue("offset", offset)
				.addValue("limit", limit);

		return masterJdbcTemplate.query(sql, params, (rs, rowNum) -> {
			FutureMatchDateRow r = new FutureMatchDateRow();
			r.setSeq(rs.getLong("seq"));
			r.setGameTeamCategory(rs.getString("game_team_category"));

			OffsetDateTime ft = DateOffsetDecisionUtil.getOffsetDateTime(rs, "future_time");
			r.setFutureTime(DateOffsetDecisionUtil.toIsoJstString(ft));
			r.setFutureTimeLocal(DateOffsetDecisionUtil.toJstLocalDateTimeString(ft));

			r.setHomeTeamName(rs.getString("home_team_name"));
			r.setAwayTeamName(rs.getString("away_team_name"));
			r.setGameLink(rs.getString("game_link"));
			r.setMid(rs.getString("mid"));

			int roundNo = rs.getInt("round_no");
			r.setRoundNo(rs.wasNull() ? null : roundNo);

			r.setStartFlg(rs.getString("start_flg"));
			return r;
		});
	}

	/** 指定日の試合予定の件数 */
	public long countByFutureDate(LocalDate date) {
		String sql = """
				SELECT COUNT(*)
				FROM future_master f
				%s
				""".formatted(FUTURE_DATE_WHERE);

		Long cnt = masterJdbcTemplate.queryForObject(sql,
				futureDateParams(date), Long.class);
		return cnt == null ? 0L : cnt;
	}

	// row classes
	public static class FutureMasterIngestRow {
		public Long seq;
		public String gameTeamCategory;
		public String futureTime;
		public String homeTeamName;
		public String awayTeamName;
		public String gameLink;
		public String startFlg;
	}

	public static class FutureMatchRow {
		public Long id;
		public String homeTeamName;
		public String awayTeamName;
		public OffsetDateTime matchStartTime;
	}

	/** 指定日の試合予定1行（bm_a030） */
	@Data
	public static class FutureMatchDateRow {
		private Long seq;
		private String gameTeamCategory;
		/** 試合開始日時（ISO・+09:00） */
		private String futureTime;
		/** 試合開始日時（"yyyy-MM-dd HH:mm:ss"・日本時間。static_data との突き合わせ用） */
		private String futureTimeLocal;
		private String homeTeamName;
		private String awayTeamName;
		private String gameLink;
		/** game_link の mid（無ければ null） */
		private String mid;
		private Integer roundNo;
		private String startFlg;
	}

	// ========= 各得点失点存在確認用 =========
	/**
	 * 各チームの試合候補（future_master）を返す
	 * - 対象: start_flg=1, future_time not null, チーム一致
	 * - リーグ: likeCond で絞る
	 * - 重複: (home, away, round_no) で DISTINCT
	 */
	public List<DataEachScoreLostDataResponseDTO> findEachScoreLoseMatchesExistsList(
			String country, String league, String teamJa) {

		String likeCond = country + ": " + league + "%";

		String sql = """
				WITH base AS (
				  SELECT
				    f.seq,
				    f.game_team_category AS data_category,
				    f.future_time        AS record_time,
				    f.home_team_name     AS home_team_name,
				    f.away_team_name     AS away_team_name,
				    NULLIF(BTRIM(f.game_link), '') AS link,
				    (regexp_match(f.game_link, 'mid=([A-Za-z0-9]+)'))[1] AS mid,
				    CASE
				      WHEN regexp_match(f.game_team_category, '(ラウンド|Round)\\\\s*([0-9]+)') IS NULL THEN NULL
				      ELSE CAST((regexp_match(f.game_team_category, '(ラウンド|Round)\\\\s*([0-9]+)'))[2] AS INT)
				    END AS round_no,
				    COALESCE(f.update_time, f.register_time, f.data_time, f.future_time) AS ut
				  FROM future_master f
				  WHERE f.start_flg = '1'
				    AND f.future_time IS NOT NULL
				    AND (f.home_team_name = :teamJa OR f.away_team_name = :teamJa)
				    AND f.game_team_category LIKE :likeCond
				    AND f.game_link IS NOT NULL
				    AND f.game_link ~ 'mid='
				),
				picked AS (
				  SELECT DISTINCT ON (mid)
				    seq, data_category, record_time, home_team_name, away_team_name, link, mid, round_no
				  FROM base
				  WHERE mid IS NOT NULL AND mid <> ''
				  ORDER BY mid, ut DESC, seq DESC
				)
				SELECT *
				FROM picked
				ORDER BY round_no DESC
				""";

		var params = new MapSqlParameterSource()
				.addValue("teamJa", teamJa)
				.addValue("likeCond", likeCond);

		RowMapper<DataEachScoreLostDataResponseDTO> rm = (ResultSet rs, int rowNum) -> {
			var dto = new DataEachScoreLostDataResponseDTO();
			dto.setSeq(rs.getLong("seq"));
			dto.setDataCategory(rs.getString("data_category"));

			int roundNo = rs.getInt("round_no");
			dto.setRoundNo(rs.wasNull() ? null : String.valueOf(roundNo));

			OffsetDateTime rt = DateOffsetDecisionUtil.getOffsetDateTime(rs, "record_time");
			dto.setRecordTime(DateOffsetDecisionUtil.toIsoJstString(rt));

			dto.setHomeTeamName(rs.getString("home_team_name"));
			dto.setAwayTeamName(rs.getString("away_team_name"));
			dto.setLink(rs.getString("link"));
			return dto;
		};

		return masterJdbcTemplate.query(sql, params, rm);
	}

	@Data
	public class DataEachScoreLostDataResponseDTO {
		private Long seq;
		private String dataCategory;
		private String roundNo;
		private String recordTime;
		private String homeTeamName;
		private String awayTeamName;
		private Integer homeScore;
		private Integer awayScore;
		private String link;
	}

	// 過去の試合予定日用キックオフ時間取得
	public Map<String, String> findFutureTimeByGameLinks(String country, String league, List<String> links) {
		if (links == null || links.isEmpty()) {
			return Map.of();
		}

		String likeCond = country + ": " + league + "%";

		String sql = """
				SELECT DISTINCT ON (NULLIF(BTRIM(f.game_link), ''))
				  NULLIF(BTRIM(f.game_link), '') AS game_link,
				  f.future_time
				FROM future_master f
				WHERE f.start_flg = '1'
				  AND f.game_team_category LIKE :likeCond
				  AND NULLIF(BTRIM(f.game_link), '') IN (:links)
				ORDER BY NULLIF(BTRIM(f.game_link), ''), COALESCE(f.update_time, f.register_time) DESC, f.seq DESC
				""";

		var params = new MapSqlParameterSource()
				.addValue("likeCond", likeCond)
				.addValue("links", links);

		return masterJdbcTemplate.query(sql, params, (ResultSet rs) -> {
			java.util.Map<String, String> out = new java.util.HashMap<>();
			while (rs.next()) {
				String link = rs.getString("game_link");
				OffsetDateTime ft = DateOffsetDecisionUtil.getOffsetDateTime(rs, "future_time");
				if (link == null || link.isBlank() || ft == null) {
					continue;
				}
				out.put(link, DateOffsetDecisionUtil.toIsoJstString(ft));
			}
			return out;
		});
	}

	// “matchKey” を game_link から抽出
	public java.util.Set<String> findExistingMatchKeys(List<String> keys) {
		if (keys == null || keys.isEmpty()) {
			return java.util.Set.of();
		}

		String sql = """
				WITH base AS (
				  SELECT
				    COALESCE(
				      NULLIF((regexp_match(f.game_link, 'mid=([A-Za-z0-9]+)'))[1], ''),
				      NULLIF(BTRIM(f.game_link), '')
				    ) AS match_key
				  FROM future_master f
				  WHERE f.game_link IS NOT NULL
				)
				SELECT DISTINCT match_key
				FROM base
				WHERE match_key IN (:keys)
				""";

		var params = new MapSqlParameterSource().addValue("keys", keys);
		List<String> xs = masterJdbcTemplate.query(sql, params, (rs, rowNum) -> rs.getString("match_key"));
		return new java.util.HashSet<>(xs);
	}

	// 「matchKey(mid)→game_link」取得メソッド
	public Map<String, String> findGameLinksByMatchKeys(List<String> keys) {
		if (keys == null || keys.isEmpty()) {
			return Map.of();
		}

		String sql = """
				WITH base AS (
				  SELECT
				    (regexp_match(f.game_link, 'mid=([A-Za-z0-9]+)'))[1] AS mid,
				    NULLIF(BTRIM(f.game_link), '') AS game_link,
				    COALESCE(f.update_time, f.register_time) AS ut,
				    f.seq AS seq
				  FROM future_master f
				  WHERE f.game_link IS NOT NULL
				    AND f.game_link ~ 'mid='
				),
				picked AS (
				  SELECT DISTINCT ON (mid)
				    mid, game_link
				  FROM base
				  WHERE mid IN (:keys)
				  ORDER BY mid, ut DESC, seq DESC
				)
				SELECT mid, game_link
				FROM picked
				""";

		var params = new MapSqlParameterSource().addValue("keys", keys);

		List<Map.Entry<String, String>> rows = masterJdbcTemplate.query(sql, params,
				(rs, rowNum) -> Map.entry(rs.getString("mid"), rs.getString("game_link")));

		Map<String, String> out = new java.util.HashMap<>();
		for (var e : rows) {
			if (e.getKey() != null && e.getValue() != null) {
				out.put(e.getKey(), e.getValue());
			}
		}
		return out;
	}

	/**
	 * 更新: 指定した home/away チーム名(NFKC正規化して比較)に紐づく future_master の
	 * dataCategory を、同一 home/away の組み合わせを持つ行すべてに対して新しい値で上書きする。
	 *
	 * @param homeTeamName 更新対象を絞り込むホームチーム名
	 * @param awayTeamName 更新対象を絞り込むアウェーチーム名
	 * @param newDataCategory 上書き後の dataCategory
	 * @return 更新された行数(同一 home/away の組み合わせを持つ行が複数あれば2件以上になり得る)
	 */
	public int updateNewDataCategory(String homeTeamName, String awayTeamName, String newDataCategory) {

		String sql = """
				UPDATE future_master
				SET
					game_team_category = :newDataCategory,
					update_time = CURRENT_TIMESTAMP
				WHERE normalize(home_team_name, NFKC) = normalize(:homeTeamName, NFKC)
				  AND normalize(away_team_name, NFKC) = normalize(:awayTeamName, NFKC)
				""";

		MapSqlParameterSource params = new MapSqlParameterSource();
		params.addValue("homeTeamName", homeTeamName);
		params.addValue("awayTeamName", awayTeamName);
		params.addValue("newDataCategory", newDataCategory);

		return masterJdbcTemplate.update(sql, params);
	}

	/**
	 * 同じ対戦で、今のカテゴリが current の試合予定だけカテゴリを上書きする（2026-12-06 追加）。
	 * current が空文字ならカテゴリなしの行。データカテゴリ統一管理で、同じ対戦の別の試合（プレーオフなど）を巻き込まないため。
	 *
	 * @return 更新された行数
	 */
	public int updateNewDataCategory(String homeTeamName, String awayTeamName, String currentDataCategory, String newDataCategory) {

		String sql = """
				UPDATE future_master
				SET
					game_team_category = :newDataCategory,
					update_time = CURRENT_TIMESTAMP
				WHERE normalize(home_team_name, NFKC) = normalize(:homeTeamName, NFKC)
				  AND normalize(away_team_name, NFKC) = normalize(:awayTeamName, NFKC)
				  AND normalize(BTRIM(COALESCE(game_team_category, '')), NFKC) = normalize(BTRIM(:currentDataCategory), NFKC)
				""";

		MapSqlParameterSource params = new MapSqlParameterSource();
		params.addValue("homeTeamName", homeTeamName);
		params.addValue("awayTeamName", awayTeamName);
		params.addValue("currentDataCategory", currentDataCategory);
		params.addValue("newDataCategory", newDataCategory);

		return masterJdbcTemplate.update(sql, params);
	}

	/** リーグ名の置き換え: 対象の行数（game_team_category が「国: 旧リーグ」か「国: 旧リーグ - …」。2026-12-02 追加） */
	public long countByLeaguePrefix(String prefix) {
		String sql = "SELECT COUNT(*) FROM future_master WHERE game_team_category = :prefix"
				+ " OR left(game_team_category, char_length(:prefix) + 3) = :prefix || ' - '";
		Long n = masterJdbcTemplate.queryForObject(sql, new MapSqlParameterSource("prefix", prefix), Long.class);
		return n == null ? 0L : n;
	}

	/** リーグ名の置き換え: 「国: 旧リーグ」→「国: 新リーグ」（後ろの " - ラウンド N" などは残す。2026-12-02 追加） */
	public int renameLeaguePrefix(String fromPrefix, String toPrefix) {
		String sql = "UPDATE future_master SET"
				+ " game_team_category = :toPrefix || substr(game_team_category, char_length(:fromPrefix) + 1),"
				+ " update_time = CURRENT_TIMESTAMP"
				+ " WHERE game_team_category = :fromPrefix"
				+ " OR left(game_team_category, char_length(:fromPrefix) + 3) = :fromPrefix || ' - '";
		MapSqlParameterSource params = new MapSqlParameterSource();
		params.addValue("fromPrefix", fromPrefix);
		params.addValue("toPrefix", toPrefix);
		return masterJdbcTemplate.update(sql, params);
	}


	// ========= シーズン期間（突合確認参照 bm_a011。2026-12-04 追加） =========

	/** 国・リーグのシーズン期間 1 行 */
	public static class SeasonRange {
		public String country;
		public String league;
		public OffsetDateTime start;
		public OffsetDateTime end;
	}

	/**
	 * 国・リーグのシーズン期間（country_league_season_master。有効で、開始日・終了日の両方があるもの）。
	 * 試合予定・リアルタイムデータ突合確認参照で、シーズン期間の外の試合を出さないために使う
	 * （指定日の試合予定一覧 {@code FUTURE_DATE_WHERE} と同じ考え方）。
	 *
	 * @param country 国（空なら全部）
	 */
	public List<SeasonRange> findSeasonRanges(String country) {
		String sql = "SELECT BTRIM(country) AS country, BTRIM(league) AS league, start_season_date, end_season_date"
				+ " FROM country_league_season_master"
				+ " WHERE del_flg = '0' AND start_season_date IS NOT NULL AND end_season_date IS NOT NULL"
				+ " AND (CAST(:country AS text) = '' OR BTRIM(country) = CAST(:country AS text))";
		String c = country == null ? "" : country.trim();
		return masterJdbcTemplate.query(sql, new MapSqlParameterSource("country", c), (rs, n) -> {
			SeasonRange r = new SeasonRange();
			r.country = rs.getString("country");
			r.league = rs.getString("league");
			r.start = DateOffsetDecisionUtil.getOffsetDateTime(rs, "start_season_date");
			r.end = DateOffsetDecisionUtil.getOffsetDateTime(rs, "end_season_date");
			return r;
		});
	}

	// ========= リーグ名の別名（bm_a042。2026-12-04 追加） =========

	/**
	 * リーグ名の別名を登録する（league_name_alias）。バッチ（B008 / B005）は取り込みのときに
	 * 「国: 別名 …」を「国: 正しい名前 …」に直す。逆向き（別名 = 正しい名前）の行は無効にする（行ったり来たりしないように）。
	 *
	 * @return 登録・更新した行数
	 */
	public int upsertLeagueAlias(String country, String aliasLeague, String league) {
		MapSqlParameterSource p = new MapSqlParameterSource()
				.addValue("country", country.trim())
				.addValue("alias", aliasLeague.trim())
				.addValue("league", league.trim());
		masterJdbcTemplate.update("UPDATE league_name_alias SET del_flg = '1', update_id = 'A042', update_time = CURRENT_TIMESTAMP"
				+ " WHERE country = :country AND alias_league = :league AND del_flg = '0'", p);
		// 前に「別名 → 旧名」としていたものは、新しい名前に向け直す
		masterJdbcTemplate.update("UPDATE league_name_alias SET league = :league, update_id = 'A042', update_time = CURRENT_TIMESTAMP"
				+ " WHERE country = :country AND league = :alias AND del_flg = '0'", p);
		return masterJdbcTemplate.update("INSERT INTO league_name_alias (country, alias_league, league, del_flg,"
				+ " register_id, register_time, update_id, update_time)"
				+ " VALUES (:country, :alias, :league, '0', 'A042', CURRENT_TIMESTAMP, 'A042', CURRENT_TIMESTAMP)"
				+ " ON CONFLICT (country, alias_league) DO UPDATE SET league = EXCLUDED.league, del_flg = '0',"
				+ " update_id = 'A042', update_time = CURRENT_TIMESTAMP", p);
	}
}
