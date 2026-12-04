package dev.batch.repository.bm;

import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 試合ごとのシーズン（match_season。soccer_bm。2026-12-04 追加）
 * <p>B008 の最後に、まだシーズンが決まっていない試合を決めて入れる（{@code dev.batch.service.MatchSeasonService}）。</p>
 */
@Mapper
public interface MatchSeasonBatchRepository {

	/**
	 * シーズンをまだ決めていない試合（match_season に無い、または決められなかった行で 1 日以上たったもの）。
	 * 新しい試合から順に limit 件。days &gt; 0 なら直近 days 日に記録した行だけ見る（毎回の負荷を小さくする）。0 なら全期間（今ある試合を埋めるとき）。
	 * category: 一番新しい行のカテゴリ / firstlive: 試合中に記録した最初の時刻（日本時間。手動取得の行は除く）
	 */
	@Select({ "<script>",
			"SELECT BTRIM(s.match_id) AS matchid,",
			"       (array_agg(BTRIM(s.data_category) ORDER BY s.record_time DESC NULLS LAST))[1] AS category,",
			"       to_char(MIN(s.record_time) FILTER (WHERE COALESCE(CAST(s.add_manual_flg AS text), '') &lt;&gt; '1'),",
			"               'YYYY-MM-DD HH24:MI:SS') AS firstlive",
			"FROM static_data s",
			"WHERE NULLIF(BTRIM(s.match_id), '') IS NOT NULL",
			"<if test='days &gt; 0'>",
			"  AND s.record_time &gt;= CURRENT_TIMESTAMP - make_interval(days =&gt; #{days})",
			"</if>",
			"  AND NOT EXISTS (",
			"      SELECT 1 FROM match_season m",
			"      WHERE m.match_id = BTRIM(s.match_id)",
			"        AND (m.season_year IS NOT NULL OR m.update_time &gt; CURRENT_TIMESTAMP - INTERVAL '1 day'))",
			"GROUP BY 1",
			"ORDER BY MAX(s.record_time) DESC NULLS LAST",
			"LIMIT #{limit}",
			"</script>" })
	List<UnassignedMatch> findUnassigned(@Param("limit") int limit, @Param("days") int days);

	/** 入れる（決められなかった行は、決まったら上書きする） */
	@Insert("""
			    INSERT INTO match_season (match_id, country, league, season_year, match_time, source,
			                              register_id, register_time, update_id, update_time)
			    VALUES (#{matchId}, #{country,jdbcType=VARCHAR}, #{league,jdbcType=VARCHAR}, #{seasonYear,jdbcType=VARCHAR},
			            CAST(#{matchTime,jdbcType=VARCHAR} AS timestamp), #{source},
			            'B008', CURRENT_TIMESTAMP, 'B008', CURRENT_TIMESTAMP)
			    ON CONFLICT (match_id) DO UPDATE SET
			        country = EXCLUDED.country, league = EXCLUDED.league, season_year = EXCLUDED.season_year,
			        match_time = EXCLUDED.match_time, source = EXCLUDED.source,
			        update_id = 'B008', update_time = CURRENT_TIMESTAMP
			    WHERE match_season.season_year IS NULL
			""")
	int upsert(MatchSeasonRow row);

	/** シーズンが決まっていない試合 */
	class UnassignedMatch {
		private String matchId;
		private String category;
		private String firstLive;

		public String getMatchId() {
			return matchId;
		}

		public void setMatchId(String matchId) {
			this.matchId = matchId;
		}

		public String getCategory() {
			return category;
		}

		public void setCategory(String category) {
			this.category = category;
		}

		public String getFirstLive() {
			return firstLive;
		}

		public void setFirstLive(String firstLive) {
			this.firstLive = firstLive;
		}
	}

	/** 入れる 1 行（match_time は日本時間の "yyyy-MM-dd HH:mm:ss"） */
	class MatchSeasonRow {
		private String matchId;
		private String country;
		private String league;
		private String seasonYear;
		private String matchTime;
		private String source;

		public String getMatchId() {
			return matchId;
		}

		public void setMatchId(String matchId) {
			this.matchId = matchId;
		}

		public String getCountry() {
			return country;
		}

		public void setCountry(String country) {
			this.country = country;
		}

		public String getLeague() {
			return league;
		}

		public void setLeague(String league) {
			this.league = league;
		}

		public String getSeasonYear() {
			return seasonYear;
		}

		public void setSeasonYear(String seasonYear) {
			this.seasonYear = seasonYear;
		}

		public String getMatchTime() {
			return matchTime;
		}

		public void setMatchTime(String matchTime) {
			this.matchTime = matchTime;
		}

		public String getSource() {
			return source;
		}

		public void setSource(String source) {
			this.source = source;
		}
	}
}
