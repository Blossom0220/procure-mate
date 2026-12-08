package com.procuremate.common.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;

/**
 * JWT 签发与解析（HS256）。载荷含 userId / username / role / deptCode / visibleCategories。
 *
 * <p>{@code visibleCategories} 放进 token：数据权限是每次查询都要用的，
 * 每请求回查数据库会放大主键压力；代价是调整权限后需重新登录（可接受，token 有效期 8 小时）。
 */
@Service
public class JwtService {

    private final SecretKey key;
    private final long expireSeconds;

    public JwtService(@Value("${app.jwt.secret}") String secret,
                      @Value("${app.jwt.expire-seconds:28800}") long expireSeconds) {
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expireSeconds = expireSeconds;
    }

    public long expireSeconds() {
        return expireSeconds;
    }

    public String issue(AuthPrincipal p) {
        long now = System.currentTimeMillis();
        var builder = Jwts.builder()
                .subject(String.valueOf(p.userId()))
                .claim("username", p.username())
                .claim("role", p.role())
                .claim("deptCode", p.deptCode())
                .issuedAt(new Date(now))
                .expiration(new Date(now + expireSeconds * 1000L));
        if (p.visibleCategories() != null && !p.visibleCategories().isEmpty()) {
            builder.claim("visibleCategories", p.visibleCategories());
        }
        return builder.signWith(key).compact();
    }

    /**
     * 解析并校验 token。
     *
     * @throws JwtException token 无效或过期
     */
    @SuppressWarnings("unchecked")
    public AuthPrincipal parse(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
        List<String> visible = claims.get("visibleCategories", List.class);
        return new AuthPrincipal(
                Long.valueOf(claims.getSubject()),
                claims.get("username", String.class),
                claims.get("role", String.class),
                claims.get("deptCode", String.class),
                visible == null ? List.of() : List.copyOf(visible));
    }
}
