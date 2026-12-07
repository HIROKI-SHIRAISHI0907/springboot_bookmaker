package dev.application.domain.repository.bm;

import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Lang;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Options.FlushCachePolicy;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.scripting.xmltags.XMLLanguageDriver;

import dev.application.analyze.bm_m003.TeamMonthlyScoreSummaryEntity;

/**
 * チームの月別スコアデータを team_monthly_score_summary テーブルに登録するためのRepository
 * <p>2026-12-07: 登録は {@link #upsertAdd}（seq = 国|リーグ|チーム|H/A|年）を使う。insertTeamMonthlyScore / findByCount / update は今は使っていない。</p>
 */
@Mapper
public interface TeamMonthlyScoreSummaryRepository {

    /**
     * 登録（列名は jar/feb/..._sum_score に統一）
     * <p>2026-12-07: seq 列を追加（Writer で SeqNumberingService から採番した値。抜けていて NOT NULL 違反になっていた）</p>
     */
    @Lang(XMLLanguageDriver.class)
    @Insert("""
        <script>
        INSERT INTO team_monthly_score_summary (
          seq,
          country,
          league,
          team_name,
          ha,
          year,
          jar_sum_score,
          feb_sum_score,
          mar_sum_score,
          apr_sum_score,
          may_sum_score,
          jun_sum_score,
          jul_sum_score,
          aug_sum_score,
          sep_sum_score,
          oct_sum_score,
          nov_sum_score,
          dec_sum_score,
          register_id,
          register_time,
          update_id,
          update_time
        ) VALUES (
          #{seq},
          #{country},
          #{league},
          #{teamName},
          #{ha},
          #{year},
          #{januaryScoreSumCount},
          #{februaryScoreSumCount},
          #{marchScoreSumCount},
          #{aprilScoreSumCount},
          #{mayScoreSumCount},
          #{juneScoreSumCount},
          #{julyScoreSumCount},
          #{augustScoreSumCount},
          #{septemberScoreSumCount},
          #{octoberScoreSumCount},
          #{novemberScoreSumCount},
          #{decemberScoreSumCount},
          #{registerId}, CAST(#{registerTime} AS timestamptz), #{updateId}, CAST(#{updateTime}  AS timestamptz)
        )
        </script>
        """)
    int insertTeamMonthlyScore(TeamMonthlyScoreSummaryEntity entity);

    /**
     * 取得（エンティティのプロパティに AS で明示マッピング）
     */
    @Lang(XMLLanguageDriver.class)
    @Select("""
        <script>
        SELECT
          seq,
          country,
          league,
          team_name AS teamName,
          ha,
          year,
          jar_sum_score AS januaryScoreSumCount,
          feb_sum_score AS februaryScoreSumCount,
          mar_sum_score AS marchScoreSumCount,
          apr_sum_score AS aprilScoreSumCount,
          may_sum_score AS mayScoreSumCount,
          jun_sum_score AS juneScoreSumCount,
          jul_sum_score AS julyScoreSumCount,
          aug_sum_score AS augustScoreSumCount,
          sep_sum_score AS septemberScoreSumCount,
          oct_sum_score AS octoberScoreSumCount,
          nov_sum_score AS novemberScoreSumCount,
          dec_sum_score AS decemberScoreSumCount
        FROM team_monthly_score_summary
        WHERE
          country   = #{country}
          AND league    = #{league}
          AND team_name = #{teamName}
          AND ha        = #{ha}
          AND year      = #{year}
        </script>
        """)
    List<TeamMonthlyScoreSummaryEntity> findByCount(TeamMonthlyScoreSummaryEntity entity);

    /**
     * 更新（列名は insert と同じ jar/feb/..._sum_score を使用）
     * <p>2026-12-07: seq は文字列（「シーズン-枝番」）なので、WHERE で INTEGER に CAST しないように変更</p>
     */
    @Lang(XMLLanguageDriver.class)
    @Update("""
        <script>
        UPDATE team_monthly_score_summary
        SET
          jar_sum_score = #{januaryScoreSumCount},
          feb_sum_score = #{februaryScoreSumCount},
          mar_sum_score = #{marchScoreSumCount},
          apr_sum_score = #{aprilScoreSumCount},
          may_sum_score = #{mayScoreSumCount},
          jun_sum_score = #{juneScoreSumCount},
          jul_sum_score = #{julyScoreSumCount},
          aug_sum_score = #{augustScoreSumCount},
          sep_sum_score = #{septemberScoreSumCount},
          oct_sum_score = #{octoberScoreSumCount},
          nov_sum_score = #{novemberScoreSumCount},
          dec_sum_score = #{decemberScoreSumCount}
        WHERE seq = #{seq,jdbcType=VARCHAR}
        </script>
        """)
    int update(TeamMonthlyScoreSummaryEntity entity);

