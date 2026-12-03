package com.threadfit.glucopilot.file.storage;

/**
 * 实际上传的字节数与凭证声明的不一致。
 *
 * <p>典型成因：前端声明的 `sizeBytes` 与实际文件不符（改了文件没重建凭证）、代理层截断、上传被中断。</p>
 *
 * <p>映射 422 而不是 400：请求本身合法，是「内容与承诺不符」，前端要提示用户确认文件、重新取凭证后整份重传。
 * 带上 declared / actual 两个数字，前端能直接显示「声明 1.2 MB，实际 0.8 MB」。</p>
 */
public class UploadSizeMismatchException extends RuntimeException {

    private final long declared;
    private final long actual;

    public UploadSizeMismatchException(String message, long declared, long actual) {
        super(message);
        this.declared = declared;
        this.actual = actual;
    }

    public long declared() {
        return declared;
    }

    public long actual() {
        return actual;
    }
}
