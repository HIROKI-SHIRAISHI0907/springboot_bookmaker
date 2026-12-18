/**
 * バッチ用（bookmakers-batch だけが使う）DB のクラス（2026-12-18 追加）。
 * <ul>
 *   <li>dev.db.batch.bm … soccer_bm（bmSqlSessionTemplate で読み込む）</li>
 *   <li>dev.db.batch.master … soccer_bm_master（masterSqlSessionTemplate で読み込む）</li>
 * </ul>
 * 2 つ目の用途で必要になったら db-common に移す（コピーしない）。
 */
package dev.db.batch;
