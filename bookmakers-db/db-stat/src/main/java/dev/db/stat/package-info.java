/**
 * 統計用（bookmakers-app だけが使う）DB のクラス（2026-12-18 追加）。
 * <ul>
 *   <li>dev.db.stat.bm … soccer_bm（bmSqlSessionTemplate で読み込む）</li>
 *   <li>dev.db.stat.master … soccer_bm_master（masterSqlSessionTemplate で読み込む）</li>
 * </ul>
 * 2 つ目の用途で必要になったら db-common に移す（コピーしない）。
 */
package dev.db.stat;
