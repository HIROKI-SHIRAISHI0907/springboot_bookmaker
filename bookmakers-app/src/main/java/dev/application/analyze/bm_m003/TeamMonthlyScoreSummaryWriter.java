package dev.application.analyze.bm_m003;

import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import dev.application.analyze.bm_m003.TeamMonthlyScoreSummaryStat.TeamYearKey;
import dev.application.analyze.common.service.AbstractSeasonResolvingWriter;
import dev.application.domain.repository.bm.TeamMonthlyScoreSummaryRepository;
import dev.common.constant.MessageCdConst;
import dev.common.exception.wrap.RootCauseWrapper;
import dev.common.logger.ManageLoggerComponent;

/**
 * team_monthly_score_summary の書き込み専用 Writer。
 *
 * <h2>何をするクラスか</h2>
 * <p>
 * {@link TeamMonthlyScoreSummaryStat} が「国・リーグ・チーム・H/A・年」単位にまとめた12か月分の得点数を、
 * 既存行があれば加算して UPDATE、なければ INSERT する。
 * </p>
 *
 * <h2>seq（主キー）と保存（2026-12-07 変更）</h2>
 * <ul>
 *   <li>seq は「国|リーグ|チーム|H/A|年」（例: アルジェリア|リーグ 1|CRベルイーズダッド|H|2026）。
 *       以前の「シーズン-枝番」（seq_counter で採番）はやめた。採番のロック待ちや、シーズンが取れずに保存できない行が無くなる。</li>
 *   <li>保存は 1 行ずつ「登録または加算」の SQL（INSERT … ON CONFLICT (seq) DO UPDATE）。
 *       以前の「SELECT してから UPDATE / INSERT」と違い、同時実行でも行が 2 件できたり加算が消えたりしない。</li>
 *   <li>1回の集計結果（全行）は 1 トランザクション。途中で失敗したら全件ロールバックされる。
 *       行はキー順に処理する（同時実行時の行ロックの順番を揃える）。</li>
 *   <li>前提: seq に一意制約があること（aws/teamMonthlyScoreSummary/team_monthly_score_summary_seq_key.sql で既存行の seq も付け替える）。</li>
 * </ul>
 *
 * <h2>懸念点</h2>
 * <ul>
 *   <li>加算なので、同じ CSV を 2 回取り込むと 2 回分加算される（以前と同じ）。</li>
 *   <li>国・リーグ・チーム名を後から変えると、別の seq の行になる（以前の「同じキーで検索」と同じ）。</li>
 * </ul>
 */
@Service
public class TeamMonthlyScoreSummaryWriter extends AbstractSeasonResolvingWriter {

	/** プロジェクト名 */
	private static final String PROJECT_NAME = TeamMonthlyScoreSummaryWriter.class.getProtectionDomain()
			.getCodeSource().getLocation().getPath();

	/** クラス名 */
	private static final String CLASS_NAME = TeamMonthlyScoreSummaryWriter.class.getName();

	/** BM_STAT_NUMBER */
	private static final String BM_NUMBER = "BM_M003";

	/** seq の区切り（2026-12-07 追加） */
	private static final String SEQ_SEPARATOR = "|";

	@Autowired
	private TeamMonthlyScoreSummaryRepository teamMonthlyScoreSummaryRepository;

	@Autowired
	private RootCauseWrapper rootCauseWrapper;

	@Autowired
	private ManageLoggerComponent manageLoggerComponent;

	/**
	 * {@inheritDoc}
	 */
	@Override
	protected String getBmNumber() {
		return BM_NUMBER;
	}

	/**
	 * 集計結果（全行）を1トランザクションで加算保存する。
	 * <p>2026-12-07 変更: 1 行ずつ「登録または加算」の SQL（{@link TeamMonthlyScoreSummaryRepository#upsertAdd}）を流す。
	 * seq は「国|リーグ|チーム|H/A|年」（{@link #seqOf}）。採番もシーズンの取得もしない。</p>
	 *
	 * @param aggregate キー → 12か月分の加算値（キー順に処理するため、TreeMap など順序付きのマップを渡すこと）
	 */
	@Transactional(propagation = Propagation.REQUIRED, rollbackFor = Exception.class)
	public void addMonthlyGoalsAll(Map<TeamYearKey, int[]> aggregate) {
		final String METHOD_NAME = "addMonthlyGoalsAll";
		if (aggregate == null || aggregate.isEmpty()) {
			return;
		}

		int insertCount = 0;
		int updateCount = 0;
		for (Map.Entry<TeamYearKey, int[]> entry : aggregate.entrySet()) {
			if (addMonthlyGoals(entry.getKey(), entry.getValue())) {
				insertCount++;
			} else {
				updateCount++;
			}
		}

		this.manageLoggerComponent.debugInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00006I_UPDATE_SUCCESS,
				BM_NUMBER + " 登録件数: " + insertCount + "件, 更新件数: " + updateCount + "件");
	}

	/**
	 * 1行分（チーム×H/A×年）の12か月分を登録または加算する（呼び出し元のトランザクション内で実行）。
	 *
	 * @param key 保存単位のキー
	 * @param deltas 12か月分の加算値（添字 0 = 1月）
	 * @return true: 登録した / false: 既存の行に加算した
	 */
	private boolean addMonthlyGoals(TeamYearKey key, int[] deltas) {
		validate(deltas);
		TeamMonthlyScoreSummaryEntity saveEntity = baseEntity(key);
		saveEntity.setSeq(seqOf(key));
		saveEntity.applyMonths(deltas);
		return this.teamMonthlyScoreSummaryRepository.upsertAdd(saveEntity);
	}

	/**
	 * seq（2026-12-07 追加）: 「国|リーグ|チーム|H/A|年」。各項目は前後の空白を除く。
	 * 同じキーなら必ず同じ値になるので、重複も採番の失敗も起きない。
	 * 既存行の付け替え（team_monthly_score_summary_seq_key.sql）も同じ作り方。
	 */
	static String seqOf(TeamYearKey key) {
		return String.join(SEQ_SEPARATOR,
				trim(key.getCountry()), trim(key.getLeague()), trim(key.getTeam()), trim(key.getHa()), trim(key.getYear()));
	}

	private static String trim(String v) {
		return v == null ? "" : v.trim();
	}

	private TeamMonthlyScoreSummaryEntity baseEntity(TeamYearKey key) {
		TeamMonthlyScoreSummaryEntity e = new TeamMonthlyScoreSummaryEntity();
		e.setCountry(key.getCountry());
		e.setLeague(key.getLeague());
		e.setTeamName(key.getTeam());
		e.setHa(key.getHa());
		e.setYear(key.getYear());
		return e;
	}

	private void validate(int[] deltas) {
		if (deltas == null || deltas.length != TeamMonthlyScoreSummaryEntity.MONTH_COUNT) {
			throw new IllegalArgumentException("deltas is invalid.");
		}
		for (int d : deltas) {
			if (d < 0) {
				throw new IllegalArgumentException("goalCount is negative.");
			}
		}
	}
}
