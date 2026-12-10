package com.threadfit.glucopilot.consultation.mapper;

import com.threadfit.glucopilot.consultation.dto.ConsultationDtos.*;
import com.threadfit.glucopilot.consultation.entity.*;

import org.apache.ibatis.annotations.*;

import java.util.List;

/** 问诊数据访问接口；SQL位于同名XML，行锁和写操作参与服务层事务。 */
@Mapper
public interface ConsultationMapper {
    List<ConsultationTopic> topics();

    int enabledTopic(@Param("code") String code);

    /** 管理端分页仍使用数据库过滤，不返回已软删除记录。 */
    long adminCount(@Param("status") String status, @Param("keyword") String keyword);

    /** 按求助ID倒序分页查询管理端求助摘要。 */
    List<ConsultationRow> adminList(
            @Param("status") String status,
            @Param("keyword") String keyword,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /** 仅在待接诊、未删除且版本匹配时更新患者填写的内容，并递增版本。 */
    int editCase(@Param("id") long id, @Param("form") EditRequest form);

    /** 条件软删除待接诊求助，返回影响行数供服务层判断冲突。 */
    int deleteCase(@Param("id") long id, @Param("version") long version);

    /** 管理员可软删除各状态求助，仍要求未删除且版本一致，不改动关联业务记录。 */
    int adminDeleteCase(@Param("id") long id, @Param("version") long version);

    /** 替换图片时先解除原关联，媒体对象本身保持不变。 */
    int unlinkImages(@Param("id") long id);

    /** 记录操作者身份、修改或删除动作及操作后的求助版本。 */
    int recordChange(
            @Param("id") long id,
            @Param("actor") long actor,
            @Param("role") String role,
            @Param("action") String action,
            @Param("version") long version);

    /** 校验图片属于该患者且符合问诊图片用途。 */
    int ownedImage(@Param("user") long user, @Param("media") long media);

    int linkImage(@Param("id") long id, @Param("media") long media, @Param("sort") int sort);

    List<Long> imageIds(@Param("id") long id);

    com.threadfit.glucopilot.file.entity.MediaFile image(@Param("media") long media);

    ConsultationMessage messageRequest(@Param("user") long user, @Param("key") String key);

    int insertMessage(
            @Param("id") long id,
            @Param("user") long user,
            @Param("role") String role,
            @Param("form")
                    com.threadfit.glucopilot.consultation.dto.ConsultationConversationDtos.Send
                            form);

    List<ConsultationMessage> messages(
            @Param("id") long id,
            @Param("after") Long after,
            @Param("before") Long before,
            @Param("limit") int limit);

    Long lockUser(@Param("user") long user);

    DoctorProfile doctor(@Param("user") long user);

    DoctorProfile lockDoctor(@Param("user") long user);

    int readDoctorReview(@Param("user") long user, @Param("version") long version);

    int insertDoctor(@Param("user") long user, @Param("form") DoctorApplication form);

    int updateDoctor(@Param("user") long user, @Param("form") DoctorApplication form);

    long doctorCount(@Param("status") String status);

    List<DoctorProfile> doctors(
            @Param("status") String status,
            @Param("limit") int limit,
            @Param("offset") long offset);

    int review(@Param("user") long user, @Param("ops") long ops, @Param("form") DoctorReview form);

    long count(
            @Param("viewer") long viewer,
            @Param("mine") boolean mine,
            @Param("assigned") boolean assigned,
            @Param("hideMine") boolean hideMine,
            @Param("unclaimedOnly") boolean unclaimedOnly,
            @Param("status") String status,
            @Param("topic") String topic);

    List<ConsultationRow> list(
            @Param("viewer") long viewer,
            @Param("mine") boolean mine,
            @Param("assigned") boolean assigned,
            @Param("hideMine") boolean hideMine,
            @Param("unclaimedOnly") boolean unclaimedOnly,
            @Param("status") String status,
            @Param("topic") String topic,
            @Param("limit") int limit,
            @Param("offset") long offset);

    ConsultationRow find(@Param("id") long id);

    ConsultationRow lockCase(@Param("id") long id);

    ConsultationRow request(@Param("user") long user, @Param("key") String key);

    int insertCase(@Param("user") long user, @Param("form") PublishRequest form);

    int claim(@Param("id") long id, @Param("doctor") long doctor);

    ConsultationReport report(@Param("id") long id);

    ConsultationReport reportByCase(@Param("id") long id);

    ConsultationReport reportRequest(@Param("user") long user, @Param("key") String key);

    int insertReport(
            @Param("id") long id,
            @Param("doctor") DoctorProfile doctor,
            @Param("form") ReportRequest form);

    int complete(@Param("id") long id, @Param("doctor") long doctor);

    boolean hasAccess(@Param("user") long user, @Param("report") long report);

    ConsultationOrder orderRequest(@Param("user") long user, @Param("key") String key);

    ConsultationOrder activeOrder(@Param("user") long user, @Param("report") long report);

    int insertOrder(
            @Param("no") String no,
            @Param("user") long user,
            @Param("report") ConsultationReport report,
            @Param("key") String key);

    ConsultationOrder lockOrder(@Param("user") long user, @Param("no") String no);

    List<Long> lockParticipants(@Param("first") long first, @Param("second") long second);

    int debit(@Param("user") long user);

    int creditDoctor(@Param("user") long user);

    int markPaid(@Param("no") String no);

    /** 作为医生仍在进行中且未支付的问诊单数量（注销预检第五项阻断）。 */
    long countInFlight(@Param("doctor") long doctor);

    int entry(
            @Param("no") String no,
            @Param("user") long user,
            @Param("amount") int amount,
            @Param("balance") long balance);
}
