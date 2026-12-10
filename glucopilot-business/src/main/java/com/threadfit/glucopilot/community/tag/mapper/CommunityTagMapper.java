package com.threadfit.glucopilot.community.tag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.community.tag.entity.CommunityTag;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

/** 社区标签管理持久层；自定义查询与行锁位于同名Mapper XML，写操作参与服务层事务。 */
@Mapper
public interface CommunityTagMapper extends BaseMapper<CommunityTag> {

    /** 按名称、官方或用户来源、启用状态统计标签数量。 */
    Long countTags(
            @Param("name") String name,
            @Param("type") String type,
            @Param("enabled") Integer enabled);

    /** 按排序号和ID分页查询，同时统计标签关联的未删除文章数量。 */
    List<Map<String, Object>> selectTags(
            @Param("name") String name,
            @Param("type") String type,
            @Param("enabled") Integer enabled,
            @Param("limit") int limit,
            @Param("offset") long offset);

    /** 按标签编码读取管理详情及文章数量，包含已停用标签。 */
    List<Map<String, Object>> selectTag(@Param("code") String code);

    /** 按ID顺序锁定标签行；清理会话缓存，避免复用缓存结果绕过数据库行锁。 */
    List<Long> lockTags();

    /** 忽略大小写查找同名标签，按ID返回最早的一项。 */
    List<Map<String, Object>> selectByName(@Param("name") String name);

    /** 创建标签并返回影响行数，编码及名称由服务层生成和校验。 */
    int insertTag(
            @Param("code") String code,
            @Param("name") String name,
            @Param("sortNo") int sortNo,
            @Param("enabled") int enabled);

    /** 统计除当前编码之外的同名标签，供服务层防止重名。 */
    Long countOtherName(@Param("name") String name, @Param("code") String code);

    /** 更新名称、排序和启用状态，不改动文章与标签的关联。 */
    int updateTag(
            @Param("name") String name,
            @Param("sortNo") int sortNo,
            @Param("enabled") int enabled,
            @Param("code") String code);

    /** 停用标签并保留历史文章关联，不物理删除。 */
    int disableTag(@Param("code") String code);
}
