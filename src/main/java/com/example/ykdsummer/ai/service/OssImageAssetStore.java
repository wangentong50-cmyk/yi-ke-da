package com.example.ykdsummer.ai.service;

import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.model.OSSObject;
import com.aliyun.oss.model.OSSObjectSummary;
import com.aliyun.oss.model.ObjectListing;
import com.aliyun.oss.model.ListObjectsRequest;
import com.aliyun.oss.model.ObjectMetadata;
import com.example.ykdsummer.ai.config.OssImageProperties;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.annotation.PreDestroy;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.Duration;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * 生产图片资产仓库。
 *
 * <p>图片字节、版本元数据和当前指针都保存到私有 OSS 对象；本机仅保留极短的当前指针缓存。
 * {@link StoredImage#file()} 在这里代表 OSS object key，不代表可直接读取的本地文件。所有读取必须
 * 通过 {@link #readBytes(StoredImage)}，改图则通过 {@link #signedReadUrl(StoredImage)} 取得短时 URL。</p>
 */
@Service
@ConditionalOnProperty(prefix = "oss.image", name = "enabled", havingValue = "true")
public class OssImageAssetStore extends LocalImageAssetStore {
    private static final String CURRENT_FILE = "current-image.properties";

    private final OssImageProperties properties;
    private final Cache<String, StoredImage> currentCache = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofHours(2))
            .build();
    private volatile OSS client;

    @org.springframework.beans.factory.annotation.Autowired
    public OssImageAssetStore(OssImageProperties properties) {
        this.properties = properties;
    }

    /** 测试构造器：传入本地/模拟 OSS 客户端，不需要任何真实凭证。 */
    OssImageAssetStore(OssImageProperties properties, OSS client) {
        this.properties = properties;
        this.client = client;
    }

    /** 测试构造器：允许隔离本地回退目录，避免测试写入工作区。 */
    OssImageAssetStore(OssImageProperties properties, OSS client, Path localRoot) {
        super(localRoot);
        this.properties = properties;
        this.client = client;
    }

    @Override
    public StoredImage save(String userId, String prompt, byte[] bytes, String remoteUrl) {
        return saveGenerated(userId, prompt, bytes, remoteUrl);
    }

    @Override
    public StoredImage saveGenerated(String userId, String prompt, byte[] bytes, String remoteUrl) {
        if (useLocalFallback()) return super.saveGenerated(userId, prompt, bytes, remoteUrl);
        return saveNew(userId, "generated", prompt, bytes, remoteUrl, "image/png");
    }
    @Override
    public StoredImage saveGeneratedDetached(String userId,String prompt,byte[] bytes,String remoteUrl){
        if(useLocalFallback())return super.saveGeneratedDetached(userId,prompt,bytes,remoteUrl);
        return saveNew(userId,"generated",prompt,bytes,remoteUrl,"image/png",false);
    }
    @Override public StoredImage saveGeneratedDetached(String userId,String prompt,byte[] bytes,String remoteUrl,String mediaType){
        if(useLocalFallback())return super.saveGeneratedDetached(userId,prompt,bytes,remoteUrl,mediaType);
        return saveNew(userId,"generated",prompt,bytes,remoteUrl,mediaType,false);
    }

    @Override
    public StoredImage saveIncoming(String userId, String prompt, byte[] bytes, String mediaType) {
        if (useLocalFallback()) return super.saveIncoming(userId, prompt, bytes, mediaType);
        return saveNew(userId, "uploaded", prompt, bytes, null, mediaType);
    }

    @Override
    public StoredImage saveIncomingIdempotent(
            String userId, String prompt, byte[] bytes, String mediaType, String operationKey
    ) {
        return saveIncomingIdempotent(userId,prompt,bytes,mediaType,operationKey,true);
    }
    @Override
    public StoredImage saveIncomingIdempotent(String userId,String prompt,byte[] bytes,String mediaType,String operationKey,boolean selectCurrent){
        if (useLocalFallback()) {
            return super.saveIncomingIdempotent(userId, prompt, bytes, mediaType, operationKey,selectCurrent);
        }
        if (userId == null || userId.isBlank() || operationKey == null || operationKey.isBlank()
                || bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("user, operation key and image bytes are required");
        }
        String contentHash = LocalImageAssetStore.sha256(bytes);
        String identity = safeUser(userId) + "\\n" + operationKey + "\\n" + contentHash;
        String assetId = "img_" + LocalImageAssetStore.sha256(identity.getBytes(StandardCharsets.UTF_8)).substring(0, 12);
        Optional<StoredImage> existing = find(userId, assetId, 1);
        if (existing.isPresent()) {
            StoredImage stored = existing.orElseThrow();
            if ("uploaded".equalsIgnoreCase(stored.source()) && contentHash.equals(stored.contentHash())) {
                return stored;
            }
            throw new IllegalStateException("Stable incoming image identity conflicts with stored content");
        }
        ImageMetadata metadata = new ImageMetadata(assetId, safeMediaType(mediaType), "uploaded",
                metadataKey(userId, assetId), new Properties());
        return saveVersion(userId, metadata, prompt, bytes, null, mediaType, "uploaded",selectCurrent);
    }

    @Override
    public StoredImage saveRevision(String userId, String assetId, String prompt, byte[] bytes, String remoteUrl) {
        if (useLocalFallback()) return super.saveRevision(userId, assetId, prompt, bytes, remoteUrl);
        ImageMetadata metadata = metadata(userId, assetId)
                .orElseThrow(() -> new IllegalArgumentException("找不到图片资源：" + assetId));
        return saveVersion(userId, metadata, prompt, bytes, remoteUrl, metadata.mediaType(), "generated-revision");
    }

    @Override
    public StoredImage restore(String userId, String assetId, int targetVersion) {
        if (useLocalFallback()) return super.restore(userId, assetId, targetVersion);
        ImageMetadata metadata = metadata(userId, assetId)
                .orElseThrow(() -> new IllegalArgumentException("找不到图片资源：" + assetId));
        VersionMetadata target = metadata.version(targetVersion)
                .orElseThrow(() -> new IllegalArgumentException("找不到图片版本：" + assetId + " v" + targetVersion));
        StoredImage original = target.toStored(assetId, metadata.mediaType());
        StoredImage restored = saveVersion(userId, metadata, "恢复自 v" + targetVersion + "：" + original.prompt(), readBytes(original),
                null, metadata.mediaType(), "restored");
        return target.tags().isBlank() ? restored : annotate(userId, assetId, target.tags()).orElse(restored);
    }

    @Override
    public Optional<StoredImage> current(String userId) {
        if (useLocalFallback()) return super.current(userId);
        String userKey = safeUser(userId);
        StoredImage cached = currentCache.getIfPresent(userKey);
        if (cached != null) return Optional.of(cached);
        Optional<Properties> pointer = readProperties(currentKey(userId));
        if (pointer.isEmpty()) return Optional.empty();
        String assetId = pointer.get().getProperty("assetId", "");
        int version = integer(pointer.get(), "version", 0);
        return find(userId, assetId, version).map(value -> {
            currentCache.put(userKey, value);
            return value;
        });
    }

    @Override
    public Optional<StoredImage> selectCurrent(String userId, String assetId, int version) {
        if (useLocalFallback()) return super.selectCurrent(userId, assetId, version);
        StoredImage cached = currentCache.getIfPresent(safeUser(userId));
        if (cached != null && cached.assetId().equals(assetId) && cached.version() == version) {
            setCurrent(userId, cached);
            return Optional.of(cached);
        }
        return find(userId, assetId, version).map(found -> {
            setCurrent(userId, found);
            return found;
        });
    }

    @Override
    public boolean clearCurrent(String userId) {
        if (useLocalFallback()) return super.clearCurrent(userId);
        currentCache.invalidate(safeUser(userId));
        String key = currentKey(userId);
        if (!exists(key)) return false;
        client().deleteObject(properties.getBucketName(), key);
        return true;
    }

    @Override
    public Optional<StoredImage> find(String userId, String assetId, int version) {
        if (useLocalFallback()) return super.find(userId, assetId, version);
        if (!validAssetId(assetId) || version < 1) return Optional.empty();
        return metadata(userId, assetId).flatMap(metadata -> metadata.version(version)
                .map(value -> value.toStored(assetId, metadata.mediaType())));
    }

    @Override
    public Optional<StoredImage> latest(String userId, String assetId) {
        if (useLocalFallback()) return super.latest(userId, assetId);
        return metadata(userId, assetId).flatMap(ImageMetadata::latest);
    }

    @Override
    public List<StoredImage> versions(String userId, String assetId) {
        if (useLocalFallback()) return super.versions(userId, assetId);
        return metadata(userId, assetId).map(metadata -> {
            int latest = integer(metadata.properties(), "latestVersion", 0);
            return java.util.stream.IntStream.rangeClosed(1, latest)
                    .mapToObj(metadata::version)
                    .flatMap(Optional::stream)
                    .map(version -> version.toStored(assetId, metadata.mediaType()))
                    .toList();
        }).orElseGet(List::of);
    }

    @Override
    public Optional<StoredImage> annotate(String userId, String assetId, String visualSummary) {
        if (useLocalFallback()) return super.annotate(userId, assetId, visualSummary);
        return metadata(userId, assetId).flatMap(metadata -> {
            int version = integer(metadata.properties(), "latestVersion", 0);
            return annotate(userId, assetId, version, visualSummary);
        });
    }

    /** Saves a visual fact on the exact version that was inspected. */
    @Override
    public Optional<StoredImage> annotate(
            String userId, String assetId, int version, String visualSummary
    ) {
        if (useLocalFallback()) return super.annotate(userId, assetId, version, visualSummary);
        if (version < 1) return Optional.empty();
        return metadata(userId, assetId).flatMap(metadata -> {
            if (metadata.version(version).isEmpty()) return Optional.empty();
            Properties changed = metadata.copy();
            changed.setProperty("v" + version + ".tags", safe(visualSummary));
            String contentHash = LocalImageAssetStore.visualContentHash(visualSummary);
            if (!contentHash.isBlank()) changed.setProperty("v" + version + ".sha256", contentHash);
            writeProperties(metadata.metadataKey(), changed);
            StoredImage result = new ImageMetadata(metadata.assetId(), metadata.mediaType(), metadata.source(),
                    metadata.metadataKey(), changed).version(version).orElseThrow()
                    .toStored(metadata.assetId(), metadata.mediaType());
            current(userId).filter(value -> value.assetId().equals(assetId) && value.version() == version)
                    .ifPresent(ignored -> currentCache.put(safeUser(userId), result));
            return Optional.of(result);
        });
    }

    @Override
    public boolean markTemporaryVersion(String userId, StoredImage image, Instant expiresAt) {
        if (useLocalFallback()) return super.markTemporaryVersion(userId, image, expiresAt);
        if (image == null || expiresAt == null || !"uploaded".equalsIgnoreCase(image.source())) return false;
        Optional<ImageMetadata> found = metadata(userId, image.assetId());
        if (found.isEmpty()) return false;
        ImageMetadata metadata = found.get();
        if (metadata.version(image.version()).isEmpty()) return false;
        Properties changed = metadata.copy();
        changed.setProperty("v" + image.version() + ".temporaryExpiresAt", expiresAt.toString());
        writeProperties(metadata.metadataKey(), changed);
        return true;
    }

    @Override
    public boolean deleteTemporaryVersion(String userId, String assetId, int version, Instant now) {
        if (useLocalFallback()) return super.deleteTemporaryVersion(userId, assetId, version, now);
        if (!validAssetId(assetId) || version < 1 || now == null) return false;
        Optional<ImageMetadata> found = metadata(userId, assetId);
        if (found.isEmpty()) return true;
        ImageMetadata metadata = found.get();
        String expiresAt = metadata.properties().getProperty("v" + version + ".temporaryExpiresAt", "");
        String source = metadata.properties().getProperty("v" + version + ".source", metadata.source());
        if (!"uploaded".equalsIgnoreCase(source) || expiresAt.isBlank()) return false;
        try {
            if (Instant.parse(expiresAt).isAfter(now)) return false;
        } catch (RuntimeException invalid) {
            return false;
        }
        return deleteVersion(userId, assetId, version);
    }

    @Override
    public boolean deleteVersion(String userId, String assetId, int version) {
        if (useLocalFallback()) return super.deleteVersion(userId, assetId, version);
        if (!validAssetId(assetId) || version < 1) return false;
        Optional<ImageMetadata> found = metadata(userId, assetId);
        if (found.isEmpty()) return true;
        ImageMetadata metadata = found.get();
        Optional<VersionMetadata> target = metadata.version(version);
        if (target.isEmpty()) return true;
        client().deleteObject(properties.getBucketName(), target.get().key());
        Properties changed = metadata.copy();
        String prefix = "v" + version + ".";
        changed.stringPropertyNames().stream().filter(name -> name.startsWith(prefix))
                .toList().forEach(changed::remove);
        int previousLatest = integer(changed, "latestVersion", 0);
        int latest = java.util.stream.IntStream.rangeClosed(1, previousLatest)
                .filter(candidate -> new ImageMetadata(metadata.assetId(), metadata.mediaType(),
                        metadata.source(), metadata.metadataKey(), changed).version(candidate).isPresent())
                .max().orElse(0);
        currentCache.invalidate(safeUser(userId));
        if (latest == 0) {
            client().deleteObject(properties.getBucketName(), metadata.metadataKey());
        } else {
            changed.setProperty("latestVersion", Integer.toString(latest));
            writeProperties(metadata.metadataKey(), changed);
        }
        clearCurrentIfMatches(userId, assetId, version);
        return true;
    }

    private void clearCurrentIfMatches(String userId, String assetId, int version) {
        String key = currentKey(userId);
        Optional<Properties> pointer = readProperties(key);
        if (pointer.isPresent() && assetId.equals(pointer.get().getProperty("assetId"))
                && integer(pointer.get(), "version", 0) == version) {
            client().deleteObject(properties.getBucketName(), key);
        }
    }

    @Override
    public List<StoredImage> recent(String userId, int limit) {
        if (useLocalFallback()) return super.recent(userId, limit);
        Map<String, StoredImage> imagesByAsset = new LinkedHashMap<>();
        // Prefer the collision-resistant namespace, but keep uploads written by older
        // releases discoverable after a restart. Known-asset reads already support the
        // legacy path; recent-image recovery must enumerate it as well.
        collectRecent(userPrefix(userId), imagesByAsset);
        String legacyPrefix = normalizedPrefix() + "/"
                + Integer.toHexString(userId == null ? 0 : userId.hashCode()) + "/";
        if (!legacyPrefix.equals(userPrefix(userId))) {
            collectRecent(legacyPrefix, imagesByAsset);
        }
        return imagesByAsset.values().stream()
                .sorted(Comparator.comparing(StoredImage::createdAt).reversed())
                .limit(Math.max(1, Math.min(limit, 500)))
                .toList();
    }

    private void collectRecent(String prefix, Map<String, StoredImage> imagesByAsset) {
        String marker = null;
        do {
            ObjectListing listing = client().listObjects(new ListObjectsRequest(properties.getBucketName())
                    .withPrefix(prefix).withMarker(marker).withMaxKeys(1000));
            listing.getObjectSummaries().stream()
                .map(OSSObjectSummary::getKey)
                .filter(key -> key.endsWith("/metadata.properties"))
                .map(this::readProperties)
                .flatMap(Optional::stream)
                .map(this::latestFromProperties)
                .flatMap(Optional::stream)
                .forEach(image -> imagesByAsset.putIfAbsent(image.assetId(), image));
            if (!listing.isTruncated()) break;
            String next = listing.getNextMarker();
            if (next == null || next.isBlank() || (marker != null && next.compareTo(marker) <= 0)) {
                throw new IllegalStateException("OSS image listing did not advance its pagination marker");
            }
            marker = next;
        } while (true);
    }

    /** Idempotently copies a local image version into OSS while preserving its existing identity and history. */
    public StoredImage importLegacy(String userId, StoredImage legacy, byte[] bytes) {
        if (useLocalFallback()) throw new IllegalStateException("图片 OSS 未配置，不能迁移本地资产");
        if (legacy == null || !validAssetId(legacy.assetId())) throw new IllegalArgumentException("图片资源 ID 无效");
        Optional<ImageMetadata> existing = metadata(userId, legacy.assetId());
        if (existing.flatMap(value -> value.version(legacy.version())).isPresent()) {
            ImageMetadata current = existing.orElseThrow();
            return current.version(legacy.version())
                    .map(value -> value.toStored(legacy.assetId(), current.mediaType())).orElseThrow();
        }
        int latest = existing.map(value -> integer(value.properties(), "latestVersion", 0)).orElse(0);
        if (legacy.version() != latest + 1) {
            throw new IllegalStateException("本地图片版本不连续，无法安全迁移：" + legacy.assetId());
        }
        ImageMetadata metadata = existing.orElse(new ImageMetadata(legacy.assetId(), safeMediaType(legacy.mediaType()), legacy.source(),
                metadataKey(userId, legacy.assetId()), new Properties()));
        String key = imageKey(userId, legacy.assetId(), legacy.version(), legacy.mediaType());
        putBytes(key, bytes, safeMediaType(legacy.mediaType()));
        Properties changed = metadata.copy();
        changed.setProperty("assetId", legacy.assetId());
        changed.setProperty("mediaType", safeMediaType(legacy.mediaType()));
        changed.setProperty("source", safe(legacy.source()));
        changed.setProperty("latestVersion", Integer.toString(legacy.version()));
        changed.setProperty("v" + legacy.version() + ".key", key);
        changed.setProperty("v" + legacy.version() + ".prompt", safe(legacy.prompt()));
        changed.setProperty("v" + legacy.version() + ".tags", safe(legacy.tags()));
        changed.setProperty("v" + legacy.version() + ".source", safe(legacy.source()));
        changed.setProperty("v" + legacy.version() + ".remoteUrl", safe(legacy.remoteUrl()));
        changed.setProperty("v" + legacy.version() + ".createdAt", legacy.createdAt().toString());
        writeProperties(metadata.metadataKey(), changed);
        ImageMetadata migrated = new ImageMetadata(legacy.assetId(), safeMediaType(legacy.mediaType()), legacy.source(),
                metadata.metadataKey(), changed);
        return migrated.version(legacy.version())
                .map(value -> value.toStored(legacy.assetId(), migrated.mediaType())).orElseThrow();
    }

    @Override
    public byte[] readBytes(StoredImage image) {
        if (useLocalFallback()) return super.readBytes(image);
        String key = image.file().toString().replace('\\', '/');
        try (OSSObject object = client().getObject(properties.getBucketName(), key);
             InputStream input = object.getObjectContent()) {
            return input.readAllBytes();
        } catch (IOException exception) {
            throw new IllegalStateException("无法读取 OSS 图片资源", exception);
        }
    }

    /** 为异步图片网关签发只读、短时 URL；不把桶设为公开访问。 */
    @Override
    public String signedReadUrl(StoredImage image) {
        if (useLocalFallback()) return super.signedReadUrl(image);
        String key = image.file().toString().replace('\\', '/');
        Date expiration = Date.from(Instant.now().plus(properties.getSignedUrlTtl()));
        return client().generatePresignedUrl(properties.getBucketName(), key, expiration).toExternalForm();
    }

    private StoredImage saveNew(String userId, String source, String prompt, byte[] bytes, String remoteUrl, String mediaType) {
        return saveNew(userId,source,prompt,bytes,remoteUrl,mediaType,true);
    }
    private StoredImage saveNew(String userId,String source,String prompt,byte[] bytes,String remoteUrl,String mediaType,boolean selectCurrent){
        String assetId = "img_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        return saveVersion(userId, new ImageMetadata(assetId, safeMediaType(mediaType), source,
                        metadataKey(userId, assetId), new Properties()),
                prompt, bytes, remoteUrl, mediaType, source,selectCurrent);
    }

    private StoredImage saveVersion(String userId, ImageMetadata metadata, String prompt, byte[] bytes,
                                    String remoteUrl, String mediaType, String source) {
        return saveVersion(userId,metadata,prompt,bytes,remoteUrl,mediaType,source,true);
    }
    private StoredImage saveVersion(String userId,ImageMetadata metadata,String prompt,byte[] bytes,String remoteUrl,String mediaType,String source,boolean selectCurrent){
        if (bytes == null || bytes.length == 0) throw new IllegalArgumentException("图片内容不能为空");
        int version = integer(metadata.properties(), "latestVersion", 0) + 1;
        String key = imageKey(userId, metadata.assetId(), version, mediaType);
        putBytes(key, bytes, safeMediaType(mediaType));

        Properties changed = metadata.copy();
        changed.setProperty("assetId", metadata.assetId());
        changed.setProperty("mediaType", safeMediaType(mediaType));
        changed.setProperty("source", source == null ? "unknown" : source);
        changed.setProperty("latestVersion", Integer.toString(version));
        changed.setProperty("v" + version + ".key", key);
        changed.setProperty("v" + version + ".prompt", safe(prompt));
        changed.setProperty("v" + version + ".tags", "");
        changed.setProperty("v" + version + ".source", source == null ? "unknown" : source);
        changed.setProperty("v" + version + ".remoteUrl", safe(remoteUrl));
        changed.setProperty("v" + version + ".createdAt", Instant.now().toString());
        changed.setProperty("v" + version + ".sha256", LocalImageAssetStore.sha256(bytes));
        writeProperties(metadata.metadataKey(), changed);

        StoredImage saved = new StoredImage(metadata.assetId(), version, Path.of(key), safe(prompt), safe(remoteUrl),
                Instant.parse(changed.getProperty("v" + version + ".createdAt")), safeMediaType(mediaType), source, "",
                changed.getProperty("v" + version + ".sha256"));
        if(selectCurrent)setCurrent(userId, saved);
        return saved;
    }

    private Optional<ImageMetadata> metadata(String userId, String assetId) {
        if (!validAssetId(assetId)) return Optional.empty();
        for (String metadataKey : List.of(metadataKey(userId, assetId), legacyMetadataKey(userId, assetId))) {
            Optional<Properties> properties = readProperties(metadataKey)
                    .filter(props -> assetId.equals(props.getProperty("assetId")));
            if (properties.isPresent()) {
                Properties props = properties.orElseThrow();
                return Optional.of(new ImageMetadata(assetId, props.getProperty("mediaType", "image/png"),
                        props.getProperty("source", "unknown"), metadataKey, props));
            }
        }
        return Optional.empty();
    }

    private Optional<StoredImage> latestFromProperties(Properties properties) {
        String assetId = properties.getProperty("assetId", "");
        if (!validAssetId(assetId)) return Optional.empty();
        String mediaType = properties.getProperty("mediaType", "image/png");
        return new ImageMetadata(assetId, mediaType, properties.getProperty("source", "unknown"), "", properties).latest();
    }

    private void setCurrent(String userId, StoredImage image) {
        Properties pointer = new Properties();
        pointer.setProperty("assetId", image.assetId());
        pointer.setProperty("version", Integer.toString(image.version()));
        writeProperties(currentKey(userId), pointer);
        currentCache.put(safeUser(userId), image);
    }

    private Optional<Properties> readProperties(String key) {
        if (!exists(key)) return Optional.empty();
        try (OSSObject object = client().getObject(properties.getBucketName(), key);
             InputStream input = object.getObjectContent()) {
            Properties value = new Properties();
            value.load(input);
            return Optional.of(value);
        } catch (IOException exception) {
            throw new IllegalStateException("无法读取 OSS 图片索引", exception);
        }
    }

    private void writeProperties(String key, Properties values) {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            values.store(output, "iLink image asset index");
            putBytes(key, output.toByteArray(), "text/plain; charset=utf-8");
        } catch (IOException exception) {
            throw new IllegalStateException("无法写入 OSS 图片索引", exception);
        }
    }

    private void putBytes(String key, byte[] bytes, String contentType) {
        ObjectMetadata metadata = new ObjectMetadata();
        metadata.setContentLength(bytes.length);
        metadata.setContentType(contentType);
        client().putObject(properties.getBucketName(), key, new ByteArrayInputStream(bytes), metadata);
    }

    private boolean exists(String key) { return client().doesObjectExist(properties.getBucketName(), key); }

    private OSS client() {
        OSS current = client;
        if (current != null) return current;
        if (!properties.isConfigured()) {
            throw new IllegalStateException("图片 OSS 未配置，请设置 ALIOSS_ENDPOINT、ALIOSS_ACCESS_KEY_ID、ALIOSS_ACCESS_KEY_SECRET 和 ALIOSS_BUCKET_NAME");
        }
        synchronized (this) {
            if (client == null) {
                client = new OSSClientBuilder().build(properties.getEndpoint(), properties.getAccessKeyId(), properties.getAccessKeySecret());
            }
            return client;
        }
    }

    private boolean useLocalFallback() {
        return !properties.isConfigured();
    }

    /** Production startup probe: ensure this process can both write and read the private bucket. */
    public void verifyReadWrite() {
        if (!properties.isConfigured()) {
            throw new IllegalStateException("图片 OSS 未完整配置，生产环境不能回退本机磁盘");
        }
        String key = normalizedPrefix() + "/health/" + UUID.randomUUID() + ".txt";
        byte[] probe = "ykd-image-store-ready".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        OSS oss = client();
        try {
            oss.putObject(properties.getBucketName(), key, new ByteArrayInputStream(probe));
            try (OSSObject stored = oss.getObject(properties.getBucketName(), key)) {
                if (stored == null || stored.getObjectContent() == null
                        || !java.util.Arrays.equals(probe, stored.getObjectContent().readAllBytes())) {
                    throw new IllegalStateException("图片 OSS 读回校验失败");
                }
            }
        } catch (IOException failure) {
            throw new IllegalStateException("图片 OSS 读回校验失败", failure);
        } finally {
            oss.deleteObject(properties.getBucketName(), key);
        }
    }

    @PreDestroy
    void close() {
        OSS current = client;
        if (current != null) current.shutdown();
    }

    private String userPrefix(String userId) { return normalizedPrefix() + "/" + safeUser(userId) + "/"; }
    private String currentKey(String userId) { return userPrefix(userId) + CURRENT_FILE; }
    private String metadataKey(String userId, String assetId) { return userPrefix(userId) + assetId + "/metadata.properties"; }
    /** Compatibility read path for assets written before opaque SHA-256 namespaces were introduced. */
    private String legacyMetadataKey(String userId, String assetId) {
        return normalizedPrefix() + "/" + Integer.toHexString(userId == null ? 0 : userId.hashCode())
                + "/" + assetId + "/metadata.properties";
    }
    private String imageKey(String userId, String assetId, int version, String mediaType) {
        return userPrefix(userId) + assetId + "/v" + version + "." + extension(mediaType);
    }
    private String normalizedPrefix() {
        String raw = properties.getPrefix() == null ? "ilink-bot/images" : properties.getPrefix().strip();
        return raw.replaceAll("^/+|/+$", "");
    }
    private static String safeUser(String userId) { return OpaqueUserKey.from(userId); }
    private static boolean validAssetId(String value) { return value != null && value.matches("img_[a-zA-Z0-9]{12}"); }
    private static String safeMediaType(String mediaType) {
        return switch (mediaType == null ? "" : mediaType.toLowerCase()) {
            case "image/jpeg", "image/jpg" -> "image/jpeg";
            case "image/webp" -> "image/webp";
            default -> "image/png";
        };
    }
    private static String extension(String mediaType) {
        return switch (safeMediaType(mediaType)) {
            case "image/jpeg" -> "jpg";
            case "image/webp" -> "webp";
            default -> "png";
        };
    }
    private static String safe(String value) { return value == null ? "" : value.replace('\u0000', ' ').strip(); }
    private static int integer(Properties values, String key, int fallback) {
        try { return Integer.parseInt(values.getProperty(key, Integer.toString(fallback))); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private record ImageMetadata(String assetId, String mediaType, String source, String metadataKey, Properties properties) {
        private Properties copy() {
            Properties copy = new Properties();
            copy.putAll(properties);
            return copy;
        }
        private Optional<VersionMetadata> version(int number) {
            String key = properties.getProperty("v" + number + ".key");
            if (key == null || key.isBlank()) return Optional.empty();
            return Optional.of(new VersionMetadata(number, key, properties.getProperty("v" + number + ".prompt", ""),
                    properties.getProperty("v" + number + ".remoteUrl", ""),
                    properties.getProperty("v" + number + ".createdAt", Instant.EPOCH.toString()),
                    properties.getProperty("v" + number + ".tags", ""),
                    properties.getProperty("v" + number + ".source", source),
                    properties.getProperty("v" + number + ".sha256", "")));
        }
        private Optional<StoredImage> latest() { return version(integer(properties, "latestVersion", 0)).map(value -> value.toStored(assetId, mediaType)); }
    }

    private record VersionMetadata(int version, String key, String prompt, String remoteUrl, String createdAt,
                                   String tags, String source, String contentHash) {
        private StoredImage toStored(String assetId, String mediaType) {
            Instant timestamp;
            try { timestamp = Instant.parse(createdAt); } catch (Exception ignored) { timestamp = Instant.EPOCH; }
            return new StoredImage(assetId, version, Path.of(key), prompt, remoteUrl, timestamp, mediaType, source, tags,
                    contentHash);
        }
    }
}
