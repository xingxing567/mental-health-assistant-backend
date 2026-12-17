package com.mindharbor.modules.user.job;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mindharbor.common.PageResult;
import com.mindharbor.modules.user.dto.LoginRequest;
import com.mindharbor.modules.user.dto.PasswordUpdateRequest;
import com.mindharbor.modules.user.dto.ProfileUpdateRequest;
import com.mindharbor.modules.user.dto.RegisterRequest;
import com.mindharbor.modules.user.dto.UserStatusRequest;
import com.mindharbor.modules.user.mapper.UserMapper;
import com.mindharbor.modules.user.service.UserService;
import com.mindharbor.modules.user.vo.UserVO;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.multipart.MultipartFile;
import com.mindharbor.common.storage.AvatarContent;

/** 注销到期任务：逐个调用 finalizeDeletion，单个失败不阻断，单批最多 200 个。 */
@DisplayName("注销冷静期到期任务")
class AccountDeletionJobTest {

    @Test
    @DisplayName("到期的逐个处理：一个抛异常仍继续处理后面的，任务本身不抛出")
    void finalizesEachDueUserAndIsolatesFailures() {
        List<Long> called = new ArrayList<>();
        List<Object> cutoffAndLimit = new ArrayList<>();
        UserMapper mapper = (UserMapper) Proxy.newProxyInstance(
                AccountDeletionJobTest.class.getClassLoader(),
                new Class<?>[] {UserMapper.class},
                (proxy, method, args) -> {
                    if ("findExpiredPendingDeletionIds".equals(method.getName())) {
                        cutoffAndLimit.add(args[0]);
                        cutoffAndLimit.add(args[1]);
                        return List.of(11L, 12L, 13L);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        UserService service = new FakeUserService(called, 13L, 100);
        Instant before = Instant.now();
        new AccountDeletionJob(mapper, service).finalizeExpiredDeletions();
        Instant after = Instant.now();

        assertEquals(List.of(11L, 12L, 13L), called, "单个账号失败不能让后面的账号被跳过");
        assertEquals(200, cutoffAndLimit.get(1), "每批数量固定上限");
        Instant cutoff = (Instant) cutoffAndLimit.get(0);
        Instant expectedMin = before.minus(Duration.ofDays(7));
        Instant expectedMax = after.minus(Duration.ofDays(7));
        assertTrue(!cutoff.isBefore(expectedMin.minusSeconds(1)) && !cutoff.isAfter(expectedMax.plusSeconds(1)),
                "cutoff 应为当前时间减 7 天");
    }

    @Test
    @DisplayName("无到期账号：不调用 finalizeDeletion")
    void emptyDueListCallsNothing() {
        List<Long> called = new ArrayList<>();
        UserMapper mapper = (UserMapper) Proxy.newProxyInstance(
                AccountDeletionJobTest.class.getClassLoader(),
                new Class<?>[] {UserMapper.class},
                (proxy, method, args) -> {
                    if ("findExpiredPendingDeletionIds".equals(method.getName())) {
                        return List.of();
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        new AccountDeletionJob(mapper, new FakeUserService(called, -1, 100)).finalizeExpiredDeletions();
        assertTrue(called.isEmpty());
    }

    private static final class FakeUserService implements UserService {

        private final List<Long> called;
        private final long failingId;
        private final long lockedId;

        private FakeUserService(List<Long> called, long failingId, long lockedId) {
            this.called = called;
            this.failingId = failingId;
            this.lockedId = lockedId;
        }

        @Override
        public boolean finalizeDeletion(Long userId) {
            called.add(userId);
            if (userId == failingId) {
                throw new IllegalStateException("模拟单个账号清理失败");
            }
            return userId != lockedId;
        }

        @Override
        public UserVO register(RegisterRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public UserVO login(LoginRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public UserVO current() {
            throw new UnsupportedOperationException();
        }

        @Override
        public UserVO updateProfile(ProfileUpdateRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public UserVO updateAvatar(MultipartFile file) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AvatarContent loadAvatar(String filename) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void updatePassword(PasswordUpdateRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void deactivate() {
            throw new UnsupportedOperationException();
        }

        @Override
        public PageResult<UserVO> listUsers(int page, int size, String nickname) {
            throw new UnsupportedOperationException();
        }

        @Override
        public UserVO updateStatus(Long userId, UserStatusRequest request) {
            throw new UnsupportedOperationException();
        }
    }
}
