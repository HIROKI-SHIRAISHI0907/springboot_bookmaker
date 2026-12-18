package dev.db.common.batchjob;

// 2026-12-18 bookmakers-db（db-common）に移動。以前は bookmakers-batch と bookmakers-app に同じものがあった

/**
 * ジョブ実行管理IF
 * @author shiraishitoshio
 *
 */
public interface JobExecControlIF {

	/**
	 * ジョブ実行開始
	 * @return
	 */
	public boolean jobStart(String jobId, String batchCd);

	/**
	 * ジョブ実行中
	 * @return
	 */
	public boolean jobRunning(String jobId);

	/**
	 * ジョブ実行終了
	 * @return
	 */
	public boolean jobEnd(String jobId);

	/**
	 * ジョブ異常終了
	 * @return
	 */
	public boolean jobException(String jobId);

	/**
	 * ジョブ継続
	 * @return
	 */
	public boolean jobHeartbeat(String jobId);

}
