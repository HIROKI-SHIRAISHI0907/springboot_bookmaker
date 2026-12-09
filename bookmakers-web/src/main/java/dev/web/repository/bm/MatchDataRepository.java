package dev.web.repository.bm;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import dev.web.api.common.AdminSeasonScope;

import dev.common.util.DateOffsetDecisionUtil;
import dev.web.api.bm_a018.MatchDataByDateItemResource;

/**
 * 対戦データ検索Repository
 */
@Repository
public class MatchDataRepository {

    private final NamedParameterJdbcTemplate bmJdbcTemplate;

    /** シーズンの期間内の試合だけにする（2026-12-09 追加） */
    private final AdminSeasonScope adminSeasonScope;

    public MatchDataRepository(
            @Qualifier("bmJdbcTemplate") NamedParameterJdbcTemplate bmJdbcTemplate,
            AdminSeasonScope adminSeasonScope
    ) {
        this.bmJdbcTemplate = bmJdbcTemplate;
        this.adminSeasonScope = adminSeasonScope;
    }

    /**
     * シーズンの期間内の試合だけ（2026-12-09 追加。{@link AdminSeasonScope}）。
     * 試合の日時はその日の最初の記録日時（試合開始のころ）で判定する
     * （最終節が日付をまたいで終わっても、最終日の試合として出すため）。
     */
    private static final String SEASON_VISIBLE = AdminSeasonScope.visibleSql("dataCategory", "firstRecordTime");

    /**
     * 指定日の対戦データ総件数を取得
     */
    public int countMatchDataByDate(String targetDate) {
        String sql = """
            WITH ranked AS (
                SELECT
                    d.data_category   AS dataCategory,
                    d.record_time     AS sortRecordTime,
                    MIN(d.record_time) OVER (
                        PARTITION BY COALESCE(
                            NULLIF(d.match_id, ''),
                            NULLIF(d.game_id, ''),
                            d.home_team_name || '|' || d.away_team_name || '|' || COALESCE(d.data_category, '')
                        )
                    ) AS firstRecordTime,
                    ROW_NUMBER() OVER (
                        PARTITION BY COALESCE(
                            NULLIF(d.match_id, ''),
                            NULLIF(d.game_id, ''),
                            d.home_team_name || '|' || d.away_team_name || '|' || COALESCE(d.data_category, '')
                        )
                        ORDER BY d.record_time DESC NULLS LAST, d.seq_key DESC
                    ) AS rn
                FROM static_data d
                WHERE d.record_time >= :fromTime AND d.record_time < :toTime
            )
            SELECT COUNT(*)
            FROM ranked
            WHERE rn = 1
              AND """ + SEASON_VISIBLE;

        Integer count = bmJdbcTemplate.queryForObject(
                sql,
                dateParams(targetDate).addValue(AdminSeasonScope.PARAM, adminSeasonScope.json()),
                Integer.class);

        return count == null ? 0 : count;
    }

    /**
     * 指定日の対戦データをページ単位で取得
     * - data.record_time を日付検索
     * - 同一試合内で最新1件だけ返す
     */
    public List<MatchDataByDateItemResource> findMatchDataByDate(String targetDate, int limit, int offset) {
        String sql = """
            WITH ranked AS (
                SELECT
                    COALESCE(
                        NULLIF(d.match_id, ''),
                        NULLIF(d.game_id, ''),
                        d.home_team_name || '|' || d.away_team_name || '|' || COALESCE(d.data_category, '')
                    ) AS match_key,
                    d.match_id        AS matchId,
                    d.game_id         AS gameId,
                    d.data_category   AS dataCategory,
                    d.home_team_name  AS homeTeamName,
                    d.away_team_name  AS awayTeamName,
                    d.add_manual_flg  AS addManualFlg,
                    d.record_time     AS recordTime,
                    d.record_time     AS sortRecordTime,
                    MIN(d.record_time) OVER (
                        PARTITION BY COALESCE(
                            NULLIF(d.match_id, ''),
                            NULLIF(d.game_id, ''),
                            d.home_team_name || '|' || d.away_team_name || '|' || COALESCE(d.data_category, '')
                        )
                    ) AS firstRecordTime,
                    ROW_NUMBER() OVER (
                        PARTITION BY COALESCE(
                            NULLIF(d.match_id, ''),
                            NULLIF(d.game_id, ''),
                            d.home_team_name || '|' || d.away_team_name || '|' || COALESCE(d.data_category, '')
                        )
                        ORDER BY d.record_time DESC NULLS LAST, d.seq_key DESC
                    ) AS rn
                FROM static_data d
                WHERE d.record_time >= :fromTime AND d.record_time < :toTime
            )
            SELECT
                match_key     AS matchKey,
                matchId,
                gameId,
                dataCategory,
                homeTeamName,
                awayTeamName,
                addManualFlg,
                recordTime
            FROM ranked
            WHERE rn = 1
              AND """ + SEASON_VISIBLE + """
            ORDER BY sortRecordTime DESC
            LIMIT :limit OFFSET :offset
        """;

        return bmJdbcTemplate.query(
            sql,
            dateParams(targetDate)
                .addValue(AdminSeasonScope.PARAM, adminSeasonScope.json())
                .addValue("limit", limit)
                .addValue("offset", offset),
            (rs, n) -> {
                MatchDataByDateItemResource item = new MatchDataByDateItemResource();
                item.setMatchKey(rs.getString("matchKey"));
                item.setMatchId(rs.getString("matchId"));
                item.setGameId(rs.getString("gameId"));
                item.setDataCategory(rs.getString("dataCategory"));
                item.setHomeTeamName(rs.getString("homeTeamName"));
                item.setAwayTeamName(rs.getString("awayTeamName"));
                item.setAddManualFlg(rs.getString("addManualFlg"));
                item.setRecordTime(DateOffsetDecisionUtil.getJstLocalDateTimeString(rs, "recordTime")); // 日本時間（2026-11-04）
                return item;
            }
        );
    }

