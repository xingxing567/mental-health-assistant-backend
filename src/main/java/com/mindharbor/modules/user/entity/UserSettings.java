package com.mindharbor.modules.user.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 个人偏好设置，纯偏好数据，任何判定逻辑都放在 service 层。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("user_settings")
public class UserSettings {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private ChatMode defaultChatMode = ChatMode.COMPANION;

    private StreamSpeed streamSpeed = StreamSpeed.NORMAL;

    private MessageRetention messageRetention = MessageRetention.PERMANENT;

    private boolean dataConsent;

    private Theme theme = Theme.LIGHT;

    private FontScale fontScale = FontScale.MEDIUM;

    private boolean messageSound = true;

    private boolean crisisTip = true;

    /**
     * 助手昵称：null = 未设置（前端回退默认「心岛」）；仅本人对话内生效。
     * <p>updateStrategy=IGNORED：null 是「清除」的合法值，必须写库——
     * MyBatis-Plus 默认 NOT_NULL 策略会把 null 字段从 UPDATE 里静默剔除，
     * 导致「清除」变成空操作（2026-12-15 实测踩坑）。
     */
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String assistantName;

    /** 助手头像相对路径（/uploads/avatars/<uuid>），null = 未设置。清除语义同上。 */
    @TableField(updateStrategy = FieldStrategy.IGNORED)
    private String assistantAvatar;

    private Instant updatedAt = Instant.now();

    public enum ChatMode {
        COMPANION,
        ANALYTICAL
    }

    public enum StreamSpeed {
        SLOW,
        NORMAL,
        FAST
    }

    public enum MessageRetention {
        PERMANENT,
        THIRTY_DAYS
    }

    public enum Theme {
        LIGHT,
        DARK
    }

    public enum FontScale {
        SMALL,
        MEDIUM,
        LARGE
    }
}
