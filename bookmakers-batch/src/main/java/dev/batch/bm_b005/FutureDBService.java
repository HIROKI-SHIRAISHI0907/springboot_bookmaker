package dev.batch.bm_b005;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import dev.batch.repository.master.FutureMasterRepository;
import dev.common.constant.MessageCdConst;
import dev.common.entity.FutureEntity;
import dev.common.logger.ManageLoggerComponent;

/**
 * BM_B005未来データDB管理部品
 *
 * <p>2026-10 追加: 延期の試合の日程変更</p>
 * <ul>
 *   <li>取り込む予定が delay_postpone で延期になっている試合で、日時が変わっていれば、
 *       新しく登録せずに future_master の同じ予定の future_time を上書きする（{@link PostponedRescheduleService}）。
 *       上書きした試合は呼び出し側（FutureStat）でまとめて delay_postpone から削除する。</li>
 *   <li>日程変更の判定は重複チェックより先に行う（同じ mid の予定が既にあっても、日時が変わっていれば上書きする）。</li>
 * </ul>
 * @author shiraishitoshio
 *
 */
@Component
public class FutureDBService {

	/** プロジェクト名 */
	private static final String PROJECT_NAME = FutureDBService.class.getProtectionDomain()
			.getCodeSource().getLocation().getPath();

	/** クラス名 */
	private static final String CLASS_NAME = FutureDBService.class.getName();

	/** game_link のクエリパラメータ mid= の値を抽出する正規表現 */
	private static final Pattern MID_PATTERN = Pattern.compile("[?&]mid=([^&\\s]+)");

	/** FutureRepositoryレポジトリクラス */
	@Autowired
	private FutureMasterRepository futureRepository;

	/** 延期の試合の日程変更 */
	@Autowired
	private PostponedRescheduleService postponedRescheduleService;

	/** シーズン期間外の判定（2026-11-21 追加） */
	@Autowired
	private SeasonRangeChecker seasonRangeChecker;

	/** リーグ名の別名をそろえる（2026-12-04 追加。例: 「セリエ A ベターノ」→「セリエ A」） */
	@Autowired
	private dev.db.common.support.LeagueNameAliasResolver leagueNameAliasResolver;

	/** ログ管理クラス */
	@Autowired
	private ManageLoggerComponent manageLoggerComponent;

	/**
	 * チェックメソッド（日程変更なし。互換用）
	 * @param chkEntities
	 * @param fillChar
	 */
	public List<FutureEntity> selectInBatch(List<FutureEntity> chkEntities, String fillChar) {
		return selectInBatch(chkEntities, fillChar, null, null);
	}

	/**
	 * チェックメソッド
	 * <p>
	 * 判定の順番:
	 * 0. 延期中の試合で日時が変わっていれば future_master を上書きし、登録しない（rescheduled に積む）
	 * 0-2. シーズン期間外（{@link SeasonRangeChecker}）は登録しない（2026-11-21。2026-12-09 から既定では判定しない＝期間外も登録する）
	 * 1. game_link に含まれる mid= の値が一致するデータが既に存在する場合は登録しない（最優先）
	 * 2. mid が取得できない場合のみ、従来通り home_team_name/away_team_name の一致で判定する（優先度を下げる）
	 * あわせて、同一バッチ内に同じ mid が複数含まれる場合（同じ試合の重複スクレイピング）も
	 * 2件目以降を除去する。
	 * </p>
	 * @param chkEntities 取り込む予定
	 * @param fillChar ログ用
	 * @param postponed 延期中の試合（{@link PostponedRescheduleService#loadPostponed()}。null なら日程変更しない）
	 * @param rescheduled 日程を変えた試合を積むリスト（null 可）
	 */
	public List<FutureEntity> selectInBatch(List<FutureEntity> chkEntities, String fillChar,
			List<PostponedRescheduleService.PostponedEntry> postponed,
			List<PostponedRescheduleService.Rescheduled> rescheduled) {
		return selectInBatch(chkEntities, fillChar, postponed, rescheduled, null);
	}