    /**
     * csv_detail_manage に一致するレコードが存在するかを判定する。
     * data_category は完全一致、home/away は表記ゆれを吸収するため NFKC 正規化した上で比較する。
     * season は country/league からの再計算に依存すると batch 側の算出ロジックとズレるリスクがあるため、
     * 判定条件から除外している。
     */
    public boolean existsCsvDetailManage(String dataCategory, String homeTeamName, String awayTeamName) {
        String sql = """
            SELECT COUNT(*)
            FROM csv_detail_manage
            WHERE data_category = :dataCategory
              AND normalize(home_team_name, NFKC) = normalize(:homeTeamName, NFKC)
              AND normalize(away_team_name, NFKC) = normalize(:awayTeamName, NFKC)
        """;
        Integer count = bmJdbcTemplate.queryForObject(
                sql,
                new MapSqlParameterSource()
                        .addValue("dataCategory", dataCategory)
                        .addValue("homeTeamName", homeTeamName)
                        .addValue("awayTeamName", awayTeamName),
                Integer.class);
        return count != null && count > 0;
    }

    /**
     * 指定した matchId 群のうち、同一試合の times に
     *   「前半の任意の時間」「ハーフタイム」「後半の任意の時間」「終了済」
     * の4種類がすべて存在する matchId の集合を返す（統計CSV作成可の判定に使用）。
     *
     * 前半: times 先頭の数字が 0〜45（"45+2'" などのアディショナルタイムを含む）
     * 後半: times 先頭の数字が 46以上（"90+3'" などを含む）
     */
    public Set<String> findMatchIdsWithAllPhases(List<String> matchIds) {
        if (matchIds == null || matchIds.isEmpty()) {
            return Set.of();
        }
        String sql = """
            WITH t AS (
                SELECT
                    match_id,
                    TRIM(times) AS times,
                    CAST(SUBSTRING(TRIM(times) FROM '^([0-9]+)') AS INTEGER) AS minute
                FROM static_data
                WHERE match_id IN (:matchIds)
                  AND times IS NOT NULL
                  AND TRIM(times) <> ''
            )
            SELECT match_id
            FROM t
            GROUP BY match_id
            HAVING BOOL_OR(minute BETWEEN 0 AND 45)
               AND BOOL_OR(times = 'ハーフタイム')
               AND BOOL_OR(minute >= 46)
               AND BOOL_OR(times = '終了済')
        """;
        List<String> rows = bmJdbcTemplate.queryForList(
                sql,
                new MapSqlParameterSource().addValue("matchIds", matchIds),
                String.class);
        return new HashSet<>(rows);
    }


    /**
     * 指定した matchId 群の、試合の段階ごとの有無（2026-12-04 追加。統計CSV作成非対象の理由の表示用）。
     * 値は [前半の時間, ハーフタイム, 後半の時間, 終了済] の有無。データの無い matchId は入らない。
     */
    public java.util.Map<String, boolean[]> findPhaseFlags(List<String> matchIds) {
        java.util.Map<String, boolean[]> out = new java.util.HashMap<>();
        if (matchIds == null || matchIds.isEmpty()) {
            return out;
        }
        String sql = """
            WITH t AS (
                SELECT
                    match_id,
                    TRIM(times) AS times,
                    CAST(SUBSTRING(TRIM(times) FROM '^([0-9]+)') AS INTEGER) AS minute
                FROM static_data
                WHERE match_id IN (:matchIds)
                  AND times IS NOT NULL
                  AND TRIM(times) <> ''
            )
            SELECT match_id,
                   BOOL_OR(minute BETWEEN 0 AND 45) AS first_half,
                   BOOL_OR(times = 'ハーフタイム') AS half_time,
                   BOOL_OR(minute >= 46) AS second_half,
                   BOOL_OR(times = '終了済') AS finished
            FROM t
            GROUP BY match_id
        """;
        bmJdbcTemplate.query(sql, new MapSqlParameterSource().addValue("matchIds", matchIds), rs -> {
            out.put(rs.getString("match_id"), new boolean[] {
                    rs.getBoolean("first_half"), rs.getBoolean("half_time"),
                    rs.getBoolean("second_half"), rs.getBoolean("finished") });
        });
        return out;
    }

    /**
     * 指定日（日本時間 0:00〜翌 0:00）のパラメータ。DateOffsetDecisionUtil で日本時間の境目を作る
     * （接続のタイムゾーンに左右されない。2026-11-04 変更）。
     */
    private static MapSqlParameterSource dateParams(String targetDate) {
        return new MapSqlParameterSource()
                .addValue("fromTime", DateOffsetDecisionUtil.toStartOfDayJstOffsetDateTime(targetDate))
                .addValue("toTime", DateOffsetDecisionUtil.toNextStartOfDayJstOffsetDateTime(targetDate));
    }
}
