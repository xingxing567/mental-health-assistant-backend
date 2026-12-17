package com.mindharbor.modules.user.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mindharbor.common.PageResult;
import com.mindharbor.common.storage.AvatarContent;
import com.mindharbor.common.storage.AvatarStorage;
import com.mindharbor.modules.admin.entity.AdminOperationLog;
import com.mindharbor.modules.admin.service.AdminOperationLogService;
import com.mindharbor.modules.user.dto.LoginRequest;
import com.mindharbor.modules.user.dto.UserSettingsRequest;
import com.mindharbor.modules.user.dto.UserStatusRequest;
import com.mindharbor.modules.user.entity.User;
import com.mindharbor.modules.user.mapper.UserMapper;
import com.mindharbor.modules.user.service.UserSettingsService;
import com.mindharbor.modules.user.vo.UserSettingsVO;
import com.mindharbor.modules.user.vo.UserVO;
import com.mindharbor.security.CurrentUserProvider;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.multipart.MultipartFile;

/**
 * 注销冷静期与缺陷修复：申请不立即匿名化、7 天内登录即取消、到期才清密码/资料/助手头像，
 * 后台状态接口不能把已注销/冷静期账号改回去。
 */
@DisplayName("注销冷静期与匿名化")
class AccountDeletionLifecycleTest {

    private static final PasswordEncoder ENCODER = new BCryptPasswordEncoder();

    private final FakeStore store = new FakeStore();
    private final FakeSettings settings = new FakeSettings();
    private final FakeStorage storage = new FakeStorage();
    private final List<String> logSummaries = new ArrayList<>();
    private final AtomicLong currentUserId = new AtomicLong(1L);

