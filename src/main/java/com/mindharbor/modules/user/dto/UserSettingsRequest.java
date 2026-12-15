package com.mindharbor.modules.user.dto;

import com.mindharbor.modules.user.entity.UserSettings.ChatMode;
import com.mindharbor.modules.user.entity.UserSettings.FontScale;
import com.mindharbor.modules.user.entity.UserSettings.MessageRetention;
import com.mindharbor.modules.user.entity.UserSettings.StreamSpeed;
import com.mindharbor.modules.user.entity.UserSettings.Theme;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 偏好设置更新请求，字段为空表示不修改该项。 */
@Getter
@Setter
@NoArgsConstructor
public class UserSettingsRequest {

    private ChatMode defaultChatMode;

    private StreamSpeed streamSpeed;

    private MessageRetention messageRetention;

    private Boolean dataConsent;

    private Theme theme;

    private FontScale fontScale;

    private Boolean messageSound;

    private Boolean crisisTip;

    /**
     * 助手昵称：null = 不修改；空串 = 清除回默认；否则 trim 后 1~12 个字符。
     */
    private String assistantName;

    /**
     * 助手头像：仅空串有意义 = 清除（同时删除文件）；头像上传走
     * POST /users/me/assistant-avatar，任何非空值都会被拒绝，防止伪造路径。
     */
    private String assistantAvatar;
}
