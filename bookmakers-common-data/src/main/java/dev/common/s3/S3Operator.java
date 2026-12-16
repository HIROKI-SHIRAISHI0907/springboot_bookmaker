package dev.common.s3;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

/**
 * S3オペレーター
 *
 * <p>2026-10 追加: {@link #listObjectsByPrefixSortedByLastModifiedAsc(String, String, Pattern)}
 * （prefix で絞って一覧を取り、メタデータ付きで最終更新日時の昇順に返す）</p>
 * @author shiraishitoshio
 */
@Component
@Slf4j
public class S3Operator {

	/** 統計CSVパターン */
	private static final Pattern TEAM_SEQ_PATTERN = Pattern.compile("^.*?(\\d+)\\.csv$", Pattern.CASE_INSENSITIVE);
	private final S3Client s3;

	/**
	 * S3ClientGetter
	 * @return
	 */
	public S3Client getS3Client() {
		return s3;
	}

	/**
	 * S3Client をDIで受け取る
	 */
	public S3Operator(S3Client s3Client) {
		this.s3 = s3Client;
	}

	/**
	 * ファイルオブジェクトアップロード
	 * @param bucket
	 * @param key
	 * @param file
	 */
	public void uploadFile(String bucket, String key, Path file) {
		PutObjectRequest req = PutObjectRequest.builder()
				.bucket(bucket)
				.key(key)
				.build();
		s3.putObject(req, RequestBody.fromFile(file));
	}

	/** ディレクトリ配下のファイルをまとめてアップロード（必要なら） */
	public void uploadDirectory(String bucket, String prefix, Path dir) throws Exception {
		if (!Files.exists(dir))
			return;
		Files.walk(dir)
				.filter(Files::isRegularFile)
				.forEach(p -> {
					String key = prefix + "/" + dir.relativize(p).toString().replace("\\", "/");
					uploadFile(bucket, key, p);
				});
	}

	/**
	 * prefix配下のオブジェクトキー一覧を取得する
	 */
	public List<String> listKeys(String bucket, String prefix) {
		List<String> keys = new ArrayList<>();
		String token = null;
		do {
			ListObjectsV2Request req = ListObjectsV2Request.builder()
					.bucket(bucket)
					.prefix(prefix)
					.continuationToken(token)
					.build();
			ListObjectsV2Response res = s3.listObjectsV2(req);
			for (S3Object obj : res.contents()) {
				keys.add(obj.key());
			}
			token = res.nextContinuationToken();
		} while (token != null);
		return keys;
	}

	/**
	 * prefix で絞って一覧を取り、pattern に一致するオブジェクトを
	 * メタデータ（size・lastModified等）付きで最終更新日時の昇順に返す。
	 *
	 * <p>{@link #listAllDateCsvObjectsSortedByLastModifiedAsc(String, Pattern)} はバケット全体を走査するため、
	 * 対象のキーの先頭が決まっている場合はこちらを使う（S3 側で prefix 絞り込みされるので速い）。</p>
	 *
	 * <p>例: バケット直下の delay_postpone_2026-10-14.json / delay_postpone_2026-10-14_2.json だけを取る</p>
	 * <pre>
	 * listObjectsByPrefixSortedByLastModifiedAsc(bucket, "delay_postpone_2026-10-14",
	 *         Pattern.compile("^delay_postpone_2026-10-14(_\\d+)?\\.json$"));
	 * </pre>
	 *
	 * @param bucket  バケット名
	 * @param prefix  キーの先頭（null・空ならバケット全体）
	 * @param pattern キー全体に一致させる正規表現（null なら prefix に一致したもの全て）
	 * @return 一致した S3Object 一覧（最終更新日時の昇順。同時刻はキーの昇順。最終更新日時が無いものは末尾）
	 */
	public List<S3Object> listObjectsByPrefixSortedByLastModifiedAsc(String bucket, String prefix, Pattern pattern) {
		List<S3Object> objects = new ArrayList<>();
		String token = null;
		do {
			ListObjectsV2Request.Builder builder = ListObjectsV2Request.builder()
					.bucket(bucket)
					.continuationToken(token);
			if (prefix != null && !prefix.isEmpty()) {
				builder.prefix(prefix);
			}
			ListObjectsV2Response res = s3.listObjectsV2(builder.build());
			for (S3Object obj : res.contents()) {
				String key = obj.key();
				if (key == null) {
					continue;
				}
				if (pattern == null || pattern.matcher(key).matches()) {
					objects.add(obj);
				}
			}
			token = res.nextContinuationToken();
		} while (token != null);
		objects.sort(Comparator
				.comparing((S3Object o) -> o.lastModified() == null ? Instant.MAX : o.lastModified())
				.thenComparing(S3Object::key));
		return objects;
	}

