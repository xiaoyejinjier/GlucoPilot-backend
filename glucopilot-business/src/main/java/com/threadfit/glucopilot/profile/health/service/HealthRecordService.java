package com.threadfit.glucopilot.profile.health.service;

import com.threadfit.glucopilot.common.api.ErrorCode;
import com.threadfit.glucopilot.common.api.PageQuery;
import com.threadfit.glucopilot.common.api.PageResult;
import com.threadfit.glucopilot.common.enums.CodeEnum.MediaBizType;
import com.threadfit.glucopilot.common.exception.BizException;
import com.threadfit.glucopilot.file.constant.MediaFileConstant;
import com.threadfit.glucopilot.file.entity.MediaFile;
import com.threadfit.glucopilot.file.service.MediaFileService;
import com.threadfit.glucopilot.file.storage.ObjectStorageService;
import com.threadfit.glucopilot.profile.health.dto.HealthRecordDtos.*;
import com.threadfit.glucopilot.profile.health.entity.HealthRecordRow;
import com.threadfit.glucopilot.profile.health.entity.HospitalRecord;
import com.threadfit.glucopilot.profile.health.mapper.HealthRecordMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class HealthRecordService {
    private final HealthRecordMapper mapper;
    private final MediaFileService media;
    private final ObjectStorageService storage;
    public static final long IMAGE_LIMIT = 5L * 1024 * 1024;

    public PageResult<HealthRecordRow> list(long user, String source, PageQuery page) {
        String filter = source == null || source.isBlank() ? "ALL" : source;
        if (!Set.of("ALL", "MINI", "HOSPITAL").contains(filter))
            throw new BizException(ErrorCode.BAD_REQUEST, "请选择有效的病例来源");
        return PageResult.of(page.getPageNum(), page.getPageSize(), mapper.count(user, filter),
                mapper.list(user, filter, page.getPageSize(), page.offset()));
    }

    public Detail detail(long user, long id) {
        HospitalRecord row = mapper.owned(user, id);
        if (row == null) throw missing();
        return view(row);
    }

    /** 同一用户的保存串行化；唯一请求号兜底，网络重试只返回原病例。 */
    @Transactional
    public Detail save(long user, Save form) {
        if (mapper.lockOwner(user) == null) throw missing();
        var row = normalize(user, form);
        HospitalRecord previous = mapper.request(user, form.clientRequestId());
        if (previous != null) {
            if (!sameContent(previous, row))
                throw new BizException(ErrorCode.CONFLICT, "请求编号已使用，请重新确认后保存");
            return view(previous);
        }
        ownedPhoto(user, row.getMediaId());
        mapper.insert(row);
        return view(row);
    }

    /** 身份、类型、存储位置及体积都由后端校验，不接收客户端URL。 */
    public MediaFile ownedPhoto(long user, long mediaId) {
        MediaFile photo = media.findOwnedMedia(mediaId, user, MediaBizType.HOSPITAL_RECORD);
        if (photo == null || photo.getOpsId() != null
                || !Objects.equals(photo.getStorageProvider(), storage.provider().getCode())
                || !Objects.equals(photo.getBucketName(), storage.bucket())
                || !MediaFileConstant.isMimeAllowed(MediaBizType.HOSPITAL_RECORD, photo.getMimeType())
                || photo.getSizeBytes() == null || photo.getSizeBytes() < 1
                || photo.getSizeBytes() > IMAGE_LIMIT
                || photo.getStorageKey() == null || photo.getStorageKey().isBlank()) throw missing();
        return photo;
    }

    public record Image(byte[] bytes, String mime) {}

    public Image image(long user, long mediaId) {
        MediaFile photo = ownedPhoto(user, mediaId);
        long actual = storage.objectSize(photo.getStorageKey());
        if (actual != photo.getSizeBytes() || actual > IMAGE_LIMIT) throw missing();
        byte[] bytes = storage.getObject(photo.getStorageKey());
        if (bytes == null || bytes.length != actual) throw missing();
        return new Image(bytes, photo.getMimeType());
    }

    private HospitalRecord normalize(long user, Save form) {
        LocalDate date = form.visitDate();
        if (date == null || date.isBefore(LocalDate.of(1900, 1, 1))
                || date.isAfter(LocalDate.now(ZoneId.of("Asia/Shanghai"))))
            throw new BizException(ErrorCode.BAD_REQUEST, "请选择有效的就诊日期");
        var row = new HospitalRecord();
        row.setUserId(user);
        row.setMediaId(form.mediaId());
        row.setClientRequestId(form.clientRequestId());
        row.setTitle(clean(form.title(), 80, true));
        row.setHospital(clean(form.hospital(), 120, false));
        row.setDoctorName(clean(form.doctorName(), 50, false));
        row.setRecordText(clean(form.recordText(), 12000, true));
        row.setVisitDate(date);
        return row;
    }

    private static String clean(String value, int max, boolean required) {
        String text = value == null ? "" : value.replace("\r\n", "\n").trim();
        if (text.length() > max || (required && text.isEmpty()))
            throw new BizException(ErrorCode.BAD_REQUEST, "请核对病例标题和内容长度");
        return text;
    }

    private boolean sameContent(HospitalRecord a, HospitalRecord b) {
        return Objects.equals(a.getMediaId(), b.getMediaId()) && Objects.equals(a.getTitle(), b.getTitle())
                && Objects.equals(a.getHospital(), b.getHospital()) && Objects.equals(a.getDoctorName(), b.getDoctorName())
                && Objects.equals(a.getVisitDate(), b.getVisitDate()) && Objects.equals(a.getRecordText(), b.getRecordText());
    }

    private Detail view(HospitalRecord row) {
        return new Detail(String.valueOf(row.getId()), row.getTitle(), row.getHospital(), row.getDoctorName(),
                row.getVisitDate(), row.getRecordText(), String.valueOf(row.getMediaId()),
                "/api/v1/health-record-media/" + row.getMediaId());
    }

    private BizException missing() {
        return new BizException(ErrorCode.NOT_FOUND, "医院病例或图片不存在或无权查看");
    }
}
