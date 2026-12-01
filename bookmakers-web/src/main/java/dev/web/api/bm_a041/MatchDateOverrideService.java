package dev.web.api.bm_a041;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import dev.web.api.dashboard.auth.DashboardAuthResolver;
import dev.web.api.favorite.bm_w001.FavoriteLeagueDTO;
import dev.web.repository.bm.MatchDateOverrideRepository;
import dev.web.repository.bm.StaticFutureTimes;
import dev.web.repository.master.FutureMatchTimeRepository;
import dev.web.repository.master.FutureMatchTimeRepository.Candidate;
import dev.web.repository.user.FavoriteEditMasterRepository;
import lombok.RequiredArgsConstructor;

/**
 * 試合日時補正（bm_a041。2026-12-01 追加）
 *
 * <p>終了済の試合から作るデータ（ランキング・試合予定の詳細の順位表など）は、試合の日付を
 * 「手動設定 → 試合予定マスタ（試合 ID で紐づけ）→ リアルタイムの行の record_time」で決める。
 * 手動取得の行しか無く、試合予定マスタとも紐づかない試合は日付が分からず集計に入らないので、ここで試合日時を入れる。</p>
 * <ul>
 *   <li>一覧: 国・リーグの手動取得の行しか無い試合と状態（未解決 / 試合予定マスタで決まる / 手動設定）</li>
 *   <li>候補: 同じカードの試合予定（試合予定マスタ）。選ぶとその日時を入れる</li>
 *   <li>登録・解除</li>
 * </ul>
 * @author shiraishitoshio
 */
@Service
@RequiredArgsConstructor
public class MatchDateOverrideService {

	private static final String DEFAULT_OPERATOR = "ADMIN";
	private static final DateTimeFormatter[] FORMATS = {
			DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss"),
			DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm"),
			DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm"),
			DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss") };
	private static final DateTimeFormatter OUT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");

	private final MatchDateOverrideRepository repository;

	private final FutureMatchTimeRepository futureRepository;

	private final StaticFutureTimes staticFutureTimes;

	private final FavoriteEditMasterRepository leagueRepository;

	private final DashboardAuthResolver authResolver;

	/** 選べる国・リーグ */
	public List<FavoriteLeagueDTO> leagues() {
		return leagueRepository.findLeagues();
	}

	/** 一覧（件数つき） */
	public Map<String, Object> list(String country, String league) {
		if (blank(country) || blank(league)) {
			throw new IllegalArgumentException("国・リーグを指定してください。");
		}
		List<MatchDateOverrideDTO> items = repository.findManualOnly(country, league, staticFutureTimes.json(country, league));
		Map<String, Object> res = new LinkedHashMap<>();
		res.put("items", items);
		res.put("unresolved", items.stream().filter(i -> "UNRESOLVED".equals(i.getStatus())).count());
		res.put("future", items.stream().filter(i -> "FUTURE".equals(i.getStatus())).count());
		res.put("override", items.stream().filter(i -> "OVERRIDE".equals(i.getStatus())).count());
		return res;
	}

	/** 候補（同じカードの試合予定） */
	public List<Map<String, Object>> candidates(String home, String away) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (Candidate c : futureRepository.findCandidates(home, away, 10)) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("mid", c.getMid());
			m.put("time", c.getTime() == null ? null : c.getTime().format(OUT));
			m.put("category", c.getCategory());
			m.put("home", c.getHome());
			m.put("away", c.getAway());
			out.add(m);
		}
		return out;
	}

	/** 登録（同じ試合キーがあれば更新） */
	public void save(MatchDateOverrideRequest req) {
		if (req == null || blank(req.getMatchKey())) {
			throw new IllegalArgumentException("試合を指定してください。");
		}
		LocalDateTime t = parse(req.getMatchTime());
		if (t == null) {
			throw new IllegalArgumentException("試合日時は yyyy-MM-dd HH:mm の形で入れてください。");
		}
		repository.upsert(req.getMatchKey().trim(), trimToNull(req.getMatchId()), trimToNull(req.getCountry()),
				trimToNull(req.getLeague()), req.getRoundNo(), trimToNull(req.getHome()), trimToNull(req.getAway()), t,
				trimToNull(req.getNote()), operator());
	}

	/** 解除 */
	public int delete(String matchKey) {
		if (blank(matchKey)) {
			throw new IllegalArgumentException("試合を指定してください。");
		}
		return repository.delete(matchKey.trim(), operator());
	}

	private String operator() {
		String name = authResolver.currentUserId();
		if (name == null || name.isBlank()) {
			return DEFAULT_OPERATOR;
		}
		String s = name.trim();
		return s.length() > 100 ? s.substring(0, 100) : s;
	}

	private static LocalDateTime parse(String s) {
		if (blank(s)) {
			return null;
		}
		for (DateTimeFormatter f : FORMATS) {
			try {
				return LocalDateTime.parse(s.trim(), f);
			} catch (DateTimeParseException e) {
				// 次の形式
			}
		}
		return null;
	}

	private static boolean blank(String s) {
		return s == null || s.trim().isEmpty();
	}

	private static String trimToNull(String s) {
		return blank(s) ? null : s.trim();
	}
}
