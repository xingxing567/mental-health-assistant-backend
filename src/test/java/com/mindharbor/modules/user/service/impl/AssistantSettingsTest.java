package com.mindharbor.modules.user.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.mindharbor.common.storage.AvatarContent;
import com.mindharbor.common.storage.AvatarStorage;
import com.mindharbor.modules.user.dto.UserSettingsRequest;
import com.mindharbor.modules.user.entity.UserSettings;
import java.lang.reflect.Field;
import com.mindharbor.modules.user.mapper.UserSettingsMapper;
import com.mindharbor.modules.user.vo.UserSettingsVO;
import com.mindharbor.security.CurrentUserProvider;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 助手形象（昵称 + 头像）设置的业务规则。
 *
 * <p>钉住五件事：部分更新语义（null=不改 / 空串=清除）、12 个 UTF-16 code unit 上限
 * （emoji 计 2，与前端 maxlength 同口径）、头像地址不可经 JSON 伪造（只能空串清除）、
 * 换头像先删旧文件（两条路径都不残留孤儿）、无行用户首次保存走 insert。
 *
 * <p>把「超长截断」「非空头像地址静默忽略」改回来，本类的对应用例立即变红。
 */
@DisplayName("助手形象设置规则")
class AssistantSettingsTest {

    private static final long USER_ID = 7L;

    @Test
    @DisplayName("无行用户首次保存助手昵称：走 insert，VO 返回昵称、头像为 null")
    void firstSaveInsertsRow() {
        FakeMapper mapper = new FakeMapper(false);
        UserSettingsRequest request = new UserSettingsRequest();
        request.setAssistantName("小岛");

        UserSettingsVO vo = service(mapper).update(request);

        assertTrue(mapper.inserted, "无行用户首次保存必须 insert 而不是 updateById");
        assertEquals("小岛", vo.getAssistantName());
        assertNull(vo.getAssistantAvatar());
    }

    @Test
    @DisplayName("assistantName 为 null：不改原值（部分更新语义）")
    void nullNameKeepsOldValue() {
        FakeMapper mapper = new FakeMapper(true);
        mapper.existing.setAssistantName("旧名字");
        UserSettingsRequest request = new UserSettingsRequest();
        request.setMessageSound(false);

        UserSettingsVO vo = service(mapper).update(request);

        assertEquals("旧名字", vo.getAssistantName(), "null 必须等于「不修改」，不能被清空");
        assertTrue(mapper.updated);
    }

    @Test
    @DisplayName("assistantName 空串：清除（置 null），下次读取回退默认")
    void blankNameClears() {
        FakeMapper mapper = new FakeMapper(true);
        mapper.existing.setAssistantName("旧名字");
        UserSettingsRequest request = new UserSettingsRequest();
        request.setAssistantName("   ");

        UserSettingsVO vo = service(mapper).update(request);

        assertNull(vo.getAssistantName(), "全空白按清除处理：置 null 而不是存空串");
    }