	/**
	 * 末尾ファイル名を使って取得
	 * @param bucket
	 * @param suffix
	 * @return
	 */
	public List<String> listKeysBySuffix(String bucket, String suffix) {
		List<String> keys = new ArrayList<>();
		String token = null;
		do {
			ListObjectsV2Response res = s3.listObjectsV2(ListObjectsV2Request.builder()
					.bucket(bucket)
					.continuationToken(token)
					.build());
			for (S3Object obj : res.contents()) {
				String key = obj.key();
				if (key != null && key.endsWith(suffix)) {
					keys.add(key);
				}
			}
			token = res.nextContinuationToken();
		} while (token != null);
		return keys;
	}

	/**
	 * S3オブジェクトをInputStreamで取得する
	 */
	public InputStream download(String bucket, String key) {
		GetObjectRequest req = GetObjectRequest.builder()
				.bucket(bucket)
				.key(key)
				.build();
		return s3.getObject(req);
	}

	/**
	 * バケット全体から「YYYY-mm-dd/ 配下の .csv」だけを集め、最終更新日時の昇順で返す
	 */
	public List<S3Object> listAllDateCsvObjectsSortedByLastModifiedAsc(String bucket, Pattern matcher) {
		List<S3Object> objects = new ArrayList<>();
		String token = null;
		do {
			ListObjectsV2Request req = ListObjectsV2Request.builder()
					.bucket(bucket)
					.continuationToken(token)
					.build();
			ListObjectsV2Response res = s3.listObjectsV2(req);
			for (S3Object obj : res.contents()) {
				String key = obj.key();
				if (key != null && matcher.matcher(key).matches()) {
					objects.add(obj);
				}
			}
			token = res.nextContinuationToken();
		} while (token != null);
		objects.sort(Comparator.comparing(
				(S3Object o) -> o.lastModified() == null ? Instant.MAX : o.lastModified()));
		return objects;
	}

	/**
	 * 末尾ファイル名が一致するオブジェクトを、メタデータ（size・lastModified等）付きで取得する。
	 * {@link #listKeysBySuffix(String, String)} はキー文字列しか返さないため、
	 * サイズ・最終更新日時が必要な場合はこちらを使う。
	 *
	 * @param bucket バケット名
	 * @param suffix 対象とするキーの末尾（例: ".zip"）
	 * @return 一致したS3Object一覧（順不同、S3のlistObjectsV2の返却順）
	 */
	public List<S3Object> listObjectsBySuffix(String bucket, String suffix) {
		List<S3Object> objects = new ArrayList<>();
		String token = null;
		do {
			ListObjectsV2Request req = ListObjectsV2Request.builder()
					.bucket(bucket)
					.continuationToken(token)
					.build();
			ListObjectsV2Response res = s3.listObjectsV2(req);
			for (S3Object obj : res.contents()) {
				String key = obj.key();
				if (key != null && key.endsWith(suffix)) {
					objects.add(obj);
				}
			}
			token = res.nextContinuationToken();
		} while (token != null);
		return objects;
	}

	/**
	 * 一括削除
	 * @param bucket
	 * @param keys
	 */
	public void deleteObjects(String bucket, List<String> keys) {
		if (keys == null || keys.isEmpty()) {
			return;
		}
		List<ObjectIdentifier> objects = keys.stream()
				.map(key -> ObjectIdentifier.builder().key(key).build())
				.collect(Collectors.toList());
		Delete delete = Delete.builder()
				.objects(objects)
				.quiet(false)
				.build();
		DeleteObjectsRequest request = DeleteObjectsRequest.builder()
				.bucket(bucket)
				.delete(delete)
				.build();
		DeleteObjectsResponse response = getS3Client().deleteObjects(request);
		if (response.hasErrors() && !response.errors().isEmpty()) {
			StringBuilder sb = new StringBuilder("S3一括削除で一部失敗: ");
			for (S3Error error : response.errors()) {
				sb.append("[key=").append(error.key())
						.append(", code=").append(error.code())
						.append(", message=").append(error.message())
						.append("] ");
			}
			throw new RuntimeException(sb.toString());
		}
	}

