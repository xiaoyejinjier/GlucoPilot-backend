package com.threadfit.glucopilot.file.storage;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.enums.CodeEnum.MediaBizType;
import com.threadfit.glucopilot.common.enums.CodeEnum.StorageProvider;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.file.config.StorageProperties;
import com.threadfit.glucopilot.file.vo.FileVos.UploadCredential;
import org.apache.commons.io.input.BoundedInputStream;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** 本地磁盘存储（仅开发）：仍走“凭证 → PUT → 登记”，PUT 请求由当前后端接收。 */
@Service
@ConditionalOnProperty(prefix = "glucopilot.storage", name = "provider", havingValue = "local")
public class LocalObjectStorageService implements ObjectStorageService {

    private final Path root;
    // token → 待上传信息：一次性、5 分钟过期；只存内存，生产不会创建这个 Bean
    private final ConcurrentMap<String, PendingUpload> pendingUploads = new ConcurrentHashMap<>();

    public LocalObjectStorageService(StorageProperties properties) {
        this.root = Path.of(properties.getLocalDir()).toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new IllegalStateException("无法创建本地上传目录：" + root, e);
        }
    }

    @Override
    public UploadCredential createUploadCredential(MediaBizType bizType, String ext, long sizeBytes, Long userId) {
        Instant now = Instant.now();
        // 先清理过期凭证，防止长期运行后 Map 无限增长
        pendingUploads.entrySet().removeIf(entry -> entry.getValue().expiresAt().isBefore(now));
        String storageKey = buildStorageKey(bizType, ext, userId);
        String token = UUID.randomUUID().toString().replace("-", "");
        pendingUploads.put(token, new PendingUpload(
                storageKey, sizeBytes, now.plusSeconds(EXPIRE_SECONDS)));
        // 上传地址指向当前后端，免去开发环境安装 MinIO
        String uploadUrl = ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/api/v1/media-files/local-uploads/{token}")
                .buildAndExpand(token)
                .toUriString();
        return UploadCredential.builder()
                .uploadUrl(uploadUrl)
                .storageKey(storageKey)
                .expireIn((long) EXPIRE_SECONDS)
                .build();
    }

    /**
     * 消费一次性凭证并落盘；成功或失败后 token 均不能再次使用。
     * <p>先校验凭证再读请求体；先写临时文件再原子移动，目标 key 不会出现半截文件。
     */
    public void acceptUpload(String token, InputStream body, long contentLength) {
        // remove 即消费：无论本次成功与否，token 都不能再次使用
        PendingUpload pending = pendingUploads.remove(token);
        if (pending == null || pending.expiresAt().isBefore(Instant.now())) {
            throw new IllegalArgumentException("上传凭证不存在或已过期");
        }
        // 长度先校验，避免把超大请求体完整写入磁盘
        if (contentLength >= 0 && contentLength != pending.sizeBytes()) {
            throw new IllegalArgumentException("上传文件大小与凭证不一致");
        }
        Path target = resolvePath(pending.storageKey());
        Path temp = null;
        try {
            Files.createDirectories(target.getParent());
            // 先写同目录临时文件，成功后原子移动：目标 key 不会出现半截文件
            temp = Files.createTempFile(target.getParent(), "upload-", ".tmp");
            long written = Files.copy(body, temp, StandardCopyOption.REPLACE_EXISTING);
            if (written != pending.sizeBytes()) {
                throw new IllegalArgumentException("上传文件大小与凭证不一致");
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            temp = null;
        } catch (IOException e) {
            throw new IllegalStateException("保存上传文件失败", e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException suppressed) {
                    // 临时文件清理失败不影响失败语义：token 已消费，目标 key 未产生任何对象
                }
            }
        }
    }

    @Override
    public void putObject(String storageKey, byte[] content, String contentType) {
        Path target = resolvePath(storageKey);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, content, java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,
                    java.nio.file.StandardOpenOption.WRITE);
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "本地上传目录写入失败：" + target, e);
        }
    }

    @Override
    public String resolvePublicUrl(String storageKey) {
        // 开发环境没有公网对象地址，改由本后端代理读取，前端可直接预览
        return ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/api/v1/media-files/local-objects")
                .queryParam("key", storageKey)
                .build()
                .encode()
                .toUriString();
    }

    @Override
    public boolean objectExists(String storageKey) {
        return Files.isRegularFile(resolvePath(storageKey));
    }

    @Override
    public byte[] getObject(String storageKey) {
        try {
            return Files.readAllBytes(resolvePath(storageKey));
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "读取文件失败");
        }
    }

    @Override
    public long objectSize(String storageKey) {
        try {
            return Files.size(resolvePath(storageKey));
        } catch (NoSuchFileException e) {
            throw new BizException(ErrorCode.NOT_FOUND, "文件不存在");
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "读取文件失败");
        }
    }

    @Override
    public InputStream openObject(String storageKey, long offset, long length) {
        try {
            FileInputStream file = new FileInputStream(resolvePath(storageKey).toFile());
            file.getChannel().position(offset);
            return BoundedInputStream.builder()
                    .setInputStream(new BufferedInputStream(file))
                    .setMaxCount(length)
                    .setPropagateClose(true)
                    .get();
        } catch (FileNotFoundException e) {
            throw new BizException(ErrorCode.NOT_FOUND, "文件不存在");
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "读取文件失败");
        }
    }

    @Override
    public void deleteObject(String storageKey) {
        try {
            Files.deleteIfExists(resolvePath(storageKey));
        } catch (IOException e) {
            throw new BizException(ErrorCode.INTERNAL_ERROR, "删除文件失败");
        }
    }

    /** Newly introduced article drafts must never bypass article visibility via the local preview route. */
    public byte[] getPublicObject(String storageKey) {
        Path relative=root.relativize(resolvePath(storageKey));
        // 7/8是文章草稿，9/10是私有问诊和医院单据，必须经对应业务的鉴权读取。
        if(relative.getNameCount()==0 || java.util.Set.of("7","8","9","10").contains(relative.getName(0).toString())) {
            throw new BizException(ErrorCode.NOT_FOUND,"图片不存在或不可公开查看");
        }
        return getObject(storageKey);
    }

    @Override
    public StorageProvider provider() {
        // 本地存储只用于开发，沿用 MinIO 的开发存储枚举值，避免扩展生产数据库枚举。
        return StorageProvider.MINIO;
    }

    @Override
    public String bucket() {
        // 开发文件没有实际对象存储桶，使用逻辑命名空间兼容媒体登记接口。
        return "local";
    }

    private Path resolvePath(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            throw new IllegalArgumentException("storageKey 不能为空");
        }
        Path target = root.resolve(storageKey).normalize();
        // normalize 之后仍必须以 root 开头，否则 ../ 可以跳出上传目录
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException("非法 storageKey");
        }
        return target;
    }

    private record PendingUpload(String storageKey, long sizeBytes, Instant expiresAt) {
    }
}
