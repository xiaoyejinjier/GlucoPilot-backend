package com.threadfit.glucopilot.user.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.threadfit.glucopilot.common.model.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("user_setting")
public class UserSetting extends BaseEntity {

    private Long userId;
    private Integer fontSize;
    private Integer themeCode;
    private Integer notifyGlucose;
    private Integer notifyMeal;
    private Integer notifyNews;
    /** 语音自动播报 0关1开；默认 0，避免进会话就被念出来。 */
    private Integer ttsAutoPlay;
    /** 播报音色编码；空表示用服务端默认音色。 */
    private String ttsVoice;
    private Integer disclaimerAgreed;
    private String disclaimerVersion;
    private LocalDateTime disclaimerAgreedAt;
}