	/**
	 * 連番リスト取得（統計用）
	 * @param bucket
	 * @return
	 */
	public List<String> listSeqCsvKeysInRoot(String bucket, Pattern matcher) {
		List<String> keys = new ArrayList<>();
		String token = null;
		do {
			ListObjectsV2Request req = ListObjectsV2Request.builder()
					.bucket(bucket)
					.continuationToken(token)
					.build();
			ListObjectsV2Response res = s3.listObjectsV2(req);
			for (S3Object obj : res.contents()) {
				String key = obj.key();
				if (key != null && matcher.matcher(key).matches()) {
					keys.add(key);
				}
			}
			token = res.nextContinuationToken();
		} while (token != null);
		// 2026-12-15: 実行 ID 入りの名前（teamMemberData_<実行ID>_N.csv）は、実行ごと（古い順）→ 連番の順
		keys.sort(runThenSeqOrder(matcher));
		return keys;
	}

	/**
	 * チームデータ用連番ソート
	 * @param bucket
	 * @param matcher
	 * @return
	 */
	public List<String> listTeamDataKeysSortedBySeqAsc(String bucket, Pattern matcher) {
		List<String> keys = new ArrayList<>();
		String token = null;
		do {
			ListObjectsV2Request req = ListObjectsV2Request.builder()
					.bucket(bucket)
					.continuationToken(token)
					.build();
			ListObjectsV2Response res = s3.listObjectsV2(req);
			for (S3Object obj : res.contents()) {
				String key = obj.key();
				if (key != null && matcher.matcher(key).matches()) {
					keys.add(key);
				}
			}
			token = res.nextContinuationToken();
		} while (token != null);
		// ✅ 連番(グループ1)の数値で昇順ソート
		// 2026-12-15: 実行 ID 入りの名前（teamData_<実行ID>_N.csv）は、実行ごと（古い順）→ 連番の順
		keys.sort(runThenSeqOrder(matcher));
		return keys;
	}

	/**
	 * 「連番より前の部分（実行 ID を含む）」の文字列順 → 連番の数値順 → キーの文字列順（2026-12-15 追加）。
	 * <p>前の名前（teamData_3.csv）は連番より前が「teamData_」だけなので、実行 ID 入りより先に並ぶ。
	 * 実行 ID は日時で始まるので、文字列順が古い順になる。</p>
	 */
	private static Comparator<String> runThenSeqOrder(Pattern matcher) {
		return Comparator.comparing((String k) -> runPartOf(k, matcher))
				.thenComparingInt(k -> seqOf(k, matcher))
				.thenComparing(Comparator.naturalOrder());
	}

	/** matcher のグループ1（連番）より前の部分 */
	private static String runPartOf(String key, Pattern matcher) {
		Matcher m = matcher.matcher(key);
		if (m.matches() && m.groupCount() >= 1 && m.start(1) >= 0) {
			return key.substring(0, m.start(1));
		}
		return key;
	}

	/** matcher のグループ1（連番）。取れなければ従来の抜き出し方 */
	private static int seqOf(String key, Pattern matcher) {
		Matcher m = matcher.matcher(key);
		if (m.matches() && m.groupCount() >= 1 && m.group(1) != null) {
			try {
				return Integer.parseInt(m.group(1));
			} catch (NumberFormatException e) {
				return Integer.MAX_VALUE;
			}
		}
		return extractTeamSeq(key, matcher);
	}

