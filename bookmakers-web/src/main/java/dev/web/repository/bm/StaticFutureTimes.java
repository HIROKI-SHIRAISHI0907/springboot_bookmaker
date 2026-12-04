package dev.web.repository.bm;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;

import dev.web.repository.master.FutureMatchTimeRepository;
import dev.web.repository.master.FutureMatchTimeRepository.FutureMatchTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * StaticOverviewSource の :futureJson（試合予定マスタの試合予定日時）を作る（2026-12-01 追加）。
 * <p>試合予定マスタは soccer_bm_master にあり、static_data（soccer_bm）と SQL で結合できないので、
 * 国・リーグの試合を JSON（[{mid, t, r}]）にして SQL に渡す。国・リーグごとに 5 分だけ覚えておく。
 * 取れないときは "[]"（試合予定日時なしで判定する）。</p>
 * <p>2026-12-04 追加: シーズン情報の開始日時を mid = {@value #SEASON_START_MID} の 1 件として入れる
 * （StaticOverviewSource が「どの試合から今シーズンか」に使う）。</p>
 * @author shiraishitoshio
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class StaticFutureTimes {

	/** SQL に渡すパラメータ名 */
	public static final String PARAM = "futureJson";

	/** シーズン開始日時を入れる行の mid（試合 ID とは重ならない） */
	public static final String SEASON_START_MID = "#season_start";

	private static final long TTL_MS = 5 * 60 * 1000L;
	private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");

	private final FutureMatchTimeRepository repository;

	private final ObjectMapper objectMapper;

	private final Map<String, Object[]> cache = new ConcurrentHashMap<>();

	/** 国・リーグの試合予定日時の JSON */
	public String json(String country, String league) {
		String key = (country == null ? "" : country.trim()) + "\u0000" + (league == null ? "" : league.trim());
		Object[] hit = cache.get(key);
		long now = System.currentTimeMillis();
		if (hit != null && now - (Long) hit[0] < TTL_MS) {
			return (String) hit[1];
		}
		String json = "[]";
		try {
			List<Map<String, Object>> list = new ArrayList<>();
			for (FutureMatchTime f : repository.findByCountryLeague(country, league, StaticOverviewSource.WINDOW_DAYS + 30)) {
				if (f.getTime() == null) {
					continue;
				}
				Map<String, Object> m = new LinkedHashMap<>();
				m.put("mid", f.getMid());
				m.put("t", f.getTime().format(FMT));
				m.put("r", f.getRound());
				list.add(m);
			}
			try {
				LocalDateTime start = repository.findSeasonStart(country, league);
				if (start != null) {
					Map<String, Object> m = new LinkedHashMap<>();
					m.put("mid", SEASON_START_MID);
					m.put("t", start.format(FMT));
					m.put("r", null);
					list.add(m);
				}
			} catch (Exception e) {
				log.warn("[StaticFutureTimes] シーズン開始日時を取れませんでした {}:{} e={}", country, league, e.toString());
			}
			json = objectMapper.writeValueAsString(list);
		} catch (Exception e) {
			log.warn("[StaticFutureTimes] 試合予定日時を取れませんでした {}:{} e={}", country, league, e.toString());
		}
		cache.put(key, new Object[] { now, json });
		return json;
	}
}
