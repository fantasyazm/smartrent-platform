package com.smartrent.framework.web.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.crypto.SecretKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import com.smartrent.common.constant.CacheConstants;
import com.smartrent.common.constant.Constants;
import com.smartrent.common.core.domain.model.LoginUser;
import com.smartrent.common.core.redis.RedisCache;
import com.smartrent.common.utils.ServletUtils;
import com.smartrent.common.utils.StringUtils;
import com.smartrent.common.utils.http.UserAgentUtils;
import com.smartrent.common.utils.ip.AddressUtils;
import com.smartrent.common.utils.ip.IpUtils;
import com.smartrent.common.utils.uuid.IdUtils;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.http.HttpServletRequest;

/**
 * token验证处理
 *
 * @author ruoyi
 */
@Component
public class TokenService
{
    private static final Logger log = LoggerFactory.getLogger(TokenService.class);

    // 令牌自定义标识
    @Value("${token.header}")
    private String header;

    // 令牌秘钥
    @Value("${token.secret}")
    private String secret;

    // 令牌有效期（默认30分钟）
    @Value("${token.expireTime}")
    private int expireTime;

    protected static final long MILLIS_SECOND = 1000;

    protected static final long MILLIS_MINUTE = 60 * MILLIS_SECOND;

    private static final Long MILLIS_MINUTE_TWENTY = 20 * 60 * 1000L;

    @Autowired
    private RedisCache redisCache;

    /**
     * 获取用户身份信息：
     * - 令牌畸形/篡改/签名不匹配/缺 uuid：按匿名请求返回 null（受保护接口返回 401）；
     * - Redis 连接/超时/池满故障（DataAccessException）：向上抛出，由过滤器区分返回 503，绝不误映射为 401 踢出全量在线用户。
     *
     * @return 用户信息
     */
    public LoginUser getLoginUser(HttpServletRequest request)
    {
        // 获取请求携带的令牌
        String token = getToken(request);
        if (StringUtils.isNotEmpty(token))
        {
            Claims claims;
            try
            {
                claims = parseToken(token);
            }
            catch (JwtException | IllegalArgumentException e)
            {
                // 客户端携带过期、篡改或签名不匹配的旧令牌时按匿名请求放行，避免污染后端 ERROR 日志
                log.warn("解析请求令牌失败，已按匿名请求处理: {}", e.getMessage());
                return null;
            }

            String uuid = (String) claims.get(Constants.LOGIN_USER_KEY);
            if (StringUtils.isEmpty(uuid))
            {
                return null;
            }
            String userKey = getTokenKey(uuid);
            try
            {
                return redisCache.getCacheObject(userKey);
            }
            catch (DataAccessException e)
            {
                log.error("查询会话缓存发生 Redis 访问异常，拒绝按未认证 401 处理: {}", e.getMessage());
                throw e;
            }
            catch (Exception e)
            {
                log.error("获取用户信息异常'{}'", e.getMessage());
            }
        }
        return null;
    }

    /**
     * 更新在线用户身份信息（仅在会话键仍存在时写入，避免覆盖或复活已注销会话）
     */
    public void setLoginUser(LoginUser loginUser)
    {
        if (StringUtils.isNotNull(loginUser) && StringUtils.isNotEmpty(loginUser.getToken()))
        {
            refreshTokenIfPresent(loginUser);
        }
    }

    /**
     * 删除用户身份信息
     */
    public void delLoginUser(String token)
    {
        if (StringUtils.isNotEmpty(token))
        {
            String userKey = getTokenKey(token);
            redisCache.deleteObject(userKey);
        }
    }

    /**
     * 创建令牌
     *
     * @param loginUser 用户信息
     * @return 令牌
     */
    public String createToken(LoginUser loginUser)
    {
        String token = IdUtils.fastUUID();
        loginUser.setToken(token);
        setUserAgent(loginUser);
        refreshToken(loginUser);

        Map<String, Object> claims = new HashMap<>();
        claims.put(Constants.LOGIN_USER_KEY, token);
        claims.put(Constants.JWT_USERNAME, loginUser.getUsername());
        return createToken(claims, loginUser.getUsername());
    }

    /**
     * 验证令牌有效期，相差不足20分钟时仅对仍存在的会话执行原子 EXPIRE 续期：
     * 1. 若并发期间会话已被 /logout 删除，EXPIRE 返回 false，绝不通过 SET 复活已注销令牌；
     * 2. 若并发期间管理员刷新了角色权限，EXPIRE 仅延长 TTL，不会用旧 LoginUser 覆盖新权限；
     * 3. 若续期时 Redis 突发异常，降级告警跳过本次续期，不误踢当前已鉴权请求。
     *
     * @param loginUser 登录信息
     */
    public void verifyToken(LoginUser loginUser)
    {
        if (loginUser == null || StringUtils.isEmpty(loginUser.getToken()))
        {
            return;
        }
        long currentExpireTime = loginUser.getExpireTime();
        long currentTime = System.currentTimeMillis();
        if (currentExpireTime - currentTime <= MILLIS_MINUTE_TWENTY)
        {
            String userKey = getTokenKey(loginUser.getToken());
            try
            {
                boolean extended = redisCache.expire(userKey, expireTime, TimeUnit.MINUTES);
                if (extended)
                {
                    loginUser.setExpireTime(currentTime + expireTime * MILLIS_MINUTE);
                }
            }
            catch (DataAccessException e)
            {
                log.warn("会话 TTL 续期发生 Redis 异常，本次跳过续期: {}", e.getMessage());
            }
        }
    }

