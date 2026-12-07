package dev.batch.bm_b008;

import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import dev.batch.b008repository.bm.PostponedDataPurgeRepository;
import dev.batch.b008repository.master.FuturePostponeRepository;
import dev.common.constant.MessageCdConst;
import dev.common.logger.ManageLoggerComponent;

/**
 * 途中で止まった試合（雨天中止・中断など）の日程が出直したら、途中までのデータを退避して削除する（2026-12-06 追加）。
 *
 * <h2>対象</h2>
 * <ol>
 *   <li>static_data で、最新の記録が {@value #LOOKBACK_DAYS} 日以内・{@value #STOPPED_HOURS} 時間より前で止まっていて、
 *       終了済の行が無い試合（{@link PostponedDataPurgeRepository#findInterruptedMatches}）。</li>
 *   <li>そのうち、まだ始まっていない「出直しの予定」が future_master にある試合
 *       （同じ mid、または同じカード・同じ「国: リーグ - ラウンド N」。{@link FuturePostponeRepository#countRescheduled}）。</li>
 * </ol>
 * <p>出直しの予定がまだ出ていない試合は消さない（途中までのデータとして残し、画面では「途中終了」と表示する）。
 * 新しい試合は始まっていない（start_flg = 0・開始日時が未来）ので、新しい試合のデータを消すことはない。</p>
 *
 * <h2>削除</h2>
 * <p>{@link PostponedDataPurger#purgeWithReason}（static_data_postponed / real_data_process_postponed に退避してから削除。
 * 1試合1トランザクション。終了済の行があれば消さない）。失敗してもログだけ出して続ける（次の実行でもう一度試みる）。</p>
 *
 * <h2>いつ動くか</h2>
 * <ul>
 *   <li>B005（未来データの登録の後）: 日程が出直した直後に消す。</li>
 *   <li>B012（毎日 0:10）: CSV アップロードなど B005 以外で予定が入った場合も、翌日には消す。</li>
 * </ul>
 * @author shiraishitoshio
 */
@Component
// 2026-12-07: 今はどこからも呼んでいない（中断した試合は止まった時間から再開されるため、途中までのデータを消さない）
public class InterruptedMatchPurgeService {

	/** プロジェクト名 */
	private static final String PROJECT_NAME = InterruptedMatchPurgeService.class.getProtectionDomain()
			.getCodeSource().getLocation().getPath();

	/** クラス名 */
	private static final String CLASS_NAME = InterruptedMatchPurgeService.class.getName();

	/** 何日前に止まった試合まで見るか（B005 の日程変更の上限 60 日に合わせる） */
	static final int LOOKBACK_DAYS = 60;

	/** 最新の記録からこれだけ経っていたら「止まった」とみなす（試合中の中断と区別する） */
	static final int STOPPED_HOURS = 3;

	/** 退避理由 */
	static final String REASON = "途中終了→日程変更";

	@Autowired
	private PostponedDataPurgeRepository purgeRepository;

	@Autowired
	private FuturePostponeRepository futurePostponeRepository;

	@Autowired
	private PostponedDataPurger postponedDataPurger;

	@Autowired
	private ManageLoggerComponent manageLoggerComponent;

	/**
	 * 実行する（例外は投げない）。
	 * @param caller 呼び出し元（ログ用。"B005" など）
	 * @return 削除した試合の数
	 */
	public int run(String caller) {
		final String METHOD_NAME = "run";
		List<Map<String, Object>> stopped;
		try {
			stopped = this.purgeRepository.findInterruptedMatches(LOOKBACK_DAYS, STOPPED_HOURS);
		} catch (RuntimeException e) {
			this.manageLoggerComponent.debugErrorLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME,
					MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e, caller + ": 途中で止まった試合の検索に失敗（処理は続行）");
			return 0;
		}
		int rescheduled = 0;
		int purged = 0;
		for (Map<String, Object> m : stopped) {
			String mid = str(m.get("matchId"));
			String home = str(m.get("homeTeamName"));
			String away = str(m.get("awayTeamName"));
			String category = str(m.get("dataCategory"));
			String first = str(m.get("firstRecordTime"));
			String last = str(m.get("lastRecordTime"));
			try {
				if (this.futurePostponeRepository.countRescheduled(mid, home, away, category, last) == 0) {
					continue;
				}
				rescheduled++;
				// 対象の行: match_id = mid で最初の記録の前後1日、または同じカードで最初の記録の1時間前〜6時間後
				int n = this.postponedDataPurger.purgeWithReason(mid, home, away, first, REASON);
				if (n > 0) {
					purged++;
					log(METHOD_NAME, caller + ": 日程が出直したため途中までのデータを削除しました: " + home + " vs " + away
							+ " (mid=" + mid + ", " + category + ", 記録 " + first + "〜" + last + ", " + n + "件)");
				}
			} catch (RuntimeException e) {
				this.manageLoggerComponent.debugErrorLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME,
						MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e,
						caller + ": 途中までのデータの削除に失敗（処理は続行）: mid=" + mid);
			}
		}
		log(METHOD_NAME, caller + ": 途中で止まった試合=" + stopped.size() + " / 日程が出直した=" + rescheduled
				+ " / 削除した=" + purged);
		return purged;
	}

	private static String str(Object o) {
		if (o == null) {
			return null;
		}
		String s = String.valueOf(o).trim();
		return s.isEmpty() ? null : s;
	}

	private void log(String methodName, String message) {
		this.manageLoggerComponent.debugInfoLog(
				PROJECT_NAME, CLASS_NAME, methodName, MessageCdConst.MCD00099I_LOG, message);
	}
}
