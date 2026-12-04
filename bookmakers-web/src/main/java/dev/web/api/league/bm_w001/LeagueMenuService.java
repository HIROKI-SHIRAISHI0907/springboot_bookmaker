package dev.web.api.league.bm_w001;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import dev.web.api.favorite.bm_w001.FavoriteLeagueDTO;
import dev.web.repository.user.FavoriteEditMasterRepository;
import lombok.RequiredArgsConstructor;

/**
 * ヘッダーの「リーグ」メニュー（GET /v1/api/leagues/grouped。2026-12-04 追加）
 *
 * <p>ログインしていなくても同じ内容を返す（お気に入りのような人ごとの情報ではないため）。
 * リーグは、お気に入り編集・ランキングの候補と同じもの（country_league_master の有効なチーム。
 * 管理者が非表示にした国・リーグ、スクレイピング対象外は出さない）。国 → リーグのあいうえお順。</p>
 * <p>リーグを押すと、そのリーグのランキング（/rankings?country=&amp;league=）を開く。</p>
 *
 * @author shiraishitoshio
 */
@Service
@RequiredArgsConstructor
public class LeagueMenuService {

	/** リーグを押したときに開く画面 */
	private static final String LEAGUE_PAGE = "/rankings";

	private final FavoriteEditMasterRepository leagueRepository;

	/**
	 * @return 国ごとのリーグ一覧
	 */
	public List<LeagueGroupedDTO> grouped() {
		Map<String, LeagueGroupedDTO> byCountry = new LinkedHashMap<>();
		for (FavoriteLeagueDTO l : leagueRepository.findLeagues()) {
			if (l.getCountry() == null || l.getLeague() == null) {
				continue;
			}
			LeagueGroupedDTO g = byCountry.computeIfAbsent(l.getCountry(), c -> {
				LeagueGroupedDTO d = new LeagueGroupedDTO();
				d.setCountry(c);
				return d;
			});
			LeagueGroupedDTO.League item = new LeagueGroupedDTO.League();
			item.setName(l.getLeague());
			item.setTeamCount(l.getTeamCount());
			String path = LEAGUE_PAGE + "?country=" + encode(l.getCountry()) + "&league=" + encode(l.getLeague());
			item.setPath(path);
			item.setRoutingPath(path);
			item.setLinkEnabled(Boolean.TRUE);
			item.setSeasonEnded(Boolean.FALSE);
			g.getLeagues().add(item);
		}
		return new ArrayList<>(byCountry.values());
	}

	private static String encode(String v) {
		return URLEncoder.encode(v, StandardCharsets.UTF_8).replace("+", "%20");
	}
}
