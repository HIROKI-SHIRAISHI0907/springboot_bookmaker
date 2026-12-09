package dev.batch.bm_b095;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import dev.common.constant.MessageCdConst;
import dev.common.logger.ManageLoggerComponent;

/**
 * 不要ファイル削除サービスクラス
 *
 * <p>2026-12-09: S3 のファイル削除は S3 のライフサイクルに移したため、ここでは何も消さない。</p>
 * <ul>
 *   <li>aws-s3-delay-postpone-csv の延期ファイル（delay_postpone_YYYY-MM-DD(_N).json）: 作成から 90 日
 *       （以前はこのクラスでファイル名の日付が 3 ヶ月以上前のものを削除していた）。
 *       設定は team_master_python/tools/setup_s3_expire.sh（ルール expire-delay-postpone-90days）。</li>
 *   <li>aws-s3-no-ecs-task-time-csv の ECS 稼働時間（ecs_slots_YYYY-MM-DD.json）: 作成から 7 日
 *       （no-game-data/aws/setup_ecs_slots_expire.sh）。</li>
 * </ul>
 * <p>S3 以外のファイル削除を足すときはここに書く。</p>
 * @author shiraishitoshio
 *
 */
@Component
public class DeleteFileService {

	/** プロジェクト名 */
	private static final String PROJECT_NAME = DeleteFileService.class.getProtectionDomain()
			.getCodeSource().getLocation().getPath();

	/** クラス名 */
	private static final String CLASS_NAME = DeleteFileService.class.getName();

	/** 実行モード */
	private static final String EXEC_MODE = "DELETE_DATA";

	@Autowired
	private ManageLoggerComponent manageLoggerComponent;

	/**
	 * 不要ファイル削除処理。2026-12-09 から S3 のファイルは S3 のライフサイクルで削除するため、ログだけ出す。
	 */
	public void execute() {
		final String METHOD_NAME = "execute";
		this.manageLoggerComponent.init(EXEC_MODE, null);
		this.manageLoggerComponent.debugStartInfoLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME);

		this.manageLoggerComponent.debugInfoLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME,
				MessageCdConst.MCD00099I_LOG,
				"延期ファイル・ECS稼働時間ファイルの削除は S3 のライフサイクルで行います（このバッチでは削除しません）");

		// endLog
		this.manageLoggerComponent.debugEndInfoLog(PROJECT_NAME, CLASS_NAME, METHOD_NAME);
		this.manageLoggerComponent.clear();
	}
}
