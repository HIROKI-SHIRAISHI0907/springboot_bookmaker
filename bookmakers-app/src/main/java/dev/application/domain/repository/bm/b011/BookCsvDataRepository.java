package dev.application.domain.repository.bm.b011;

// 2026-11-20 bookmakers-batch（dev.batch.repository.bm.BookCsvDataRepository）から移動（B011 を統計用の bookmakers-app で動かすため）
import java.util.List;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import dev.application.analyze.bm_b011.CsvPreviewRow;
import dev.application.analyze.bm_b011.SeqWithKey;
import dev.common.entity.DataEntity;

/**
 * CSV出力用のデータ取得リポジトリ.
 *
 * 改善版:
 * - 対象グループは home_team_name + away_team_name + match_id 単位で取得
 * - 代表値として data_category / seq_key を返す
 * - seq一覧取得時は home/away/match_id で厳密にスコープする
 */
@Mapper
public interface BookCsvDataRepository {

    /**
     * CSV対象グループ件数取得.
     *
     * 粒度:
     * - home_team_name + away_team_name + match_id
     */
    @Select("""
            SELECT COUNT(*)
            FROM (
              SELECT
                d.home_team_name,
                d.away_team_name,
                d.match_id
              FROM static_data d
              WHERE
                d.match_id IS NOT NULL
                AND BTRIM(d.match_id) <> ''
                AND EXISTS (
                  SELECT 1
                  FROM static_data x
                  WHERE x.home_team_name = d.home_team_name
                    AND x.away_team_name = d.away_team_name
                    AND x.match_id = d.match_id
                    AND x.times IN ('ハーフタイム', '第一ハーフ')
                )
                AND EXISTS (
                  SELECT 1
                  FROM static_data y
                  WHERE y.home_team_name = d.home_team_name
                    AND y.away_team_name = d.away_team_name
                    AND y.match_id = d.match_id
                    AND (
                      y.times IN ('終了済', '第二ハーフ')
                      OR REPLACE(BTRIM(y.times), ' ', '') LIKE '%ペナルティ%'
                    )
                )
              GROUP BY d.home_team_name, d.away_team_name, d.match_id
            ) t
            """)
    int countGroupTargets();

    /**
     * CSV対象グループ一覧をページング取得.
     *
     * 粒度:
     * - home_team_name + away_team_name + match_id
     *
     * 代表値:
     * - seqKey      : ラウンド付き data_category を持つ行のseq_keyを優先
     * - dataCategory: ラウンド付き data_category を優先
     */
    @Select("""
            SELECT
              t.dataCategory,
              t.homeTeamName,
              t.awayTeamName,
              t.matchId,
              t.seqKey
            FROM (
              SELECT
                d.home_team_name AS homeTeamName,
                d.away_team_name AS awayTeamName,
                d.match_id AS matchId,
                COALESCE(
                  MAX(CASE WHEN d.data_category LIKE '%ラウンド%' THEN d.data_category END),
                  MAX(d.data_category),
                  ''
                ) AS dataCategory,
                COALESCE(
                  MIN(CASE WHEN d.data_category LIKE '%ラウンド%' THEN d.seq_key END),
                  MIN(d.seq_key)
                ) AS seqKey
              FROM static_data d
              WHERE
                d.match_id IS NOT NULL
                AND BTRIM(d.match_id) <> ''
                AND EXISTS (
                  SELECT 1
                  FROM static_data x
                  WHERE x.home_team_name = d.home_team_name
                    AND x.away_team_name = d.away_team_name
                    AND x.match_id = d.match_id
                    AND x.times IN ('ハーフタイム', '第一ハーフ')
                )
                AND EXISTS (
                  SELECT 1
                  FROM static_data y
                  WHERE y.home_team_name = d.home_team_name
                    AND y.away_team_name = d.away_team_name
                    AND y.match_id = d.match_id
                    AND (
                      y.times IN ('終了済', '第二ハーフ')
                      OR REPLACE(BTRIM(y.times), ' ', '') LIKE '%ペナルティ%'
                    )
                )
              GROUP BY d.home_team_name, d.away_team_name, d.match_id
            ) t
            ORDER BY t.homeTeamName, t.awayTeamName, t.matchId, t.seqKey
            LIMIT #{limit} OFFSET #{offset}
            """)
    List<SeqWithKey> findGroupTargetsPage(@Param("limit") int limit,
                                          @Param("offset") int offset);

