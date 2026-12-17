package com.mindharbor.modules.user.job;

import com.mindharbor.modules.user.mapper.UserMapper;
import com.mindharbor.modules.user.service.UserService;
import com.mindharbor.modules.user.service.impl.UserServiceImpl;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 注销冷静期到期清理：找出超过 7 天冷静期的 PENDING_DELETION 账号，逐个执行最终匿名化。
 *
 * <p>逐个经 {@link UserService#finalizeDeletion(Long)} 调用（走 Spring 事务代理），
 * 单个账号失败只记日志，不阻断同一批其它账号；每批限制数量，剩余的下轮继续。
 */
@Component
@ConditionalOnProperty(name = "job.account-deletion.enabled", havingValue = "true", matchIfMissing = true)
public class AccountDeletionJob {

    private static final Logger log = LoggerFactory.getLogger(AccountDeletionJob.class);

    private static final String LOG_PREFIX = "[account-deletion]";

    private static final int BATCH_SIZE = 200;

    private final UserMapper userMapper;

    private final UserService userService;

    public AccountDeletionJob(UserMapper userMapper, UserService userService) {
        this.userMapper = userMapper;
        this.userService = userService;
    }

    @Scheduled(cron = "${job.account-deletion.cron:0 */10 * * * *}")
    public void finalizeExpiredDeletions() {
        Instant cutoff = Instant.now().minus(Duration.ofDays(UserServiceImpl.DELETION_COOLING_OFF_DAYS));
        List<Long> dueUserIds;
        try {
            dueUserIds = userMapper.findExpiredPendingDeletionIds(cutoff, BATCH_SIZE);
        } catch (RuntimeException exception) {
            log.error("{} failed to load expired deletion requests, skipped this round", LOG_PREFIX, exception);
            return;
        }
        if (dueUserIds.isEmpty()) {
            return;
        }

        int finalized = 0;
        int failed = 0;
        for (Long userId : dueUserIds) {
            if (userId == null) {
                continue;
            }
            try {
                if (userService.finalizeDeletion(userId)) {
                    finalized++;
                }
            } catch (RuntimeException exception) {
                failed++;
                log.error("{} failed to finalize account deletion, userId={}, retry next round", LOG_PREFIX, userId, exception);
            }
        }
        log.info("{} finished, due={}, finalized={}, failed={}", LOG_PREFIX, dueUserIds.size(), finalized, failed);
    }
}
