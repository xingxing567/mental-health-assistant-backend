package com.mindharbor.modules.user.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mindharbor.modules.user.entity.UserSettings;
import com.mindharbor.modules.user.mapper.UserSettingsMapper;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 注销到期清理设置：必须同时关数据授权、清助手昵称/头像路径并返回旧头像供删文件。 */
@DisplayName("注销时清理个人设置")
class AccountDeletionSettingsCleanupTest {

    @Test
    @DisplayName("有设置行：关闭 data_consent、清 assistant_name/assistant_avatar 并返回旧助手头像路径")
    void clearPersonalOnDeletionWipesAssistantAndConsent() {
        UserSettings settings = new UserSettings();
        settings.setId(3L);
        settings.setUserId(9L);
        settings.setDataConsent(true);
        settings.setAssistantName("小暖");
        settings.setAssistantAvatar("/uploads/avatars/d07da729-4efb-465b-929e-c03da9f7a186.png");
        List<Object> saved = new ArrayList<>();

        UserSettingsMapper mapper = (UserSettingsMapper) Proxy.newProxyInstance(
                AccountDeletionSettingsCleanupTest.class.getClassLoader(),
                new Class<?>[] {UserSettingsMapper.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findByUserId" -> Optional.of(settings);
                    case "updateById" -> {
                        saved.add(args[0]);
                        yield 1;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        UserSettingsServiceImpl service = new UserSettingsServiceImpl(mapper, null, null);

        String avatar = service.clearPersonalOnDeletion(9L);

        assertEquals("/uploads/avatars/d07da729-4efb-465b-929e-c03da9f7a186.png", avatar,
                "要返回旧头像路径给事务提交后的删文件逻辑");
        assertEquals(1, saved.size());
        UserSettings after = (UserSettings) saved.get(0);
        assertFalse(after.isDataConsent(), "注销后必须关闭匿名数据授权");
        assertNull(after.getAssistantName());
        assertNull(after.getAssistantAvatar());
        assertNotNull(after.getUpdatedAt());
    }

    @Test
    @DisplayName("没有设置行的用户：不 insert 空行、不更新，直接返回 null")
    void noSettingsRowIsNoop() {
        List<String> calls = new ArrayList<>();
        UserSettingsMapper mapper = (UserSettingsMapper) Proxy.newProxyInstance(
                AccountDeletionSettingsCleanupTest.class.getClassLoader(),
                new Class<?>[] {UserSettingsMapper.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findByUserId" -> Optional.empty();
                    case "updateById" -> {
                        calls.add("updateById");
                        yield 1;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        UserSettingsServiceImpl service = new UserSettingsServiceImpl(mapper, null, null);

        assertNull(service.clearPersonalOnDeletion(9L));
        assertNull(service.clearPersonalOnDeletion(null));
        assertTrue(calls.isEmpty());
    }
}
