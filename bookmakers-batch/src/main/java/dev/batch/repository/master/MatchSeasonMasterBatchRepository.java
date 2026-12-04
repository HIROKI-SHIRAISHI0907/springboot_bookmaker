package dev.batch.repository.master;

import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 試合ごとのシーズン（match_season）を決めるための master の読み取り（2026-12-04 追加）
 */
@Mapper
public interface MatchSeasonMasterBatchRepository {

	/** 国・リーグのシーズン（有効・開始日あり。日付は日本時間） */
	@Select("""
			    SELECT BTRIM(country) AS country, BTRIM(league) AS league, BTRIM(season_year) AS seasonyear,
			           to_char(start_season_date AT TIME ZONE 'Asia/Tokyo', 'YYYY-MM-DD') AS startdate
			    FROM country_league_season_master
			    WHERE del_flg = '0' AND start_season_date IS NOT NULL
			""")
	List<SeasonRow> findSeasons();

	/** 試合ID → 試合予定時間（日本時間 "yyyy-MM-dd HH:mm:ss"。同じ試合に複数あれば早いほう） */
	@Select({ "<script>",
			"SELECT substring(game_link from 'mid=([^&amp;]+)') AS mid,",
			"       to_char(MIN(future_time) AT TIME ZONE 'Asia/Tokyo', 'YYYY-MM-DD HH24:MI:SS') AS futuretime",
			"FROM future_master",
			"WHERE substring(game_link from 'mid=([^&amp;]+)') IN",
			"<foreach collection='mids' item='m' open='(' separator=',' close=')'>#{m}</foreach>",
			"GROUP BY 1",
			"</script>" })
	List<FutureTimeRow> findFutureTimes(@Param("mids") List<String> mids);

	class SeasonRow {
		private String country;
		private String league;
		private String seasonYear;
		private String startDate;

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

		public String getStartDate() {
			return startDate;
		}

		public void setStartDate(String startDate) {
			this.startDate = startDate;
		}
	}

	class FutureTimeRow {
		private String mid;
		private String futureTime;

		public String getMid() {
			return mid;
		}

		public void setMid(String mid) {
			this.mid = mid;
		}

		public String getFutureTime() {
			return futureTime;
		}

		public void setFutureTime(String futureTime) {
			this.futureTime = futureTime;
		}
	}
}
