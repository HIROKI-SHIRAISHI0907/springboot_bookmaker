package dev.db.common.batchjob;

// 2026-12-18 bookmakers-db（db-common）に移動。以前は複数のプロジェクトに同じものがあった

/**
 * バッチInterface
 * @author shiraishitoshio
 *
 */
public interface BatchIF {

	/**
	 * バッチ実行
	 * @return
	 */
	public int execute(boolean readyFlg) throws Exception;

}