    /**
     * 登録または加算（2026-12-07 追加）。
     * <p>seq は「国|リーグ|チーム|H/A|年」（Writer で作る。同じキーなら必ず同じ値）。
     * 同じ seq の行があれば 12 か月分を加算し、無ければ登録する。1 本の SQL なので、同時実行でも
     * 行が 2 件できたり加算が消えたりしない（seq に一意制約が必要: team_monthly_score_summary_seq_key.sql）。</p>
     * <p>得点の列が文字列型でも数値型でも動くよう、加算は INTEGER にしてから行う。</p>
     *
     * @return true: 登録した / false: 既存の行に加算した
     */
    @Lang(XMLLanguageDriver.class)
    @Select("""
        <script>
        INSERT INTO team_monthly_score_summary AS t (
          seq,
          country,
          league,
          team_name,
          ha,
          year,
          jar_sum_score,
          feb_sum_score,
          mar_sum_score,
          apr_sum_score,
          may_sum_score,
          jun_sum_score,
          jul_sum_score,
          aug_sum_score,
          sep_sum_score,
          oct_sum_score,
          nov_sum_score,
          dec_sum_score,
          register_id,
          register_time,
          update_id,
          update_time
        ) VALUES (
          #{seq},
          #{country},
          #{league},
          #{teamName},
          #{ha},
          #{year},
          #{januaryScoreSumCount},
          #{februaryScoreSumCount},
          #{marchScoreSumCount},
          #{aprilScoreSumCount},
          #{mayScoreSumCount},
          #{juneScoreSumCount},
          #{julyScoreSumCount},
          #{augustScoreSumCount},
          #{septemberScoreSumCount},
          #{octoberScoreSumCount},
          #{novemberScoreSumCount},
          #{decemberScoreSumCount},
          #{registerId}, CAST(#{registerTime} AS timestamptz), #{updateId}, CAST(#{updateTime} AS timestamptz)
        )
        ON CONFLICT (seq) DO UPDATE SET
          jar_sum_score = CAST(t.jar_sum_score AS INTEGER) + CAST(EXCLUDED.jar_sum_score AS INTEGER),
          feb_sum_score = CAST(t.feb_sum_score AS INTEGER) + CAST(EXCLUDED.feb_sum_score AS INTEGER),
          mar_sum_score = CAST(t.mar_sum_score AS INTEGER) + CAST(EXCLUDED.mar_sum_score AS INTEGER),
          apr_sum_score = CAST(t.apr_sum_score AS INTEGER) + CAST(EXCLUDED.apr_sum_score AS INTEGER),
          may_sum_score = CAST(t.may_sum_score AS INTEGER) + CAST(EXCLUDED.may_sum_score AS INTEGER),
          jun_sum_score = CAST(t.jun_sum_score AS INTEGER) + CAST(EXCLUDED.jun_sum_score AS INTEGER),
          jul_sum_score = CAST(t.jul_sum_score AS INTEGER) + CAST(EXCLUDED.jul_sum_score AS INTEGER),
          aug_sum_score = CAST(t.aug_sum_score AS INTEGER) + CAST(EXCLUDED.aug_sum_score AS INTEGER),
          sep_sum_score = CAST(t.sep_sum_score AS INTEGER) + CAST(EXCLUDED.sep_sum_score AS INTEGER),
          oct_sum_score = CAST(t.oct_sum_score AS INTEGER) + CAST(EXCLUDED.oct_sum_score AS INTEGER),
          nov_sum_score = CAST(t.nov_sum_score AS INTEGER) + CAST(EXCLUDED.nov_sum_score AS INTEGER),
          dec_sum_score = CAST(t.dec_sum_score AS INTEGER) + CAST(EXCLUDED.dec_sum_score AS INTEGER),
          update_id = EXCLUDED.update_id,
          update_time = EXCLUDED.update_time
        RETURNING (xmax = 0)
        </script>
        """)
    @Options(flushCache = FlushCachePolicy.TRUE, useCache = false)
    boolean upsertAdd(TeamMonthlyScoreSummaryEntity entity);
}