    @Test
    @DisplayName("13 个字符被拒绝，不做静默截断")
    void nameTooLongRejected() {
        FakeMapper mapper = new FakeMapper(true);

        UserSettingsRequest request = new UserSettingsRequest();
        request.setAssistantName("一二三四五六七八九十甲乙丙");

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> service(mapper).update(request));
        assertTrue(error.getMessage().contains("12"));
    }

    @Test
    @DisplayName("12 个字符（6 个 emoji，UTF-16 计 12）恰好通过")
    void emojiCountedByCodeUnits() {
        FakeMapper mapper = new FakeMapper(true);

        UserSettingsRequest request = new UserSettingsRequest();
        request.setAssistantName("😊😊😊😊😊😊");

        UserSettingsVO vo = service(mapper).update(request);

        assertEquals("😊😊😊😊😊😊", vo.getAssistantName());
    }

    @Test
    @DisplayName("assistantAvatar 非空值被拒绝：头像地址只能由上传接口写入")
    void forgedAvatarUrlRejected() {
        FakeMapper mapper = new FakeMapper(true);

        UserSettingsRequest request = new UserSettingsRequest();
        request.setAssistantAvatar("/uploads/avatars/anything.png");

        assertThrows(
                IllegalArgumentException.class,
                () -> service(mapper).update(request));
    }

    @Test
    @DisplayName("assistantAvatar 空串：清除头像并删除旧文件")
    void blankAvatarClearsAndDeletesFile() {
        FakeMapper mapper = new FakeMapper(true);
        mapper.existing.setAssistantAvatar("/uploads/avatars/old.png");
        FakeAvatarStorage storage = new FakeAvatarStorage();
        UserSettingsRequest request = new UserSettingsRequest();
        request.setAssistantAvatar("");

        UserSettingsVO vo = service(mapper, storage).update(request);

        assertNull(vo.getAssistantAvatar());
        assertEquals(List.of("old.png"), storage.deleted, "清除头像必须删除旧文件");
    }

    @Test
    @DisplayName("上传头像：先删旧文件再存新文件，VO 返回新 URL")
    void uploadReplacesOldFile() {
        FakeMapper mapper = new FakeMapper(true);
        mapper.existing.setAssistantAvatar("/uploads/avatars/old.png");
        FakeAvatarStorage storage = new FakeAvatarStorage();
        MockMultipartFile file = new MockMultipartFile(
                "file", "a.png", "image/png", new byte[] {(byte) 0x89, 'P', 'N', 'G'});

        UserSettingsVO vo = service(mapper, storage).updateAssistantAvatar(file);

        assertEquals(List.of("old.png"), storage.deleted, "换头像必须先删旧文件");
        assertEquals(1, storage.saved.size());
        assertEquals(vo.getAssistantAvatar(), storage.saved.get(0).url());
        assertTrue(vo.getAssistantAvatar().startsWith("/uploads/avatars/"));
    }

    @Test
    @DisplayName("上传非法类型（gif）被拒绝")
    void gifRejected() {
        FakeMapper mapper = new FakeMapper(true);
        FakeAvatarStorage storage = new FakeAvatarStorage();
        MockMultipartFile file = new MockMultipartFile(
                "file", "a.gif", "image/gif", new byte[] {'G', 'I', 'F'});

        assertThrows(
                IllegalArgumentException.class,
                () -> service(mapper, storage).updateAssistantAvatar(file));
        assertTrue(storage.saved.isEmpty(), "被拒绝的上传不得落盘");
    }

    @Test
    @DisplayName("清除依赖 null 写库：两字段的 updateById 策略必须为 IGNORED（否则 null 被静默剔除，清除变空操作）")
    void nullFieldsMustBeWritableOnUpdate() throws Exception {
        for (String name : List.of("assistantName", "assistantAvatar")) {
            Field field = UserSettings.class.getDeclaredField(name);
            TableField annotation = field.getAnnotation(TableField.class);
            assertTrue(annotation != null,
                    name + " 缺少 @TableField 注解——清除（置 null）将无法写库");
            assertEquals(FieldStrategy.IGNORED, annotation.updateStrategy(),
                    name + " 的 updateStrategy 必须是 IGNORED：MyBatis-Plus 默认 NOT_NULL 会把 null 从 UPDATE 剔除");
        }
    }

    // ---------- 测试替身 ----------

    private static UserSettingsServiceImpl service(FakeMapper mapper) {
        return service(mapper, new FakeAvatarStorage());
    }

    private static UserSettingsServiceImpl service(FakeMapper mapper, AvatarStorage storage) {
        CurrentUserProvider fixedUser = new CurrentUserProvider() {
            @Override
            public Long getUserId() {
                return USER_ID;
            }
        };
        return new UserSettingsServiceImpl(mapper.asMapper(), fixedUser, storage);
    }

    /** 只实现被测路径用到的三个方法，其余一律抛异常，避免实现换了以后测试仍悄悄通过。 */
    private static final class FakeMapper {

        private final UserSettings existing = new UserSettings();

        private boolean inserted;

        private boolean updated;

        /** @param hasRow true=库里已有偏好行；false=首次保存（走 insert 分支） */
        FakeMapper(boolean hasRow) {
            if (hasRow) {
                existing.setId(1L);
            }
            existing.setUserId(USER_ID);
        }

        UserSettingsMapper asMapper() {
            return (UserSettingsMapper) Proxy.newProxyInstance(
                    AssistantSettingsTest.class.getClassLoader(),
                    new Class<?>[] {UserSettingsMapper.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findByUserId" -> {
                            // 已有行时返回存量实体，否则空（走 insert 分支）
                            yield existing.getId() == null
                                    ? Optional.empty()
                                    : Optional.of(existing);
                        }
                        case "insert" -> {
                            inserted = true;
                            yield 1;
                        }
                        case "updateById" -> {
                            updated = true;
                            yield 1;
                        }
                        case "toString" -> "fake-UserSettingsMapper";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }

    private static final class FakeAvatarStorage implements AvatarStorage {

        private record Saved(String filename, String url) {
        }

        private final List<Saved> saved = new ArrayList<>();

        private final List<String> deleted = new ArrayList<>();

        @Override
        public String save(InputStream content, long contentLength, String filename, String contentType) {
            Saved record = new Saved(filename, URL_PREFIX + "/" + filename);
            saved.add(record);
            return record.url();
        }

        @Override
        public void delete(String filename) {
            deleted.add(filename);
        }

        @Override
        public AvatarContent load(String filename) {
            throw new UnsupportedOperationException("测试路径不读取头像内容");
        }
    }
}