	/**
	 * S3のテキストファイルをUTF-8で文字列として読む
	 */
	/**
	 * テキストと ETag を取得する（2026-12-15 追加）。無ければ null。
	 * 戻り値は [0]=本文（UTF-8）、[1]=ETag。{@link #putTextIfMatch} と組にして、読んだ後に別の処理が書いていないときだけ書き戻す。
	 */
	public String[] downloadTextWithEtag(String bucket, String key) {
		GetObjectRequest req = GetObjectRequest.builder().bucket(bucket).key(key).build();
		try (ResponseInputStream<GetObjectResponse> in = s3.getObject(req);
				BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			String text = br.lines().collect(Collectors.joining("\n"));
			return new String[] { text, in.response().eTag() };
		} catch (NoSuchKeyException e) {
			return null;
		} catch (S3Exception e) {
			if (e.statusCode() == 404) {
				return null;
			}
			throw e;
		} catch (IOException e) {
			throw new RuntimeException("S3 text download failed. bucket=" + bucket + ", key=" + key, e);
		}
	}

	/**
	 * 読んだときから変わっていなければ書く（S3 の条件付き書き込み。2026-12-15 追加）。
	 * <ul>
	 *   <li>etag あり → If-Match: etag（読んだ後に別の処理が書いていたら書かない）</li>
	 *   <li>etag なし（読んだときに無かった）→ If-None-Match: *（その間に別の処理が作っていたら書かない）</li>
	 * </ul>
	 * ヘッダーで渡すので SDK の版に依存しない。
	 *
	 * @return 書けたら true。別の処理が先に書いていたら false（読み直してやり直す）
	 */
	public boolean putTextIfMatch(String bucket, String key, String text, String etag) {
		final String header = (etag == null || etag.isBlank()) ? "If-None-Match" : "If-Match";
		final String value = (etag == null || etag.isBlank()) ? "*" : etag;
		PutObjectRequest req = PutObjectRequest.builder()
				.bucket(bucket)
				.key(key)
				.contentType("application/json; charset=utf-8")
				.overrideConfiguration(o -> o.putHeader(header, value))
				.build();
		try {
			s3.putObject(req, RequestBody.fromString(text, StandardCharsets.UTF_8));
			return true;
		} catch (S3Exception e) {
			if (e.statusCode() == 412 || e.statusCode() == 409) {
				return false;
			}
			throw e;
		}
	}

	public String downloadTextUtf8(String bucket, String key) {
		try (InputStream in = download(bucket, key);
				BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			return br.lines().collect(Collectors.joining("\n"));
		} catch (Exception e) {
			throw new RuntimeException("S3 text download failed. bucket=" + bucket + ", key=" + key, e);
		}
	}

	/**
	 * S3オブジェクトをローカルファイルに保存して Path を返す
	 * - 親ディレクトリは自動作成
	 * - 既存ファイルは上書き
	 */
	public Path downloadToFile(String bucket, String key, Path out) throws IOException {
		if (out.getParent() != null) {
			Files.createDirectories(out.getParent());
		}
		try (InputStream in = download(bucket, key);
				OutputStream os = Files.newOutputStream(out,
						StandardOpenOption.CREATE,
						StandardOpenOption.TRUNCATE_EXISTING,
						StandardOpenOption.WRITE)) {
			in.transferTo(os);
		}
		return out;
	}

	/**
	 * コピー
	 * @param srcBucket
	 * @param srcKey
	 * @param dstBucket
	 * @param dstKey
	 */
	@SuppressWarnings("deprecation")
	public void copy(String srcBucket, String srcKey, String dstBucket, String dstKey) {
		String copySource = URLEncoder.encode(srcBucket + "/" + srcKey, StandardCharsets.UTF_8);
		CopyObjectRequest req = CopyObjectRequest.builder()
				.copySource(copySource) // コピー元（bucket/key）
				.bucket(dstBucket) // コピー先バケット
				.key(dstKey) // コピー先キー
				.build();
		s3.copyObject(req);
	}

	/**
	 * 削除
	 * @param bucket
	 * @param key
	 */
	public void delete(String bucket, String key) {
		s3.deleteObject(b -> b.bucket(bucket).key(key));
	}

	/**
	 * statsバケット直下（or prefix配下）の特定ファイルを読む用：prefixを安全に連結してkey化する
	 * prefixは "" でもOK。 "stats" でも "stats/" でもOK。
	 */
	public String buildKey(String prefix, String filename) {
		if (prefix == null || prefix.isBlank()) {
			return filename;
		}
		String p = prefix.endsWith("/") ? prefix : prefix + "/";
		return p + filename;
	}

