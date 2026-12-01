package org.example.service;

import cn.dev33.satoken.stp.StpUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.example.common.BusinessException;
import org.example.common.PasswordHasher;
import org.example.common.RateLimiter;
import org.example.common.TokenStore;
import org.example.common.UserCache;
import org.example.dto.LoginRequest;
import org.example.dto.LoginResponse;
import org.example.entity.User;
import org.example.mapper.UserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * 用户业务：登录校验 + Sa-Token 签发 JWT 令牌 + 令牌状态登记。
 */
@Service
public class UserService {

    private static final Logger log = LoggerFactory.getLogger(UserService.class);

    /** 登录防爆破：同一账号 5 分钟内最多 5 次尝试 */
    private static final int LOGIN_LIMIT = 5;
    private static final Duration LOGIN_WINDOW = Duration.ofMinutes(5);

    /** 用户不存在时用于「占位校验」的哈希，与真实校验等价代价（启动时计算一次） */
    private static final String DUMMY_HASH = PasswordHasher.hash("timing-equalizer-not-a-real-password");

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private UserCache userCache;

    @Autowired
    private TokenStore tokenStore;

    @Autowired
    private RateLimiter rateLimiter;

    /** 与 sa-token.timeout 保持一致，作为剩余有效期不可知时的兜底 TTL */
    @Value("${sa-token.timeout:604800}")
    private long tokenTimeoutSeconds;

    /**
     * 登录：限流 → 校验用户名密码 → 签发 JWT → 登记令牌状态。
     * 失败返回 null，由 Controller 转成 401 响应。
     *
     * 口令策略：新数据为 PBKDF2 哈希；历史明文数据校验通过后自动升级为哈希。
     */
    public LoginResponse login(LoginRequest loginRequest) {
        String username = loginRequest.getUsername() == null ? "" : loginRequest.getUsername();
        if (!rateLimiter.allow("ticket:rl:login:" + username, LOGIN_LIMIT, LOGIN_WINDOW)) {
            throw new BusinessException(429, "登录尝试过于频繁，请 5 分钟后再试");
        }

        User user = userMapper.selectOne(
                Wrappers.<User>lambdaQuery().eq(User::getUsername, username));
        if (user == null) {
            // 用户不存在时也执行一次等价代价的 PBKDF2 校验：
            // 否则「用户存在」要 ~50ms、「用户不存在」瞬间返回，可据此枚举用户名
            PasswordHasher.matches(loginRequest.getPassword(), DUMMY_HASH);
            return null;
        }
        if (!PasswordHasher.matches(loginRequest.getPassword(), user.getPassword())) {
            return null;
        }
        upgradeLegacyPlainPassword(user, loginRequest.getPassword());

        // Sa-Token JWT 无状态模式：login 后 getTokenValue 即为 JWT
        StpUtil.login(user.getId());
        String token = StpUtil.getTokenValue();
        // 单端登录未开启时不登记「当前令牌」，避免每次登录都写一条 7 天的 Redis 记录却从不使用
        if (tokenStore.isSingleLoginEnabled()) {
            tokenStore.registerLogin(user.getId(), TokenStore.hash(token),
                    Duration.ofSeconds(tokenTimeoutSeconds));
        }

        return new LoginResponse(token, user.getId(), user.getUsername(), user.getRealName(), user.getRole());
    }

    /**
     * 退出登录：JWT 无状态模式下仅清客户端是无效的，
     * 必须把当前令牌写入 Redis 黑名单，直到其自然过期。
     * 黑名单 TTL 取令牌的「剩余」有效期（而非固定 7 天），减少 Redis 无谓驻留。
     */
    public void logout() {
        String token = StpUtil.getTokenValue();
        Long userId = StpUtil.getLoginIdAsLong();
        if (token != null) {
            tokenStore.logout(userId, TokenStore.hash(token), remainingTokenTtl());
        }
        StpUtil.logout();
    }

    private Duration remainingTokenTtl() {
        long remaining = StpUtil.getTokenTimeout();
        if (remaining <= 0) {
            remaining = tokenTimeoutSeconds;
        }
        return Duration.ofSeconds(Math.max(remaining, 1));
    }

    /**
     * 明文口令透明升级：只写 password 一列，不回写整行实体。
     * 即使升级失败（例如 password 列尚未扩长）也不影响本次登录，只记录告警，下次登录会重试。
     */
    private void upgradeLegacyPlainPassword(User user, String rawPassword) {
        if (PasswordHasher.isHashed(user.getPassword())) {
            return;
        }
        try {
            String hashed = PasswordHasher.hash(rawPassword);
            userMapper.update(null, Wrappers.<User>lambdaUpdate()
                    .eq(User::getId, user.getId())
                    .set(User::getPassword, hashed));
            userCache.evict(user.getId());
            log.info("账号 {} 的口令已从明文升级为 PBKDF2 哈希", user.getUsername());
        } catch (Exception e) {
            log.warn("账号 {} 口令升级失败（本次登录不受影响）：{}", user.getUsername(), e.getMessage());
        }
    }
}
