package dev.web.api.bm_a042;

import java.text.Normalizer;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import dev.web.repository.bm.LeagueRenameRepository;
import dev.web.repository.master.FuturesRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * リーグ名の置き換え（2026-12-02 追加）
 * <p>リーグ名が途中で変わった（例: ブラジル「セリエ A ベターノ」→「セリエ A」）ときに、
 * static_data.data_category と future_master.game_team_category の「国: リーグ」の部分だけを新しい名前にそろえる。
 * 後ろの " - ラウンド N" などはそのまま残す。</p>
 * <ul>
 *   <li>{@link #leagues}: 「国: リーグ」ごとの件数（画面の選択肢）</li>
 *   <li>{@link #preview}: 置き換える前の確認（件数・期間・ラウンド・両方の名前に行がある試合の数）。何も変えない</li>
 *   <li>{@link #rename}: 置き換える（static_data → future_master の順）</li>
 * </ul>
 * <p>統計（B011 の CSV・統計テーブル）は旧リーグ名のまま残るので、必要なら置き換え後に作り直す。</p>
 * <p>2026-12-08: 統計CSV は旧名のまま残るが、統計（bookmakers-app B006 / BM_M097）が別名を見て今の名前に読み替えて集計する。
 * 置き換え前に集計した統計テーブルの行は bookmakers-app/aws/leagueNameAlias/stat_league_rename.sql で 1 回だけそろえる。</p>
 * <p>2026-12-04: 置き換えたら旧名を別名（league_name_alias）として登録し、これからの取り込み（B008 / B005）でも新しい名前にそろえる。</p>
 * @author shiraishitoshio
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LeagueRenameService {

	private final LeagueRenameRepository leagueRenameRepository;

	private final FuturesRepository futuresRepository;

	@Transactional(readOnly = true)
	public List<LeagueNameStatDTO> leagues(String country) {
		return leagueRenameRepository.findLeagueStats(country);
	}

	@Transactional(readOnly = true)
	public LeagueRenameResponse preview(LeagueRenameRequest req) {
		LeagueRenameResponse res = new LeagueRenameResponse();
		String error = validate(req);
		if (error != null) {
			res.setResponseCode("400");
			res.setMessage(error);
			return res;
		}
		String from = prefix(req.getCountry(), req.getFromLeague());
		String to = prefix(req.getCountry(), req.getToLeague());
		res.setFromCategory(from);
		res.setToCategory(to);
		res.setFrom(leagueRenameRepository.findStat(from));
		res.setTo(leagueRenameRepository.findStat(to));
		res.setOverlapMatches(res.getTo() == null ? 0L : leagueRenameRepository.countOverlapMatches(from, to));
		res.setFutureRows(futuresRepository.countByLeaguePrefix(from));
		if (res.getFrom() == null && res.getFutureRows() == 0) {
			res.setResponseCode("404");
			res.setMessage("「" + from + "」のデータがありません。");
			return res;
		}
		res.setResponseCode("200");
		res.setMessage("確認のみ（まだ変えていません）");
		return res;
	}

	@Transactional
	public LeagueRenameResponse rename(LeagueRenameRequest req) {
		LeagueRenameResponse res = preview(req);
		if (!"200".equals(res.getResponseCode())) {
			return res;
		}
		try {
			int s = leagueRenameRepository.rename(res.getFromCategory(), res.getToCategory());
			int f = futuresRepository.renameLeaguePrefix(res.getFromCategory(), res.getToCategory());
			res.setUpdatedStaticRows(s);
			res.setUpdatedFutureRows(f);
			// 2026-12-04: 別名として残す（これからの取り込みも新しい名前にそろえる。失敗しても置き換えは済んでいる）
			try {
				futuresRepository.upsertLeagueAlias(req.getCountry(), req.getFromLeague(), req.getToLeague());
			} catch (RuntimeException e) {
				log.warn("[LeagueRename] 別名を登録できませんでした（league_name_alias）: {}", e.toString());
			}
			res.setMessage("「" + res.getFromCategory() + "」→「" + res.getToCategory() + "」に置き換えました（リアルタイムデータ "
					+ s + " 行・試合予定 " + f + " 行）");
			log.info("[LeagueRename] {} -> {} static_data={} future_master={}", res.getFromCategory(), res.getToCategory(), s, f);
			return res;
		} catch (RuntimeException e) {
			log.error("[LeagueRename] failed {} -> {}", res.getFromCategory(), res.getToCategory(), e);
			res.setResponseCode("500");
			res.setMessage("置き換えに失敗しました: " + e.getMessage());
			return res;
		}
	}

	private static String validate(LeagueRenameRequest req) {
		if (req == null || isBlank(req.getCountry()) || isBlank(req.getFromLeague()) || isBlank(req.getToLeague())) {
			return "国・旧リーグ名・新リーグ名を入れてください。";
		}
		if (norm(req.getFromLeague()).equals(norm(req.getToLeague()))) {
			return "旧リーグ名と新リーグ名が同じです。";
		}
		for (String v : new String[] { req.getCountry(), req.getFromLeague(), req.getToLeague() }) {
			if (v.contains(":") || v.contains(" - ")) {
				return "国・リーグ名に「:」「 - 」は使えません（ラウンドは自動で残ります）。";
			}
		}
		return null;
	}

	private static String prefix(String country, String league) {
		return country.trim() + ": " + league.trim();
	}

	private static String norm(String s) {
		return Normalizer.normalize(s.trim(), Normalizer.Form.NFKC);
	}

	private static boolean isBlank(String s) {
		return s == null || s.trim().isEmpty();
	}
}
