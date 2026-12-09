package dev.web.api.common;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

import dev.web.repository.master.FuturesRepository;
import dev.web.repository.master.FuturesRepository.SeasonRange;
import lombok.extern.slf4j.Slf4j;

/**
 * 管理画面の試合データを「シーズンの期間内の試合だけ」にするための条件（2026-12-09 追加）
 *
 * <p>考え方は、指定日の試合予定一覧（FuturesRepository の FUTURE_DATE_WHERE）・取り込みデータ参照（IngestedDataService#isOutOfSeason）と同じ。</p>
 * <ul>
 *   <li>カテゴリ「国: リーグ - ラウンド N」の 国 と リーグ（完全一致、または「リーグ - …」）で
 *       country_league_season_master（del_flg = '0'、開始日・終了日の両方があるもの）の行を探す。</li>
 *   <li>行があり、どの行の 開始日〜終了日 にも試合の日時が入らない → 出さない（プレーオフなど期間の後の試合も出さない）。</li>
 *   <li>行が無い（大会・シーズン未登録・開始日か終了日が無い）・試合の日時が無い → 判断できないので出す。</li>
 *   <li>データは消さない。取得（スクレイピング・B005 の未来データ登録）はシーズンの期間に関係なく続ける。
 *       シーズンの期間が変われば、次に画面を開いたとき（最大 {@value #TTL_MS} ms 後）から表示・非表示が変わる。</li>
 * </ul>
 * <p>シーズンのマスタは別 DB（soccer_bm_master）なので、期間の一覧を JSON にして soccer_bm の SQL に渡す
 * （{@link #PARAM} に {@link #json()} を入れ、WHERE に {@link #visibleSql(String, String)} を足す）。</p>
 */
@Slf4j
@Component
public class AdminSeasonScope {

	/** SQL のパラメータ名 */
	public static final String PARAM = "adminSeasonScope";

	/** キャッシュの有効時間 */
	static final long TTL_MS = 60_000L;

	private final FuturesRepository futuresRepository;

	private final ObjectMapper objectMapper = new ObjectMapper();

	private volatile String cached = "[]";

	private volatile long loadedAt = 0L;

	public AdminSeasonScope(FuturesRepository futuresRepository) {
		this.futuresRepository = futuresRepository;
	}

	/**
	 * シーズン期間の一覧（JSON 配列。[{c: 国, l: リーグ, f: 開始日時, t: 終了日時}]）。
	 * 読めなかったときは前回の結果（初回は空＝絞らない）。
	 */
	public String json() {
		long now = System.currentTimeMillis();
		if (now - this.loadedAt < TTL_MS) {
			return this.cached;
		}
		synchronized (this) {
			if (now - this.loadedAt < TTL_MS) {
				return this.cached;
			}
			try {
				List<Map<String, String>> list = new ArrayList<>();
				for (SeasonRange r : this.futuresRepository.findSeasonRanges(null)) {
					if (r.country == null || r.league == null || r.start == null || r.end == null) {
						continue;
					}
					Map<String, String> m = new LinkedHashMap<>();
					m.put("c", r.country.trim());
					m.put("l", r.league.trim());
					m.put("f", r.start.toString());
					m.put("t", r.end.toString());
					list.add(m);
				}
				this.cached = this.objectMapper.writeValueAsString(list);
				this.loadedAt = now;
			} catch (Exception e) {
				log.warn("[AdminSeasonScope] シーズン期間を読み込めませんでした（前回の結果を使います） e={}", e.toString());
				this.loadedAt = now - TTL_MS + 10_000L;
			}
			return this.cached;
		}
	}

	/**
	 * 「表示する試合か」の SQL 条件（パラメータ {@link #PARAM} に {@link #json()} を入れること）。
	 *
	 * @param categoryExpr カテゴリ（「国: リーグ - ラウンド N」）の式
	 * @param timeExpr 試合の日時（timestamptz と比べられる式）
	 */
	public static String visibleSql(String categoryExpr, String timeExpr) {
		String match = """
				ss.c = BTRIM(split_part(%1$s, ':', 1))
				        AND strpos(%1$s, ':') > 0
				        AND (BTRIM(substr(%1$s, strpos(%1$s, ':') + 1)) = ss.l
				             OR left(BTRIM(substr(%1$s, strpos(%1$s, ':') + 1)), length(ss.l) + 2) = ss.l || ' -')""".formatted(categoryExpr);
		String from = "FROM jsonb_to_recordset(CAST(:" + PARAM + " AS jsonb)) AS ss(c text, l text, f timestamptz, t timestamptz)";
		return """
				(%2$s IS NULL OR NOT (
				  EXISTS (SELECT 1 %3$s WHERE %1$s)
				  AND NOT EXISTS (SELECT 1 %3$s WHERE %1$s AND %2$s >= ss.f AND %2$s <= ss.t)
				))
				""".formatted(match, timeExpr, from);
	}
}
