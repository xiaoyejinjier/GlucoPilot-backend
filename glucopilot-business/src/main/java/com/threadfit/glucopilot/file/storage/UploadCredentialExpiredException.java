package com.threadfit.glucopilot.file.storage;

/**
 * 一次性上传凭证不存在或已过期（含 token 已被消费过）。
 *
 * <p>为什么要单独一个异常类型：以前这两种情况都扔 {@link IllegalArgumentException}，控制器统一回 400 空体，
 * 前端无法区分「换张凭证重试」和「文件本身有问题」——前者自动重取凭证就能过，后者重试多少次都一样。
 * 现在它映射 410，前端据此自动换凭证重传一次。</p>
 */
public class UploadCredentialExpiredException extends RuntimeException {

    public UploadCredentialExpiredException(String message) {
        super(message);
    }
}
