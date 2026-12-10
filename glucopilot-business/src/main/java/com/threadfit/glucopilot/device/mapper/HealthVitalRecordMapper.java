package com.threadfit.glucopilot.device.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.threadfit.glucopilot.device.entity.HealthVitalRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface HealthVitalRecordMapper extends BaseMapper<HealthVitalRecord> {

    /** 按用户与业务日期闭区间查询曲线原始点；设备为空时查询本人所有设备。 */
    List<HealthVitalRecord> selectTrendSamples(
            @Param("userId") Long userId,
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate,
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end,
            @Param("deviceId") Long deviceId
    );
}
