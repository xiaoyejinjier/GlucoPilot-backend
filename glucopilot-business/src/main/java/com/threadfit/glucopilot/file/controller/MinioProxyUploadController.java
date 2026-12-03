package com.threadfit.glucopilot.file.controller;

import com.threadfit.glucopilot.file.storage.MinioObjectStorageService;
import com.threadfit.glucopilot.file.storage.UploadCredentialExpiredException;
import com.threadfit.glucopilot.file.storage.UploadSizeMismatchException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * provider=minio 时的同源一次性上传入口（浏览器 PUT 到后端，再写入 MinIO）。
 * 避免依赖桶 CORS（部分第三方 MinIO 镜像不支持 CORS API）。
 *
 * <p><b>错误语义</b>（2026-12-03 起）：三种失败必须让前端能区分开，因为处置方式完全不同——</p>
 * <ul>
 *   <li>{@code 410} 凭证不存在/已过期/已被消费：重新取一张凭证再整份重传即可；</li>
 *   <li>{@code 422} 实际字节数与声明不符：说明文件被换过或传输被截断，要提示用户确认文件；</li>
 *   <li>{@code 500} 存储写入失败（{@link com.threadfit.glucopilot.common.exception.BizException} 透传）：重试有意义的运维故障。</li>
 * </ul>
 * <p>此前三种都回 400 空体，前端无法回答「该重试还是该改文件」——这是本轮要修的核心问题。
 * 返回体统一为 {@code {"message": "..."}}（422 额外带 declared/actual），成功仍是 204 无体，
 * 老调用方（餐食、头像、语音）行为不变。</p>
 */
@RestController
@RequestMapping("/api/v1/media-files")
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "glucopilot.storage", name = "provider", havingValue = "minio")
public class MinioProxyUploadController {

    private final MinioObjectStorageService storageService;

    /**
     * 请求体流式写入 MinIO，避免 100MB 视频整段进堆内存。
     * <p>存储写失败由 acceptUpload 统一包成 {@code BizException(INTERNAL_ERROR)}，
     * 经全局异常处理器回 500 + 友好文案，本控制器不单独捕获（避免裸 500 丢失错误信息）。
     */
    @PutMapping(value = "/minio-uploads/{token}", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<Map<String, Object>> upload(@PathVariable String token, HttpServletRequest request) {
        try {
            storageService.acceptUpload(token, request.getInputStream(), request.getContentLengthLong());
            return ResponseEntity.noContent().build();
        } catch (UploadCredentialExpiredException e) {
            return body(HttpStatus.GONE, e.getMessage());
        } catch (UploadSizeMismatchException e) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("message", e.getMessage());
            payload.put("declared", e.declared());
            payload.put("actual", e.actual());
            return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(payload);
        } catch (IllegalArgumentException e) {
            // 兜底：仍有未归类的参数问题，保持旧语义
            return body(HttpStatus.BAD_REQUEST, e.getMessage() == null ? "上传参数不正确" : e.getMessage());
        } catch (IOException e) {
            // 客户端断流（关页面、切网络）：请求体没读完，重传即可
            return body(HttpStatus.BAD_REQUEST, "读取上传内容失败，请重试");
        }
    }

    private static ResponseEntity<Map<String, Object>> body(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message));
    }
}
