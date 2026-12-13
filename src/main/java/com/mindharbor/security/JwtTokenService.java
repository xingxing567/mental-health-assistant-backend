package com.mindharbor.security;

import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.interfaces.DecodedJWT;
import com.auth0.jwt.interfaces.JWTVerifier;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 使用 Java JWT 生成和校验签名令牌，不在业务代码中手工拼接 JWT。 */
@Service
public class JwtTokenService {

    private final Algorithm algorithm;
    private final JWTVerifier verifier;
    private final long expirationSeconds;

    /** 剩余有效期低于这个值就续期，避免每个请求都重签。 */
    private final long renewThresholdSeconds;

    /** 从首次签发算起的绝对上限；超过就不再续，防止活跃用户无限延期。 */
    private final long maxLifetimeSeconds;

    public JwtTokenService(
            @Value("${security.jwt.secret:}") String secret,
            @Value("${security.jwt.expiration-seconds:7200}") long expirationSeconds,
            @Value("${security.jwt.renew-threshold-seconds:1800}") long renewThresholdSeconds,
            @Value("${security.jwt.max-lifetime-seconds:604800}") long maxLifetimeSeconds) {
        if (secret == null
                || secret.isBlank()
                || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("JWT_SECRET 必须配置为至少 32 字节的随机密钥");
        }
        if (expirationSeconds <= 0) {
            throw new IllegalStateException("JWT_EXPIRATION_SECONDS 必须大于 0");
        }
        if (renewThresholdSeconds <= 0 || renewThresholdSeconds >= expirationSeconds) {
            throw new IllegalStateException(
                    "JWT_RENEW_THRESHOLD_SECONDS 必须大于 0 且小于 expiration-seconds");
        }
        if (maxLifetimeSeconds <= 0) {
            throw new IllegalStateException("JWT_MAX_LIFETIME_SECONDS 必须大于 0");
        }
        this.algorithm = Algorithm.HMAC256(secret);
        this.verifier = JWT.require(algorithm).withIssuer("mindharbor").build();
        this.expirationSeconds = expirationSeconds;
        this.renewThresholdSeconds = renewThresholdSeconds;
        this.maxLifetimeSeconds = maxLifetimeSeconds;
    }

    /** 注册与登录时签发 JWT，交给 UserController 写入 Cookie。 */
    public String createToken(Long userId, String username, String role) {
        Date issuedAt = new Date();
        return createToken(
                userId, username, role, issuedAt, new Date(issuedAt.getTime() + expirationSeconds * 1000L));
    }

    /**
     * 签发令牌，显式指定签发与过期时间。
     *
     * <p>续期时必须把**原始 iat** 传进来：如果每次续期都把 iat 换成当前时间，
     * 绝对上限就永远达不到——用户活跃一年，token 也能续一年。
     */
    String createToken(
            Long userId, String username, String role, Date issuedAt, Date expiresAt) {
        return JWT.create()
                .withIssuer("mindharbor")
                .withSubject(String.valueOf(userId))
                .withClaim("username", username)
                .withClaim("role", role)
                .withIssuedAt(issuedAt)
                .withExpiresAt(expiresAt)
                .sign(algorithm);
    }

    /** 剩余有效期不足阈值时返回新令牌，否则返回 empty。 */
    public Optional<String> renewIfNeeded(String token) {
        return renewIfNeeded(token, Instant.now());
    }

    /**
     * 包级可见的续期判断，now 由调用方给定——测试不能依赖真实时钟。
     *
     * <p>三种情况不续：还早、超过绝对上限、令牌里没有 iat（本次上线前签发的老令牌）。
     * 续期失败一律静默返回 empty：续期是锦上添花，不能因此把正常请求打成 500。
     */
    Optional<String> renewIfNeeded(String token, Instant now) {
        try {
            DecodedJWT decoded = verifier.verify(token);
            Date issuedAt = decoded.getIssuedAt();
            Date expiresAt = decoded.getExpiresAt();
            if (issuedAt == null || expiresAt == null) {
                return Optional.empty();
            }
            long remaining = Duration.between(now, expiresAt.toInstant()).toSeconds();
            if (remaining > renewThresholdSeconds) {
                return Optional.empty();
            }
            long age = Duration.between(issuedAt.toInstant(), now).toSeconds();
            if (age > maxLifetimeSeconds) {
                return Optional.empty();
            }
            return Optional.of(createToken(
                    Long.valueOf(decoded.getSubject()),
                    decoded.getClaim("username").asString(),
                    decoded.getClaim("role").asString(),
                    issuedAt,
                    Date.from(now.plusSeconds(expirationSeconds))));
        } catch (RuntimeException exception) {
            return Optional.empty();
        }
    }

    public boolean isValid(String token) {
        try {
            verifier.verify(token);
            return true;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    public String getRole(String token) {
        return verify(token).getClaim("role").asString();
    }

    public Long getUserId(String token) {
        try {
            return Long.valueOf(verify(token).getSubject());
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("JWT 用户身份无效", exception);
        }
    }

    private DecodedJWT verify(String token) {
        return verifier.verify(token);
    }
}