	/**
	 * 正規表現
	 * @param key
	 * @param matcher
	 * @return
	 */
	private static int extractTeamSeq(String key, Pattern matcher) {
		if (key == null)
			return Integer.MAX_VALUE;
		Matcher m = TEAM_SEQ_PATTERN.matcher(key);
		if (!m.find()) {
			// CSV以外（seqList.txt など）は末尾へ
			return Integer.MAX_VALUE;
		}
		try {
			return Integer.parseInt(m.group(1));
		} catch (NumberFormatException e) {
			return Integer.MAX_VALUE;
		}
	}

	/**
	 * 指定prefix配下のキーを走査し、patternに一致する連番の最大値 + 1 を返す
	 *
	 * 例:
	 * - keyPrefix: "fin/b008_fin_getting_data_"
	 * - pattern  : ^fin/b008_fin_getting_data_(\d+)\.json$
	 *
	 * 戻り値:
	 * - 既存なし -> 1
	 * - 最大が 7 -> 8
	 */
	public int findNextSequenceNumber(String bucket, String keyPrefix, Pattern pattern) {
		int max = 0;
		String token = null;
		do {
			ListObjectsV2Request req = ListObjectsV2Request.builder()
					.bucket(bucket)
					.prefix(keyPrefix)
					.continuationToken(token)
					.build();
			ListObjectsV2Response res = s3.listObjectsV2(req);
			for (S3Object obj : res.contents()) {
				String key = obj.key();
				if (key == null) {
					continue;
				}
				Matcher matcher = pattern.matcher(key);
				if (!matcher.matches()) {
					continue;
				}
				try {
					int seq = Integer.parseInt(matcher.group(1));
					if (seq > max) {
						max = seq;
					}
				} catch (NumberFormatException e) {
					// 想定外は無視
				}
			}
			token = res.nextContinuationToken();
		} while (token != null);
		return max + 1;
	}

	/**
	 * 指定オブジェクトがS3上に存在するかどうかを判定する。
	 *
	 * @param bucket バケット名
	 * @param key    オブジェクトキー
	 * @return 存在すればtrue、存在しなければfalse
	 */
	public boolean existsOnS3(String bucket, String key) {
	    try {
	        s3.headObject(
	            HeadObjectRequest.builder()
	                .bucket(bucket)
	                .key(key)
	                .build()
	        );

	        log.info(
	            "S3 HEAD SUCCESS: bucket={}, key={}",
	            bucket,
	            key
	        );

	        return true;

	    } catch (NoSuchKeyException e) {

	        // オブジェクトが存在しないのは正常系（初回登録時など）。
	        // 毎回スタックトレース付きのWARNを出すとエラーと区別がつかずログのノイズになるため、
	        // ここでは例外を渡さず、INFOレベルで簡潔に記録するだけにする。
	        log.info(
	            "S3 HEAD NotFound（未存在。新規作成扱い）: bucket={}, key={}",
	            bucket,
	            key
	        );

	        return false;

	    } catch (S3Exception e) {

	        log.error(
	            "S3 HEAD ERROR: bucket={}, key={}, statusCode={}, errorCode={}, message={}",
	            bucket,
	            key,
	            e.statusCode(),
	            e.awsErrorDetails() != null
	                ? e.awsErrorDetails().errorCode()
	                : null,
	            e.getMessage(),
	            e
	        );

	        if (e.statusCode() == 404) {
	            return false;
	        }

	        throw e;
	    }
	}

	/**
	 * 特定のバケットへJSONを格納する(無条件の上書き)。
	 * 同時実行の競合を考慮する必要がある場合は {@link #putTextConditional(String, String, String, String)}
	 * を使うこと。
	 * @param bucket
	 * @param jsonFileName
	 * @param updatedJson
	 */
	public void putJson(String bucket, String jsonFileName, String updatedJson) {
		PutObjectRequest putReq = PutObjectRequest.builder()
				.bucket(bucket)
				.key(jsonFileName)
				.contentType("application/json; charset=UTF-8")
				.build();
		s3.putObject(putReq, RequestBody.fromString(updatedJson, StandardCharsets.UTF_8));
	}

