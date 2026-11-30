package com.threadfit.glucopilot.profile.health.mapper;

import com.threadfit.glucopilot.profile.health.entity.HealthRecordRow;
import com.threadfit.glucopilot.profile.health.entity.HospitalRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import java.util.List;

@Mapper
public interface HealthRecordMapper {
    long count(@Param("user") long user, @Param("source") String source);
    List<HealthRecordRow> list(@Param("user") long user, @Param("source") String source,
                              @Param("limit") int limit, @Param("offset") long offset);
    Long lockOwner(@Param("user") long user);
    HospitalRecord owned(@Param("user") long user, @Param("id") long id);
    HospitalRecord request(@Param("user") long user, @Param("key") String key);
    int insert(HospitalRecord record);
    int purge(@Param("user") long user);
}
