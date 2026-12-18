package dev.batch.bm_b014;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import dev.db.common.batchjob.AbstractJobBatchTemplate;
import dev.common.entity.TeamLocationEntity;
import dev.common.getinfo.GetGeograficInfo;

/**
 * スタジアムマスタ設定処理実行クラス。
 * <p>
 * dataテーブルに保存されているstadium情報を元にマスタに保存する<br>
 * team_location_masterのscrape用に格納したJSONに利用される
 * </p>
 *
 * <p><b>実行方式</b></p>
 * <ul>
 *   <li>開始/終了ログを必ず出力する</li>
 *   <li>例外は内部で捕捉し、debugErrorLog に例外を付与して出力する</li>
 *   <li>戻り値で成功/失敗を返却する</li>
 * </ul>
 *
 * @author shiraishitoshio
 */
@Service("B014")
public class TeamLocationBatch extends AbstractJobBatchTemplate {

	/** プロジェクト名 */
	private static final String PROJECT_NAME = TeamLocationBatch.class.getProtectionDomain()
			.getCodeSource().getLocation().getPath();

	/** クラス名 */
	private static final String CLASS_NAME = TeamLocationBatch.class.getName();

	/** エラーコード（運用ルールに合わせて変更） */
	private static final String ERROR_CODE = "BM_B014_ERROR";

	/** バッチコード */
	private static final String BATCH_CODE = "B014";

	/** オーバーライド */
	@Override
	protected String batchCode() {
		return BATCH_CODE;
	}

	@Override
	protected String errorCode() {
		return ERROR_CODE;
	}

	@Override
	protected String projectName() {
		return PROJECT_NAME;
	}

	@Override
	protected String className() {
		return CLASS_NAME;
	}

	/** 地理情報取得管理クラス */
	@Autowired
	private GetGeograficInfo geograficInfo;

	/** TeamLocationStatクラス */
	@Autowired
	private TeamLocationStat teamLocationStat;

	/**
	 * {@inheritDoc}
	 */
	@Override
	protected void doExecute(JobContext ctx) throws Exception {
	    boolean readyFlg = ctx.readyFlg();

	    if (readyFlg) {
	        // 事前準備フェーズ：dataテーブルから直接登録するのでS3のCSVは不要
	        this.teamLocationStat.teamLocationStat(java.util.Collections.emptyList(), true);
	        endLog();
	        return;
	    }

	    // ここに来るのは「Google Geografic APIの結果CSVを取り込む」フェーズのみ
	    List<TeamLocationEntity> listMap = this.geograficInfo.getData();
	    if (listMap == null || listMap.isEmpty()) {
	        endLog();
	        return;
	    }

	    this.teamLocationStat.teamLocationStat(listMap, false);
	    endLog();
	}

	/**
	 * 終了ログ
	 */
	private void endLog() {
		final String METHOD_NAME = "endLog";
		this.manageLoggerComponent.debugEndInfoLog(
				PROJECT_NAME, CLASS_NAME, METHOD_NAME);
	}
}