    /**
     * 対象グループ（home/away/matchId）に属する seq_key 一覧を取得.
     */
    @Select("""
            <script>
            SELECT DISTINCT
              seq_key
            FROM static_data
            WHERE home_team_name = #{homeTeamName}
              AND away_team_name = #{awayTeamName}
              AND match_id = #{matchId}
            ORDER BY seq_key ASC
            </script>
            """)
    List<String> findSeqListByGroup(@Param("homeTeamName") String homeTeamName,
                                     @Param("awayTeamName") String awayTeamName,
                                     @Param("matchId") String matchId,
                                     @Param("dataCategory") String dataCategory);

    /**
     * seq_key 指定で詳細データ取得.
     */
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
            <script>
            SELECT
              seq_key                           AS seqKey,
              condition_result_data_seq_id      AS conditionResultDataSeqId,
              data_category                     AS dataCategory,
              times                             AS times,
              home_rank                         AS homeRank,
              home_team_name                    AS homeTeamName,
              home_score                        AS homeScore,
              away_rank                         AS awayRank,
              away_team_name                    AS awayTeamName,
              away_score                        AS awayScore,
              home_exp                          AS homeExp,
              away_exp                          AS awayExp,
              home_in_goal_exp                  AS homeInGoalExp,
              away_in_goal_exp                  AS awayInGoalExp,
              home_donation                     AS homeDonation,
              away_donation                     AS awayDonation,
              home_shoot_all                    AS homeShootAll,
              away_shoot_all                    AS awayShootAll,
              home_shoot_in                     AS homeShootIn,
              away_shoot_in                     AS awayShootIn,
              home_shoot_out                    AS homeShootOut,
              away_shoot_out                    AS awayShootOut,
              home_block_shoot                  AS homeBlockShoot,
              away_block_shoot                  AS awayBlockShoot,
              home_big_chance                   AS homeBigChance,
              away_big_chance                   AS awayBigChance,
              home_corner                       AS homeCorner,
              away_corner                       AS awayCorner,
              home_box_shoot_in                 AS homeBoxShootIn,
              away_box_shoot_in                 AS awayBoxShootIn,
              home_box_shoot_out                AS homeBoxShootOut,
              away_box_shoot_out                AS awayBoxShootOut,
              home_goal_post                    AS homeGoalPost,
              away_goal_post                    AS awayGoalPost,
              home_goal_head                    AS homeGoalHead,
              away_goal_head                    AS awayGoalHead,
              home_keeper_save                  AS homeKeeperSave,
              away_keeper_save                  AS awayKeeperSave,
              home_free_kick                    AS homeFreeKick,
              away_free_kick                    AS awayFreeKick,
              home_offside                      AS homeOffside,
              away_offside                      AS awayOffside,
              home_foul                         AS homeFoul,
              away_foul                         AS awayFoul,
              home_yellow_card                  AS homeYellowCard,
              away_yellow_card                  AS awayYellowCard,
              home_red_card                     AS homeRedCard,
              away_red_card                     AS awayRedCard,
              home_slow_in                      AS homeSlowIn,
              away_slow_in                      AS awaySlowIn,
              home_box_touch                    AS homeBoxTouch,
              away_box_touch                    AS awayBoxTouch,
              home_pass_count                   AS homePassCount,
              away_pass_count                   AS awayPassCount,
              home_long_pass_count              AS homeLongPassCount,
              away_long_pass_count              AS awayLongPassCount,
              home_final_third_pass_count       AS homeFinalThirdPassCount,
              away_final_third_pass_count       AS awayFinalThirdPassCount,
              home_cross_count                  AS homeCrossCount,
              away_cross_count                  AS awayCrossCount,
              home_tackle_count                 AS homeTackleCount,
              away_tackle_count                 AS awayTackleCount,
              home_clear_count                  AS homeClearCount,
              away_clear_count                  AS awayClearCount,
              home_duel_count                   AS homeDuelCount,
              away_duel_count                   AS awayDuelCount,
              home_intercept_count              AS homeInterceptCount,
              away_intercept_count              AS awayInterceptCount,
              record_time                       AS recordTime,
              weather                           AS weather,
              temparature                       AS temparature,
              humid                             AS humid,
              judge_member                      AS judgeMember,
              home_manager                      AS homeManager,
              away_manager                      AS awayManager,
              home_formation                    AS homeFormation,
              away_formation                    AS awayFormation,
              studium                           AS studium,
              capacity                          AS capacity,
              audience                          AS audience,
              location                          AS location,
              home_max_getting_scorer           AS homeMaxGettingScorer,
              away_max_getting_scorer           AS awayMaxGettingScorer,
              home_max_getting_scorer_game_situation AS homeMaxGettingScorerGameSituation,
              away_max_getting_scorer_game_situation AS awayMaxGettingScorerGameSituation,
              home_team_home_score              AS homeTeamHomeScore,
              home_team_home_lost               AS homeTeamHomeLost,
              away_team_home_score              AS awayTeamHomeScore,
              away_team_home_lost               AS awayTeamHomeLost,
              home_team_away_score              AS homeTeamAwayScore,
              home_team_away_lost               AS homeTeamAwayLost,
              away_team_away_score              AS awayTeamAwayScore,
              away_team_away_lost               AS awayTeamAwayLost,
              notice_flg                        AS noticeFlg,
              game_link                         AS gameLink,
              goal_time                         AS goalTime,
              goal_team_member                  AS goalTeamMember,
              judge                             AS judge,
              home_team_style                   AS homeTeamStyle,
              away_team_style                   AS awayTeamStyle,
              probablity                        AS probablity,
              prediction_score_time             AS predictionScoreTime,
              game_id                           AS gameId,
              match_id                          AS matchId,
              time_sort_seconds                 AS timeSortSeconds,
              add_manual_flg                    AS addManualFlg
            FROM static_data
            <where>
              <choose>
                <when test="seqList != null and seqList.size() > 0">
                  seq_key IN
                  <foreach collection="seqList" item="item" open="(" separator="," close=")">
                    #{item}
                  </foreach>
                </when>
                <otherwise>
                  1 = 0
                </otherwise>
              </choose>
            </where>
            ORDER BY seq_key ASC, record_time ASC
            </script>
            """)
    List<DataEntity> findByData(@Param("seqList") List<String> seqList);

    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    @Select("""
            <script>
            SELECT
              seq_key        AS seqKey,
              data_category  AS dataCategory,
              home_team_name AS homeTeamName,
              away_team_name AS awayTeamName,
              record_time    AS recordTime,
              home_score     AS homeScore,
              away_score     AS awayScore,
              match_id       AS matchId
            FROM static_data
            <where>
              <choose>
                <when test="seqList != null and seqList.size() > 0">
                  seq_key IN
                  <foreach collection="seqList" item="item" open="(" separator="," close=")">
                    #{item}
                  </foreach>
                </when>
                <otherwise>
                  1 = 0
                </otherwise>
              </choose>
            </where>
            ORDER BY seq_key ASC, record_time ASC
            </script>
            """)
    List<CsvPreviewRow> findPreviewByData(@Param("seqList") List<String> seqList);

    /**
     * 試合日（static_data の最初の記録日 yyyy-MM-dd）を match_id で取得（2026-11-23 追加）。
     */
    @Select("""
            SELECT LEFT(CAST(MIN(record_time) AS TEXT), 10)
            FROM static_data
            WHERE match_id = #{matchId}
            """)
    String findMatchDateByMatchId(@Param("matchId") String matchId);

    /**
     * 試合日（static_data の最初の記録日 yyyy-MM-dd）をカテゴリ・チームで取得（2026-11-23 追加）。
     * カテゴリは空白の有無を無視して比較する。
     */
    @Select("""
            SELECT LEFT(CAST(MIN(record_time) AS TEXT), 10)
            FROM static_data
            WHERE home_team_name = #{homeTeamName}
              AND away_team_name = #{awayTeamName}
              AND REPLACE(data_category, ' ', '') = REPLACE(#{dataCategory}, ' ', '')
            """)
    String findMatchDateByTeams(@Param("dataCategory") String dataCategory,
                                @Param("homeTeamName") String homeTeamName,
                                @Param("awayTeamName") String awayTeamName);

	/**
	 * 同じ試合（match_id）で、ラウンド付きのカテゴリが 1 種類だけあり、ラウンド無しの行もある試合（2026-12-08 追加）。
	 * <p>例: 「コロンビア: プリメーラ A」が 40 行、「コロンビア: プリメーラ A - ラウンド 16」が 1 行。
	 * ラウンド無しの行のカテゴリが、ラウンド付きの「国: リーグ（ - サブリーグ）」と同じ（または空）のときだけ対象。
	 * ラウンド付きが 2 種類以上ある試合は、どれが正しいか分からないので対象にしない。</p>
	 *
	 * @return [{ matchId, category（ラウンド付き。NFKC・前後空白除く） }]
	 */
	@Select("""
			WITH c AS (
			  SELECT BTRIM(match_id) AS mid, BTRIM(normalize(COALESCE(data_category, ''), NFKC)) AS cat
			  FROM static_data
			  WHERE NULLIF(BTRIM(match_id), '') IS NOT NULL
			  GROUP BY 1, 2
			), r AS (
			  SELECT mid, MIN(cat) AS cat, regexp_replace(MIN(cat), '\\s*-\\s*ラウンド\\s*[0-9]+$', '') AS prefix
			  FROM c
			  WHERE cat ~ '^[^:]+:\\s*.+\\s-\\s*ラウンド\\s*[0-9]+$'
			  GROUP BY mid
			  HAVING COUNT(*) = 1
			)
			SELECT r.mid AS "matchId", r.cat AS "category"
			FROM r
			WHERE EXISTS (SELECT 1 FROM c
			              WHERE c.mid = r.mid AND c.cat !~ 'ラウンド\\s*[0-9]+'
			                AND (c.cat = '' OR c.cat = r.prefix OR r.prefix LIKE c.cat || ' - %'))
			ORDER BY r.mid
			""")
	@Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
	List<java.util.Map<String, Object>> findMatchesToUnifyRound();

	/**
	 * その試合のラウンド無しの行を、ラウンド付きのカテゴリにそろえる（{@link #findMatchesToUnifyRound} の結果で呼ぶ。2026-12-08 追加）。
	 *
	 * @return 更新した行数
	 */
	@Update("""
			UPDATE static_data
			SET data_category = #{category}, update_time = CURRENT_TIMESTAMP
			WHERE BTRIM(match_id) = #{matchId}
			  AND BTRIM(normalize(COALESCE(data_category, ''), NFKC)) !~ 'ラウンド\\s*[0-9]+'
			  AND (BTRIM(normalize(COALESCE(data_category, ''), NFKC)) = ''
			       OR BTRIM(normalize(COALESCE(data_category, ''), NFKC)) = regexp_replace(#{category}, '\\s*-\\s*ラウンド\\s*[0-9]+$', '')
			       OR regexp_replace(#{category}, '\\s*-\\s*ラウンド\\s*[0-9]+$', '') LIKE BTRIM(normalize(COALESCE(data_category, ''), NFKC)) || ' - %')
			""")
	int unifyRoundCategory(@Param("matchId") String matchId, @Param("category") String category);
}
