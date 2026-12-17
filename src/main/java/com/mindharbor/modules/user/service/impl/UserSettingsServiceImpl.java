package com.mindharbor.modules.user.service.impl;

import com.mindharbor.common.storage.AvatarStorage;
import com.mindharbor.common.storage.CountingInputStream;
import com.mindharbor.modules.user.dto.UserSettingsRequest;
import com.mindharbor.modules.user.entity.UserSettings;
import com.mindharbor.modules.user.mapper.UserSettingsMapper;
import com.mindharbor.modules.user.service.UserSettingsService;
import com.mindharbor.modules.user.vo.UserSettingsVO;
import com.mindharbor.security.CurrentUserProvider;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.Optional;
import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/** 个人偏好设置业务实现：未初始化时返回默认值，不写库。 */
@Service
public class UserSettingsServiceImpl implements UserSettingsService {

    private static final Logger log = LoggerFactory.getLogger(UserSettingsServiceImpl.class);

    /** 助手昵称上限（UTF-16 code unit，emoji 计 2，与前端 maxlength 口径一致）。 */
    private static final int MAX_ASSISTANT_NAME = 12;

    private static final long MAX_ASSISTANT_AVATAR_BYTES = 2 * 1024 * 1024;

    private final UserSettingsMapper userSettingsMapper;
    private final CurrentUserProvider currentUserProvider;
    private final AvatarStorage avatarStorage;

    public UserSettingsServiceImpl(
            UserSettingsMapper userSettingsMapper,
            CurrentUserProvider currentUserProvider,
            AvatarStorage avatarStorage) {
        this.userSettingsMapper = userSettingsMapper;
        this.currentUserProvider = currentUserProvider;
        this.avatarStorage = avatarStorage;
    }

    @Override
    public UserSettingsVO current() {
        return toView(findOrDefault(currentUserProvider.getUserId()));
    }

    @Override
    public UserSettingsVO update(UserSettingsRequest request) {
        Long userId = currentUserProvider.getUserId();
        UserSettings settings = findOrDefault(userId);
        applyRequest(settings, request);
        save(settings);
        return toView(settings);
    }