    /**
     * 首次登录创建或全量写入令牌缓存
     *
     * @param loginUser 登录信息
     */
    public void refreshToken(LoginUser loginUser)
    {
        loginUser.setLoginTime(System.currentTimeMillis());
        loginUser.setExpireTime(loginUser.getLoginTime() + expireTime * MILLIS_MINUTE);
        String userKey = getTokenKey(loginUser.getToken());
        redisCache.setCacheObject(userKey, loginUser, expireTime, TimeUnit.MINUTES);
    }

    /**
     * 仅当会话键存在时更新令牌缓存，防止复活已注销会话
     */
    public boolean refreshTokenIfPresent(LoginUser loginUser)
    {
        if (loginUser == null || StringUtils.isEmpty(loginUser.getToken()))
        {
            return false;
        }
        long now = System.currentTimeMillis();
        loginUser.setLoginTime(now);
        loginUser.setExpireTime(now + expireTime * MILLIS_MINUTE);
        String userKey = getTokenKey(loginUser.getToken());
        return redisCache.setCacheObjectIfPresent(userKey, loginUser, expireTime, TimeUnit.MINUTES);
    }

    /**
     * 设置用户代理信息
     *
     * @param loginUser 登录信息
     */
    public void setUserAgent(LoginUser loginUser)
    {
        String userAgent = ServletUtils.getRequest().getHeader("User-Agent");
        String ip = IpUtils.getIpAddr();
        loginUser.setIpaddr(ip);
        loginUser.setLoginLocation(AddressUtils.getRealAddressByIP(ip));
        loginUser.setBrowser(UserAgentUtils.getBrowser(userAgent));
        loginUser.setOs(UserAgentUtils.getOperatingSystem(userAgent));
    }

    /**
     * 从数据声明生成令牌（附带标准 subject 与 issuedAt 声明）
     *
     * @param claims 数据声明
     * @param subject 用户名主题
     * @return 令牌
     */
    private String createToken(Map<String, Object> claims, String subject)
    {
        return Jwts.builder()
                .claims(claims)
                .subject(subject)
                .issuedAt(new Date())
                .signWith(getSigningKey(), Jwts.SIG.HS512)
                .compact();
    }

    /**
     * 从配置的秘钥派生签名密钥
     */
    private SecretKey getSigningKey()
    {
        try
        {
            MessageDigest digest = MessageDigest.getInstance("SHA-512");
            return Keys.hmacShaKeyFor(digest.digest(secret.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException e)
        {
            throw new IllegalStateException("SHA-512 algorithm not available", e);
        }
    }

    /**
     * 从令牌中获取数据声明
     *
     * @param token 令牌
     * @return 数据声明
     */
    private Claims parseToken(String token)
    {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    /**
     * 从令牌中获取用户名
     *
     * @param token 令牌
     * @return 用户名
     */
    public String getUsernameFromToken(String token)
    {
        Claims claims = parseToken(token);
        String subject = claims.getSubject();
        if (StringUtils.isNotEmpty(subject))
        {
            return subject;
        }
        Object username = claims.get(Constants.JWT_USERNAME);
        return username == null ? null : String.valueOf(username);
    }

    /**
     * 获取请求token（使用前缀长度截取，避免 replace 误替换令牌正文）
     *
     * @param request 请求对象
     * @return token
     */
    private String getToken(HttpServletRequest request)
    {
        String token = request.getHeader(header);
        if (StringUtils.isNotEmpty(token) && token.startsWith(Constants.TOKEN_PREFIX))
        {
            token = token.substring(Constants.TOKEN_PREFIX.length());
        }
        return token;
    }

    private String getTokenKey(String uuid)
    {
        return CacheConstants.LOGIN_TOKEN_KEY + uuid;
    }

    /**
     * 角色权限变更后，刷新所有持有该角色的在线用户权限（仅更新仍在线会话，不复活已注销令牌）
     *
     * @param roleId            变更的角色ID
     * @param permissionService 权限服务
     */
    public void refreshPermissionByRoleId(Long roleId, SysPermissionService permissionService)
    {
        String pattern = CacheConstants.LOGIN_TOKEN_KEY + "*";
        Collection<String> keys = redisCache.keys(pattern);
        if (keys == null || keys.isEmpty())
        {
            return;
        }
        for (String key : keys)
        {
            LoginUser loginUser = redisCache.getCacheObject(key);
            if (loginUser == null || loginUser.getUser() == null || loginUser.getUser().isAdmin())
            {
                continue;
            }
            boolean hasRole = loginUser.getUser().getRoles() != null
                    && loginUser.getUser().getRoles().stream().anyMatch(r -> roleId.equals(r.getRoleId()));
            if (!hasRole)
            {
                continue;
            }
            loginUser.setPermissions(permissionService.getMenuPermission(loginUser.getUser()));
            if (refreshTokenIfPresent(loginUser))
            {
                log.info("角色[{}]权限变更，已刷新在线用户[{}]的权限缓存", roleId, loginUser.getUsername());
            }
        }
    }
}