	/**
	 * チェックメソッド（2026-12-08: 途中で止まった試合の続きの登録を追加）
	 * <p>同じ mid の予定が既にあっても、その試合が途中で止まった（delay_postpone の最新の状態が 中断・中止）試合で、
	 * 取り込む予定が別の日（今より後で、同じ mid の予定の前後 12 時間に無い）なら、続きの試合として新しく登録する。
	 * 途中までの日の予定（とそのデータ）はそのまま残る。</p>
	 *
	 * @param interruptedMids 途中で止まった試合の mid（{@link PostponedRescheduleService#loadInterruptedMids()}。null なら見ない）
	 */
	public List<FutureEntity> selectInBatch(List<FutureEntity> chkEntities, String fillChar,
			List<PostponedRescheduleService.PostponedEntry> postponed,
			List<PostponedRescheduleService.Rescheduled> rescheduled,
			Set<String> interruptedMids) {
		final String METHOD_NAME = "selectInBatch";
		List<FutureEntity> entities = new ArrayList<>();
		Set<String> seenMidsInBatch = new HashSet<>();
		SeasonRangeChecker.Checker season = this.seasonRangeChecker.newChecker();
		int outOfSeason = 0;

		for (FutureEntity entity : chkEntities) {
			// 2026-12-04: リーグ名の別名をそろえてから判定・登録する
			entity.setGameTeamCategory(this.leagueNameAliasResolver.apply(entity.getGameTeamCategory()));
			String mid = extractMid(entity.getGameLink());

			if (mid != null && !mid.isBlank()) {
				// 同一バッチ内での重複（同じ試合が複数回含まれているケース）
				if (!seenMidsInBatch.add(mid)) {
					continue;
				}
			}

			// 延期の試合の日程変更（上書きしたら登録しない）
			if (postponed != null && !postponed.isEmpty()) {
				try {
					PostponedRescheduleService.Rescheduled r = this.postponedRescheduleService.tryReschedule(entity, postponed);
					if (r != null) {
						if (rescheduled != null) {
							rescheduled.add(r);
						}
						continue;
					}
				} catch (RuntimeException e) {
					// 日程変更に失敗しても通常の登録は続ける
					this.manageLoggerComponent.debugErrorLog(
							PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e,
							"延期の試合の日程変更に失敗（通常の判定を続ける）: " + fillChar + " ("
									+ entity.getHomeTeamName() + " vs " + entity.getAwayTeamName() + ")");
				}
			}

			// シーズン期間外（国・リーグのシーズンの開始日〜終了日の外）は登録しない（2026-11-21）。
			// 2026-12-09: 既定では判定しない（outOfSeason は常に null）。プレーオフなども登録して取得し、表示は管理画面で絞る
			// CSV は登録後に他の行とまとめて削除される
			String outSeason = season.outOfSeason(entity);
			if (outSeason != null) {
				outOfSeason++;
				this.manageLoggerComponent.debugInfoLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
						"シーズン期間外のため登録しません: " + fillChar + " (" + outSeason + " / "
								+ entity.getGameTeamCategory() + " / " + entity.getFutureTime() + " / "
								+ entity.getHomeTeamName() + " vs " + entity.getAwayTeamName() + ")");
				continue;
			}

			if (mid != null && !mid.isBlank()) {
				// DB上に同じmidの試合が既に存在するかどうか（最優先の重複判定）
				if (futureRepository.findCountByMid(mid) > 0) {
					// 2026-12-08: 途中で止まった試合の続き（別の日）は新しく登録する
					if (!isResumedLater(mid, entity, interruptedMids, fillChar)) {
						continue;
					}
				}
			} else {
				// mid が取得できない場合のみ、従来通りチーム名の重複で判定
				if (futureRepository.findDataCount(entity) > 0) {
					continue;
				}
			}

			entities.add(entity);
		}
		if (outOfSeason > 0) {
			this.manageLoggerComponent.debugInfoLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
					"シーズン期間外のため登録しなかった試合: " + outOfSeason + "件 " + fillChar);
		}
		return entities;
	}

	/**
	 * 同じ mid の予定が既にあるとき、取り込む予定を「別の日の続き」として扱うか（2026-12-08 追加・同日修正）。
	 * <p>取り込む予定の日時が今より後で、同じ mid の予定がその前後 12 時間に無いことが前提（{@code isNewScheduleForMid}）。そのうえで:</p>
	 * <ol>
	 *   <li>途中で止まった試合（delay_postpone の最新が 中断・中止）、または同じ mid の過去の予定が始まっている（start_flg = '1'）
	 *       → 続きの試合として<b>新しく登録</b>する（true）。途中までの日の予定とデータは残す。
	 *       delay_postpone に中断が残っていない場合（例: 2026-12-06 山口 vs 熊本。delay_postpone を書けていなかった）も拾える。</li>
	 *   <li>同じ mid の過去の予定がまだ始まっていない（start_flg = '0'。延期）→ その予定の日時を書き換え、登録はしない（false）。</li>
	 *   <li>それ以外 → 今まで通り重複として登録しない（false）。</li>
	 * </ol>
	 * <p>Flashscore の試合ページ（mid）は試合ごとに別なので、終わった試合の mid が別の日の予定として出直すことは無い。</p>
	 */
	private boolean isResumedLater(String mid, FutureEntity entity, Set<String> interruptedMids, String fillChar) {
		final String METHOD_NAME = "isResumedLater";
		try {
			Integer r = futureRepository.isNewScheduleForMid(mid, entity.getFutureTime());
			if (r == null || r != 1) {
				return false;
			}
			boolean interrupted = interruptedMids != null && interruptedMids.contains(mid);
			if (interrupted || futureRepository.countStartedPastByMid(mid) > 0) {
				this.manageLoggerComponent.debugInfoLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
						"途中で止まった試合の続き（別の日）として登録します: " + fillChar + " (mid=" + mid + " / "
								+ entity.getFutureTime() + " / " + entity.getHomeTeamName() + " vs " + entity.getAwayTeamName()
								+ (interrupted ? " / delay_postpone: 中断・中止" : " / 過去の予定が開始済み") + ")");
				return true;
			}
			Long seq = futureRepository.findUnstartedPastSeqByMid(mid);
			if (seq != null) {
				int n = futureRepository.updateFutureTimeBySeq(seq, entity.getFutureTime());
				this.manageLoggerComponent.debugInfoLog(
						PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099I_LOG,
						"始まっていない過去の予定の日時を書き換えました（延期の日程変更）: " + fillChar + " (seq=" + seq + " / mid=" + mid
								+ " → " + entity.getFutureTime() + " / " + entity.getHomeTeamName() + " vs " + entity.getAwayTeamName()
								+ " / 更新 " + n + "件)");
			}
			return false;
		} catch (RuntimeException e) {
			this.manageLoggerComponent.debugErrorLog(
					PROJECT_NAME, CLASS_NAME, METHOD_NAME, MessageCdConst.MCD00099E_UNEXPECTED_EXCEPTION, e,
					"続きの試合の判定に失敗（登録しない）: mid=" + mid);
			return false;
		}
	}

	/**
	 * game_link のクエリパラメータ mid= の値を抽出する。
	 * 例: https://www.flashscore.co.jp/match/soccer/xxx/yyy/?mid=hffbi8em -> "hffbi8em"
	 * @param gameLink
	 * @return mid の値。抽出できない場合は null。
	 */
	private String extractMid(String gameLink) {
		if (gameLink == null || gameLink.isBlank()) {
			return null;
		}
		Matcher matcher = MID_PATTERN.matcher(gameLink);
		if (matcher.find()) {
			return matcher.group(1);
		}
		return null;
	}

	/**
	 * 登録メソッド
	 * @param insertEntities
	 */
	@Transactional(transactionManager = "masterTxManager", rollbackFor = Exception.class)
	public void insertInBatchOrThrow(List<FutureEntity> insertEntities) throws Exception {
		final String METHOD_NAME = "insertInBatchOrThrow";

		final int BATCH_SIZE = 10;
		for (int i = 0; i < insertEntities.size(); i += BATCH_SIZE) {
			int end = Math.min(i + BATCH_SIZE, insertEntities.size());
			List<FutureEntity> batch = insertEntities.subList(i, end);

			for (FutureEntity entity : batch) {
				try {
					int result = futureRepository.insert(entity);
					if (result != 1) {
						throw new Exception("master insert failed. result=" + result);
					}
					String messageCd = MessageCdConst.MCD00005I_INSERT_SUCCESS;
					this.manageLoggerComponent.debugInfoLog(
							PROJECT_NAME, CLASS_NAME, METHOD_NAME, messageCd,
							"登録件数: " + result + "件 (" + entity.getHomeTeamName() + " vs "
							+ entity.getAwayTeamName() + ")");
				} catch (DuplicateKeyException e) {
					// 重複は成功扱い（現状踏襲）
					manageLoggerComponent.debugWarnLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME,
							MessageCdConst.MCD00002W_DUPLICATION_WARNING,
							"(" + entity.getHomeTeamName() + " vs "
									+ entity.getAwayTeamName() + ")");
				}
			}
		}
	}
}