    @Override
    public UserSettingsVO updateAssistantAvatar(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择头像文件");
        }
        if (file.getSize() > MAX_ASSISTANT_AVATAR_BYTES) {
            throw new IllegalArgumentException("头像大小不能超过 2MB");
        }
        String contentType = file.getContentType() == null
                ? ""
                : file.getContentType().toLowerCase(Locale.ROOT);
        String extension = switch (contentType) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            default -> throw new IllegalArgumentException("仅支持 JPG、PNG 或 WEBP 图片");
        };
        // 先读满并计数：对象存储必须在写入前就知道长度，且这样能在落盘/上传前拦掉超限请求。
        byte[] bytes;
        try (CountingInputStream counting =
                     new CountingInputStream(file.getInputStream(), MAX_ASSISTANT_AVATAR_BYTES)) {
            bytes = counting.readAllBytes();
        } catch (IOException exception) {
            throw new IllegalArgumentException("头像文件读取失败或超过大小限制", exception);
        }

        Long userId = currentUserProvider.getUserId();
        UserSettings settings = findOrDefault(userId);
        // 统一出口：先删旧文件再写新值，换/清两条路径都不会残留孤儿文件。
        deleteAssistantAvatarFile(settings.getAssistantAvatar());
        String filename = UUID.randomUUID() + extension;
        settings.setAssistantAvatar(avatarStorage.save(
                new ByteArrayInputStream(bytes), bytes.length, filename, contentType));
        save(settings);
        return toView(settings);
    }

    @Override
    public void disableDataConsent(Long userId) {
        if (userId == null) {
            return;
        }
        userSettingsMapper.findByUserId(userId).ifPresent(settings -> {
            if (!settings.isDataConsent()) {
                return;
            }
            settings.setDataConsent(false);
            settings.setUpdatedAt(Instant.now());
            userSettingsMapper.updateById(settings);
        });
    }

    @Override
    public String clearPersonalOnDeletion(Long userId) {
        if (userId == null) {
            return null;
        }
        Optional<UserSettings> existing = userSettingsMapper.findByUserId(userId);
        if (existing.isEmpty()) {
            return null;
        }
        UserSettings settings = existing.get();
        String assistantAvatar = settings.getAssistantAvatar();
        settings.setDataConsent(false);
        settings.setAssistantName(null);
        settings.setAssistantAvatar(null);
        settings.setUpdatedAt(Instant.now());
        userSettingsMapper.updateById(settings);
        return assistantAvatar;
    }

    private UserSettings findOrDefault(Long userId) {
        return userSettingsMapper.findByUserId(userId)
                .orElseGet(() -> {
                    UserSettings settings = new UserSettings();
                    settings.setUserId(userId);
                    return settings;
                });
    }

    private void save(UserSettings settings) {
        settings.setUpdatedAt(Instant.now());
        if (settings.getId() == null) {
            userSettingsMapper.insert(settings);
        } else {
            userSettingsMapper.updateById(settings);
        }
    }

    private void applyRequest(UserSettings settings, UserSettingsRequest request) {
        if (request == null) {
            return;
        }
        if (request.getDefaultChatMode() != null) {
            settings.setDefaultChatMode(request.getDefaultChatMode());
        }
        if (request.getStreamSpeed() != null) {
            settings.setStreamSpeed(request.getStreamSpeed());
        }
        if (request.getMessageRetention() != null) {
            settings.setMessageRetention(request.getMessageRetention());
        }
        if (request.getDataConsent() != null) {
            settings.setDataConsent(request.getDataConsent());
        }
        if (request.getTheme() != null) {
            settings.setTheme(request.getTheme());
        }
        if (request.getFontScale() != null) {
            settings.setFontScale(request.getFontScale());
        }
        if (request.getMessageSound() != null) {
            settings.setMessageSound(request.getMessageSound());
        }
        if (request.getCrisisTip() != null) {
            settings.setCrisisTip(request.getCrisisTip());
        }
        if (request.getAssistantName() != null) {
            settings.setAssistantName(normalizeAssistantName(request.getAssistantName()));
        }
        if (request.getAssistantAvatar() != null) {
            // 头像地址只能由上传接口写入；JSON 里仅空串（清除）有意义。
            if (!request.getAssistantAvatar().isBlank()) {
                throw new IllegalArgumentException("助手头像只能通过上传接口设置");
            }
            deleteAssistantAvatarFile(settings.getAssistantAvatar());
            settings.setAssistantAvatar(null);
        }
    }

    /** trim；全空白视为清除（null）；超长直接拒绝而非截断，避免静默改名。 */
    private String normalizeAssistantName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            return null;
        }
        if (name.length() > MAX_ASSISTANT_NAME) {
            throw new IllegalArgumentException("助手名字不能超过 " + MAX_ASSISTANT_NAME + " 个字符");
        }
        return name;
    }

    /** 从相对 URL 提取文件名并删除；文件不存在或删除失败都不影响主流程。 */
    private void deleteAssistantAvatarFile(String avatarUrl) {
        if (avatarUrl == null || avatarUrl.isBlank()) {
            return;
        }
        String filename = avatarUrl.substring(avatarUrl.lastIndexOf('/') + 1);
        try {
            avatarStorage.delete(filename);
        } catch (RuntimeException exception) {
            log.warn("助手头像删除失败（保留孤儿文件不影响业务）：{}", filename, exception);
        }
    }

    private UserSettingsVO toView(UserSettings settings) {
        return new UserSettingsVO(
                settings.getDefaultChatMode().name(),
                settings.getStreamSpeed().name(),
                settings.getMessageRetention().name(),
                settings.isDataConsent(),
                settings.getTheme().name(),
                settings.getFontScale().name(),
                settings.isMessageSound(),
                settings.isCrisisTip(),
                settings.getAssistantName(),
                settings.getAssistantAvatar(),
                settings.getUpdatedAt());
    }
}