    private UserServiceImpl service() {
        AdminOperationLogService logs = (AdminOperationLogService) Proxy.newProxyInstance(
                AccountDeletionLifecycleTest.class.getClassLoader(),
                new Class<?>[] {AdminOperationLogService.class},
                (proxy, method, args) -> {
                    if ("record".equals(method.getName())) {
                        logSummaries.add((String) args[3]);
                        return null;
                    }
                    if (method.getDeclaringClass() == Object.class) {
                        return null;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        CurrentUserProvider provider = new CurrentUserProvider() {
            @Override
            public Long getUserId() {
                return currentUserId.get();
            }
        };
        return new UserServiceImpl(
                store.mapper(), ENCODER, provider, settings, logs, storage);
    }

    private User addUser(long id, String username, String rawPassword) {
        User user = new User();
        user.setId(id);
        user.setUsername(username);
        user.setPasswordHash(ENCODER.encode(rawPassword));
        user.setNickname("昵称" + id);
        user.setGender("女");
        user.setAge(20);
        user.setRole(User.Role.USER);
        user.setStatus(User.Status.ACTIVE);
        user.setFailedLoginAttempts(0);
        store.users.put(id, user);
        return user;
    }

    // ======================= 申请注销 / 冷静期 =======================

    @Test
    @DisplayName("申请注销只进入 7 天冷静期：资料、密码、头像文件与助手形象都不清")
    void deactivateOnlyMarksPending() {
        User user = addUser(1L, "alice", "Passw0rd!");
        user.setAvatarUrl("/uploads/avatars/a77f5786-68d6-403a-9318-dcea4cec4217.jpg");

        service().deactivate();

        assertEquals(User.Status.PENDING_DELETION, user.getStatus());
        assertNotNull(user.getDeactivatedAt(), "必须记录冷静期起点");
        assertEquals("alice", user.getUsername(), "冷静期内用户名不改");
        assertEquals("昵称1", user.getNickname(), "冷静期内资料不清，登录取消后原样恢复");
        assertTrue(ENCODER.matches("Passw0rd!", user.getPasswordHash()), "冷静期内密码不变");
        assertEquals("/uploads/avatars/a77f5786-68d6-403a-9318-dcea4cec4217.jpg", user.getAvatarUrl());
        assertTrue(storage.deleted.isEmpty(), "冷静期内不得删除账号头像");
        assertTrue(settings.clearedUserIds.isEmpty(), "冷静期内不得清助手形象");
    }

    @Test
    @DisplayName("重复申请注销幂等：不刷新冷静期起点")
    void repeatedDeactivateKeepsOriginalRequestTime() {
        addUser(1L, "alice", "Passw0rd!");
        service().deactivate();
        Instant first = store.users.get(1L).getDeactivatedAt();
        assertNotNull(first);
        store.users.get(1L).setDeactivatedAt(first.minusSeconds(3600));

        service().deactivate();

        assertEquals(first.minusSeconds(3600), store.users.get(1L).getDeactivatedAt(),
                "再次申请不能延长冷静期");
    }

    @Test
    @DisplayName("冷静期内登录（密码正确）自动取消注销：恢复 ACTIVE、清申请时间并告知前端")
    void loginWithinCoolingOffCancelsDeletion() {
        User user = addUser(1L, "alice", "Passw0rd!");
        user.setStatus(User.Status.PENDING_DELETION);
        user.setDeactivatedAt(Instant.now().minus(Duration.ofDays(1)));
        user.setFailedLoginAttempts(2);

        UserVO view = service().login(new LoginRequest("alice", "Passw0rd!"));

        assertEquals(User.Status.ACTIVE, user.getStatus());
        assertNull(user.getDeactivatedAt());
        assertEquals("ACTIVE", view.getStatus());
        assertTrue(view.isDeletionCancelled(), "需要告诉前端本次登录取消了注销申请");
        assertEquals(0, user.getFailedLoginAttempts(), "取消注销同时复位登录失败计数");
        assertTrue(store.calls.contains("cancelDeletion"), "必须显式走取消注销 SQL");
    }

    @Test
    @DisplayName("冷静期内密码错误不取消注销，反而计入失败次数")
    void wrongPasswordDoesNotCancelPendingDeletion() {
        User user = addUser(1L, "alice", "Passw0rd!");
        user.setStatus(User.Status.PENDING_DELETION);
        user.setDeactivatedAt(Instant.now().minus(Duration.ofDays(1)));

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> service().login(new LoginRequest("alice", "wrong-password")));

        assertEquals("用户名或密码错误", error.getMessage());
        assertEquals(User.Status.PENDING_DELETION, user.getStatus(), "不知道密码不能撤销注销申请");
        assertFalse(store.calls.contains("cancelDeletion"));
        assertEquals(1, user.getFailedLoginAttempts());
    }

    @Test
    @DisplayName("冷静期已到期后登录不再取消：拒绝且状态保持待清理")
    void expiredPendingDeletionCannotBeCancelledByLogin() {
        User user = addUser(1L, "alice", "Passw0rd!");
        user.setStatus(User.Status.PENDING_DELETION);
        user.setDeactivatedAt(Instant.now().minus(Duration.ofDays(8)));

        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> service().login(new LoginRequest("alice", "Passw0rd!")));

        assertEquals("注销申请已到期，账号无法登录", error.getMessage());
        assertEquals(User.Status.PENDING_DELETION, user.getStatus());
        assertFalse(store.calls.contains("cancelDeletion"));
    }

    // ======================= 到期最终注销 =======================

    @Test
    @DisplayName("到期最终注销：匿名化资料、清密码哈希、清助手形象并删两份头像文件")
    void finalizeDeletionAnonymizesAndDeletesFiles() {
        User user = addUser(1L, "alice", "Passw0rd!");
        user.setStatus(User.Status.PENDING_DELETION);
        user.setDeactivatedAt(Instant.now().minus(Duration.ofDays(8)));
        user.setAvatarUrl("/uploads/avatars/a77f5786-68d6-403a-9318-dcea4cec4217.jpg");
        settings.assistantAvatar = "/uploads/avatars/d07da729-4efb-465b-929e-c03da9f7a186.png";

        boolean finalized = service().finalizeDeletion(1L);

        assertTrue(finalized);
        assertEquals(User.Status.CLOSED, user.getStatus());
        assertEquals("closed_1", user.getUsername());
        assertNull(user.getNickname());
        assertNull(user.getAvatarUrl());
        assertNull(user.getGender());
        assertNull(user.getAge());
        assertEquals("!", user.getPasswordHash(), "注销后必须清掉密码哈希");
        assertNotNull(user.getDeactivatedAt(), "保留冷静期起点用于审计");
        assertEquals(List.of(1L), settings.clearedUserIds, "必须清助手昵称与助手头像");
        assertEquals(2, storage.deleted.size(), "账号头像与助手头像文件都应删除");
        assertTrue(storage.deleted.contains("a77f5786-68d6-403a-9318-dcea4cec4217.jpg"));
        assertTrue(storage.deleted.contains("d07da729-4efb-465b-929e-c03da9f7a186.png"));

        // 注销完成后：原用户名已不存在，closed_1 也无法登录（CLOSED 直接拒绝且哈希已不可匹配）
        assertThrows(IllegalArgumentException.class,
                () -> service().login(new LoginRequest("alice", "Passw0rd!")));
        IllegalArgumentException closedError = assertThrows(IllegalArgumentException.class,
                () -> service().login(new LoginRequest("closed_1", "Passw0rd!")));
        assertEquals("账号已注销，无法登录", closedError.getMessage());
    }

    @Test
    @DisplayName("最终注销只处理 PENDING_DELETION：ACTIVE 账号不被动清资料/删文件")
    void finalizeSkipsNonPendingAccounts() {
        User user = addUser(1L, "alice", "Passw0rd!");
        user.setAvatarUrl("/uploads/avatars/a77f5786-68d6-403a-9318-dcea4cec4217.jpg");

        assertFalse(service().finalizeDeletion(1L));
        assertEquals(User.Status.ACTIVE, user.getStatus());
        assertEquals("alice", user.getUsername());
        assertTrue(settings.clearedUserIds.isEmpty());
        assertTrue(storage.deleted.isEmpty());
    }

    @Test
    @DisplayName("匿名用户名碰撞：已存在 closed_1 时追加后缀，注销不因唯一键失败")
    void finalizeHandlesAnonymizedUsernameCollision() {
        User user = addUser(1L, "alice", "Passw0rd!");
        user.setStatus(User.Status.PENDING_DELETION);
        user.setDeactivatedAt(Instant.now().minus(Duration.ofDays(8)));
        addUser(2L, "closed_1", "Other0rd!");

        assertTrue(service().finalizeDeletion(1L));
        String newName = user.getUsername();
        assertTrue(newName.startsWith("closed_1_"), "冲突时生成带后缀的匿名用户名：" + newName);
        assertTrue(newName.length() > "closed_1".length());
        assertEquals("closed_1", store.users.get(2L).getUsername(), "不能占用已有真实用户的用户名");
    }

    // ======================= 管理端状态接口限制 =======================

    private static UserStatusRequest status(User.Status status) {
        UserStatusRequest request = new UserStatusRequest();
        request.setStatus(status);
        return request;
    }

    @Test
    @DisplayName("管理端状态接口：CLOSED/PENDING 不可改回，也不允许把状态设成注销类")
    void adminStatusApiRejectsDeletionStates() {
        User closed = addUser(1L, "closed_9", "Passw0rd!");
        closed.setStatus(User.Status.CLOSED);
        IllegalArgumentException closedError = assertThrows(IllegalArgumentException.class,
                () -> service().updateStatus(1L, status(User.Status.ACTIVE)));
        assertEquals("已注销账号不可恢复", closedError.getMessage());
        assertEquals(User.Status.CLOSED, closed.getStatus());

        User pending = addUser(2L, "bob", "Passw0rd!");
        pending.setStatus(User.Status.PENDING_DELETION);
        IllegalArgumentException pendingError = assertThrows(IllegalArgumentException.class,
                () -> service().updateStatus(2L, status(User.Status.ACTIVE)));
        assertEquals("账号处于注销冷静期，不可变更状态", pendingError.getMessage());
        assertEquals(User.Status.PENDING_DELETION, pending.getStatus());

        User active = addUser(3L, "carol", "Passw0rd!");
        for (User.Status forbidden : List.of(User.Status.CLOSED, User.Status.PENDING_DELETION)) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> service().updateStatus(3L, status(forbidden)));
            assertEquals("仅支持启用或禁用账号", error.getMessage());
        }
        assertEquals(User.Status.ACTIVE, active.getStatus());
        assertTrue(logSummaries.isEmpty(), "被拒绝的状态变更不应写操作日志");
    }

    @Test
    @DisplayName("管理端状态接口：ACTIVE ↔ DISABLED 正常切换并记录真实摘要")
    void adminStatusApiStillTogglesActiveAndDisabled() {
        User user = addUser(1L, "alice", "Passw0rd!");

        assertEquals("DISABLED", service().updateStatus(1L, status(User.Status.DISABLED)).getStatus());
        assertEquals(User.Status.DISABLED, user.getStatus());
        assertEquals("ACTIVE", service().updateStatus(1L, status(User.Status.ACTIVE)).getStatus());
        assertEquals(User.Status.ACTIVE, user.getStatus());
        assertEquals(List.of("禁用账号", "启用账号"), logSummaries);
    }

    // ======================= 测试替身 =======================

    private static final class FakeSettings implements UserSettingsService {

        private final List<Long> clearedUserIds = new ArrayList<>();
        private String assistantAvatar;

        @Override
        public UserSettingsVO current() {
            throw new UnsupportedOperationException();
        }

        @Override
        public UserSettingsVO update(UserSettingsRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public UserSettingsVO updateAssistantAvatar(MultipartFile file) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void disableDataConsent(Long userId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String clearPersonalOnDeletion(Long userId) {
            clearedUserIds.add(userId);
            return assistantAvatar;
        }
    }

    private static final class FakeStorage implements AvatarStorage {

        private final List<String> deleted = new ArrayList<>();

        @Override
        public String save(InputStream content, long contentLength, String filename, String contentType) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void delete(String filename) {
            deleted.add(filename);
        }

        @Override
        public AvatarContent load(String filename) {
            throw new UnsupportedOperationException();
        }
    }

    /** 有状态的内存 UserMapper：按显式 SQL 的 WHERE 条件与 SET 语义改字段。 */
    private static final class FakeStore {

        private final Map<Long, User> users = new LinkedHashMap<>();
        private final List<String> calls = new ArrayList<>();

        private UserMapper mapper() {
            return (UserMapper) Proxy.newProxyInstance(
                    AccountDeletionLifecycleTest.class.getClassLoader(),
                    new Class<?>[] {UserMapper.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findByUsername" -> {
                            String name = (String) args[0];
                            yield users.values().stream().filter(u -> name.equals(u.getUsername())).findFirst();
                        }
                        case "findById" -> Optional.ofNullable(users.get((Long) args[0]));
                        case "updateLoginFailures" -> {
                            calls.add("updateLoginFailures");
                            User u = users.get((Long) args[0]);
                            u.setFailedLoginAttempts((Integer) args[1]);
                            u.setLockedUntil((Instant) args[2]);
                            yield 1;
                        }
                        case "requestDeletion" -> {
                            calls.add("requestDeletion");
                            User u = users.get((Long) args[0]);
                            if (u == null || u.getStatus() != User.Status.ACTIVE) {
                                yield 0;
                            }
                            u.setStatus(User.Status.PENDING_DELETION);
                            u.setDeactivatedAt((Instant) args[1]);
                            yield 1;
                        }
                        case "cancelDeletion" -> {
                            calls.add("cancelDeletion");
                            User u = users.get((Long) args[0]);
                            if (u == null || u.getStatus() != User.Status.PENDING_DELETION) {
                                yield 0;
                            }
                            u.setStatus(User.Status.ACTIVE);
                            u.setDeactivatedAt(null);
                            u.setFailedLoginAttempts(0);
                            u.setLockedUntil(null);
                            yield 1;
                        }
                        case "finalizeDeletion" -> {
                            calls.add("finalizeDeletion");
                            User u = users.get((Long) args[0]);
                            if (u == null || u.getStatus() != User.Status.PENDING_DELETION) {
                                yield 0;
                            }
                            u.setStatus(User.Status.CLOSED);
                            u.setUsername((String) args[1]);
                            u.setNickname(null);
                            u.setAvatarUrl(null);
                            u.setGender(null);
                            u.setAge(null);
                            u.setPasswordHash("!");
                            u.setFailedLoginAttempts(0);
                            u.setLockedUntil(null);
                            yield 1;
                        }
                        case "updateById" -> {
                            calls.add("updateById");
                            User u = (User) args[0];
                            users.put(u.getId(), u);
                            yield 1;
                        }
                        case "findExpiredPendingDeletionIds" -> {
                            Instant cutoff = (Instant) args[0];
                            int limit = (Integer) args[1];
                            yield users.values().stream()
                                    .filter(u -> u.getStatus() == User.Status.PENDING_DELETION)
                                    .filter(u -> u.getDeactivatedAt() != null
                                            && !u.getDeactivatedAt().isAfter(cutoff))
                                    .sorted(Comparator.comparing(User::getId))
                                    .limit(limit)
                                    .map(User::getId)
                                    .toList();
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }
}