	/**
	 * S3オブジェクトをUTF-8テキストとして取得すると同時に、そのETagも取得する。
	 * 楽観的排他制御(条件付きPUT)のために、読み取り時点のETagを保持しておきたい場合に使う。
	 *
	 * @param bucket バケット名
	 * @param key    オブジェクトキー
	 * @return 存在する場合はテキストとETagを格納したOptional、存在しない場合はOptional.empty()
	 */
	public Optional<TextWithETag> downloadTextUtf8WithETag(String bucket, String key) {
		GetObjectRequest req = GetObjectRequest.builder()
				.bucket(bucket)
				.key(key)
				.build();
		try (ResponseInputStream<GetObjectResponse> in = s3.getObject(req);
				BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
			String etag = in.response().eTag();
			String text = br.lines().collect(Collectors.joining("\n"));
			return Optional.of(new TextWithETag(text, etag));
		} catch (NoSuchKeyException e) {
			return Optional.empty();
		} catch (IOException e) {
			throw new RuntimeException("S3 text download failed. bucket=" + bucket + ", key=" + key, e);
		}
	}

	/**
	 * If-Match(またはIf-None-Match)による条件付き書き込み。
	 *
	 * <p>expectedETagが指定されている場合、S3上の現在のETagがexpectedETagと一致するときのみ
	 * 書き込みを行う(If-Match)。他プロセスが読み取り後に先に書き込んでETagが変わっていた場合は
	 * 412 Precondition Failed として{@link S3Exception}がスローされる。
	 *
	 * <p>expectedETagがnullの場合は「まだオブジェクトが存在しないはず」という前提で
	 * If-None-Match: * を付与する。もし他プロセスが先に同じキーへ新規作成していた場合も
	 * 同様に412が返る。
	 *
	 * <p><b>注意:</b> If-Match/If-None-Matchを使った条件付きPUTはS3の比較的新しい機能
	 * (Conditional Writes)であり、AWS SDK for Java v2 側もこれに対応したバージョン
	 * (2.26系以降が目安)である必要がある。{@code PutObjectRequest.Builder} に
	 * {@code ifMatch}/{@code ifNoneMatch} メソッドが無い場合はSDKのバージョンアップが必要。
	 *
	 * @param bucket       バケット名
	 * @param key          オブジェクトキー
	 * @param content      書き込む内容
	 * @param expectedETag 読み取り時点のETag。nullの場合は新規作成(If-None-Match: *)として扱う
	 * @throws S3Exception ETagが一致しない場合(412 Precondition Failed)や、その他のS3エラー
	 */
	public void putTextConditional(String bucket, String key, String content, String expectedETag) {
		PutObjectRequest.Builder builder = PutObjectRequest.builder()
				.bucket(bucket)
				.key(key)
				.contentType("application/json; charset=UTF-8");
		if (expectedETag != null) {
			builder.ifMatch(expectedETag);
		} else {
			builder.ifNoneMatch("*");
		}
		s3.putObject(builder.build(), RequestBody.fromString(content, StandardCharsets.UTF_8));
	}

	/**
	 * 例外がS3の条件付き書き込み失敗(412 Precondition Failed)によるものかどうかを判定する。
	 * {@link #putTextConditional(String, String, String, String)} のIf-Match/If-None-Match
	 * 不一致時にこの例外を判別し、リトライすべきかどうかの判断に使う。
	 *
	 * @param e 判定対象の例外
	 * @return 412 Precondition Failedであればtrue
	 */
	public boolean isPreconditionFailed(Exception e) {
		if (e instanceof S3Exception) {
			return ((S3Exception) e).statusCode() == 412;
		}
		return false;
	}

	/**
	 * S3オブジェクトのテキスト内容とETagを保持する単純な値クラス。
	 */
	public static final class TextWithETag {
		private final String text;
		private final String eTag;

		public TextWithETag(String text, String eTag) {
			this.text = text;
			this.eTag = eTag;
		}

		public String getText() {
			return text;
		}

		public String getETag() {
			return eTag;
		}
	}
}
