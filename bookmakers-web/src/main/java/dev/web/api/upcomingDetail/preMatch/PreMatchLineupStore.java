package dev.web.api.upcomingDetail.preMatch;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.common.s3.S3Operator;
import lombok.extern.slf4j.Slf4j;

/**
 * 試合直前のラインアップ（スクレイパー B019 が書く s3://aws-s3-pre-match-data/lineups/&lt;試合ID&gt;.json）を読む（2026-12-04 追加）。
 * 1 分だけ覚えておく（無かったことも覚える）。
 * @author shiraishitoshio
 */
@Slf4j
@Component
public class PreMatchLineupStore {

	private static final long TTL_MS = 60_000L;

	private final S3Operator s3Operator;

	private final ObjectMapper objectMapper;

	private final String bucket;

	private final Map<String, Object[]> cache = new ConcurrentHashMap<>();

	public PreMatchLineupStore(S3Operator s3Operator, ObjectMapper objectMapper,
			@Value("${process.s3.buckets.preMatch:${S3_PRE_MATCH:aws-s3-pre-match-data}}") String bucket) {
		this.s3Operator = s3Operator;
		this.objectMapper = objectMapper;
		this.bucket = bucket;
	}

	/** 試合のラインアップ（無ければ null） */
	public JsonNode read(String mid) {
		if (mid == null || mid.isBlank()) {
			return null;
		}
		Object[] c = cache.get(mid);
		long now = System.currentTimeMillis();
		if (c != null && now - (long) c[0] < TTL_MS) {
			return (JsonNode) c[1];
		}
		JsonNode node = null;
		try {
			node = objectMapper.readTree(s3Operator.downloadTextUtf8(bucket, "lineups/" + mid.trim() + ".json"));
		} catch (Exception e) {
			String m = String.valueOf(e);
			if (!m.contains("NoSuchKey") && !m.contains("404")) {
				log.warn("[PreMatch] ラインアップを読めませんでした mid={} e={}", mid, m);
			}
		}
		if (cache.size() > 2000) {
			cache.clear();
		}
		cache.put(mid, new Object[] { now, node });
		return node;
	}
}
