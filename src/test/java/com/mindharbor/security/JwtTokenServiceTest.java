package com.mindharbor.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.auth0.jwt.JWT;
import com.auth0.jwt.interfaces.DecodedJWT;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * JWT 滑动续期。
 *
 * <p>原来的行为是「签发即定死 2 小时」：不管用户中间多活跃，到点一律作废。
 * 现在改成活跃就续，但保留 7 天绝对上限——从**首次签发**算起。
 *
 * <p>整个方案里最容易写错的是「续期时把 iat 换成当前时间」。那样功能看起来完全正常
 * （用户永远不掉线），但绝对上限永远不会触发，等于没有上限。第 2 个用例专门盯这一点。
 */
@DisplayName("JWT 滑动续期")
class JwtTokenServiceTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final long EXPIRATION = 7200;
    private static final long RENEW_THRESHOLD = 1800;
    private static final long MAX_LIFETIME = 604800;

    /** 时间一律截到秒：JWT 的 iat/exp 是秒级，带毫秒会比不出来。 */
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    private final JwtTokenService service =
            new JwtTokenService(SECRET, EXPIRATION, RENEW_THRESHOLD, MAX_LIFETIME);

    @Test
    @DisplayName("剩余还很充足：不续期")
    void doesNotRenewWhenPlentyOfTimeLeft() {
        String token = token(NOW.minus(1, ChronoUnit.MINUTES), NOW.plus(EXPIRATION, ChronoUnit.SECONDS));

        assertFalse(service.renewIfNeeded(token, NOW).isPresent(), "刚签发就续签等于每个请求都换令牌");
    }

    @Test
    @DisplayName("剩余不足阈值：续期，且原始 iat 必须原样保留")
    void renewsAndKeepsOriginalIssuedAt() {
        Instant issuedAt = NOW.minus(1, ChronoUnit.DAYS);
        String token = token(issuedAt, NOW.plus(1200, ChronoUnit.SECONDS));   // 只剩 20 分钟

        Optional<String> renewed = service.renewIfNeeded(token, NOW);

        assertTrue(renewed.isPresent(), "剩余 20 分钟应当续期");
        DecodedJWT fresh = JWT.decode(renewed.get());
        assertEquals(
                issuedAt,
                fresh.getIssuedAt().toInstant(),
                "续期必须透传原始 iat；换成当前时间会让 7 天绝对上限永远不生效");
        assertEquals(NOW.plus(EXPIRATION, ChronoUnit.SECONDS), fresh.getExpiresAt().toInstant());
    }

    @Test
    @DisplayName("超过绝对上限：不再续期，让它自然过期")
    void stopsRenewingBeyondAbsoluteLifetime() {
        String token = token(NOW.minus(8, ChronoUnit.DAYS), NOW.plus(1200, ChronoUnit.SECONDS));

        assertFalse(
                service.renewIfNeeded(token, NOW).isPresent(),
                "签发已超过 7 天，不该靠续期无限延命");
    }

    @Test
    @DisplayName("续出来的令牌保留原身份")
    void keepsIdentityAcrossRenewal() {
        String token = token(NOW.minus(1, ChronoUnit.HOURS), NOW.plus(600, ChronoUnit.SECONDS));

        String fresh = service.renewIfNeeded(token, NOW).orElseThrow();

        assertEquals("1", JWT.decode(fresh).getSubject());
        assertEquals("admin", JWT.decode(fresh).getClaim("username").asString());
        assertEquals("ADMIN", JWT.decode(fresh).getClaim("role").asString());
    }

    @Test
    @DisplayName("非法令牌：不续期，也不把异常抛给调用方")
    void ignoresInvalidToken() {
        assertFalse(service.renewIfNeeded("not-a-jwt", NOW).isPresent());
        assertFalse(service.renewIfNeeded("", NOW).isPresent());
    }

    // ---------------------------------------------------------------- 辅助

    private String token(Instant issuedAt, Instant expiresAt) {
        return service.createToken(1L, "admin", "ADMIN", Date.from(issuedAt), Date.from(expiresAt));
    }
}
