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
import java.util.Locale;
import java.util.Set;

/**
 * 用户业务：登录校验 + Sa-Token 签发 JWT 令牌 + 令牌状态登记 + 修改口令。
 */
@Service
public class UserService {

    private static final Logger log = LoggerFactory.getLogger(UserService.class);

    /** 单 IP 登录尝试上限：5 分钟 30 次。防分布式撞库，同时给同一 NAT 出口的正常办公留余量 */
    private static final int LOGIN_IP_LIMIT = 30;
    private static final Duration LOGIN_IP_WINDOW = Duration.ofMinutes(5);

    /**
     * 单账号「失败」上限：15 分钟 10 次。
     *
     * 只统计失败：旧实现把成功登录也计入，同一用户连登 5 次就会被锁 5 分钟；
     * 同时攻击者只要对目标账号连试 5 次就能把对方锁住（账号锁定型 DoS）。
     * 现在成功不消耗配额，失败阈值也放宽，并叠加 IP 维度限制。
     */
    private static final int LOGIN_USER_FAIL_LIMIT = 10;
    private static final Duration LOGIN_USER_FAIL_WINDOW = Duration.ofMinutes(15);

    /** 用户不存在时用于「占位校验」的哈希，与真实校验等价代价（启动时计算一次） */
    private static final String DUMMY_HASH = PasswordHasher.hash("timing-equalizer-not-a-real-password");

    /**
     * 弱口令黑名单：种子账号的默认口令 + 常见弱口令。
     * 迁移脚本要求「首次部署后尽快修改默认口令」，但此前系统根本没有改密入口；
     * 这里至少拦住「改成另一个同样弱的口令」。
     */
    private static final Set<String> WEAK_PASSWORDS = Set.of(
            "123456", "12345678", "123456789", "admin123", "password", "passw0rd",
            "qwerty123", "11111111", "00000000", "abc12345", "admin888", "root1234");

    /** 改密限流：10 分钟 5 次，防止旧口令被反复试探 */
    private static final int PWD_LIMIT = 5;
    private static final Duration PWD_WINDOW = Duration.ofMinutes(10);

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private AuditService auditService;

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
     * 限流分两个维度（缺一不可）：
     * - IP 维度：所有尝试都计数，防「遍历用户名」的分布式撞库；
     * - 账号维度：只统计失败，成功登录不消耗配额；不存在的账号用独立键，
     *   避免「探测用户名」消耗真实账号的配额（也避免通过限流状态反推账号是否存在）。
     *
     * 口令策略：新数据为 PBKDF2 哈希；历史明文数据校验通过后自动升级为哈希。
     *
     * @param clientIp 已由 {@link org.example.common.ClientIpResolver} 解析的真实客户端 IP
     */
    public LoginResponse login(LoginRequest loginRequest, String clientIp) {
        String username = loginRequest.getUsername() == null ? "" : loginRequest.getUsername();
        String ip = clientIp == null || clientIp.isBlank() ? "unknown" : clientIp;
        if (!rateLimiter.allow("ticket:rl:login:ip:" + ip, LOGIN_IP_LIMIT, LOGIN_IP_WINDOW)) {
            throw new BusinessException(429, "登录尝试过于频繁，请 5 分钟后再试");
        }

        User user = userMapper.selectOne(
                Wrappers.<User>lambdaQuery().eq(User::getUsername, username));
        // 账号维度限流键：存在的账号与不存在的账号分开，避免互相干扰
        // 用户名可能来自不可信输入，不能原样作为 Redis key；哈希同时限制键长度。
        String userKey = "ticket:rl:login:" + (user == null ? "ghost:" : "user:") + TokenStore.hash(username);
        if (rateLimiter.overLimit(userKey, LOGIN_USER_FAIL_LIMIT, LOGIN_USER_FAIL_WINDOW)) {
            throw new BusinessException(429, "该账号登录失败次数过多，请 15 分钟后再试");
        }
        if (user == null) {
            // 用户不存在时也执行一次等价代价的 PBKDF2 校验：
            // 否则「用户存在」要 ~50ms、「用户不存在」瞬间返回，可据此枚举用户名
            PasswordHasher.matches(loginRequest.getPassword(), DUMMY_HASH);
            rateLimiter.hit(userKey, LOGIN_USER_FAIL_WINDOW);
            return null;
        }
        if (!PasswordHasher.matches(loginRequest.getPassword(), user.getPassword())) {
            rateLimiter.hit(userKey, LOGIN_USER_FAIL_WINDOW);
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
     * 修改当前登录用户的口令。
     *
     * 为什么需要：种子账号口令是 123456 / admin123，迁移脚本要求「首次部署后尽快修改」，
     * 但系统此前没有任何改密入口，只能直连数据库手工改。TokenStore 注释里提到的
     * 「改密后旧 JWT 立即不可用」也因此从来没有真实触发路径。
     *
     * 成功后吊销当前令牌并要求重新登录。
     *
     * 已知限制：JWT 无状态模式下服务端不保存会话，无法枚举「该用户还有哪些令牌」，
     * 因此只能吊销**本次请求携带的**令牌；其他设备上已签发的令牌仍可用至自然过期。
     * 需要「改密即全端下线」时，请开启 {@code app.auth.single-login=true}（登录时登记当前令牌，
     * 旧令牌会被 TokenStatusInterceptor 拦下）。
     *
     * 审计：本方法**不使用** {@code @AuditLog} 切面 —— 切面会把请求参数原样序列化进
     * audit_log.detail，改密请求的明文口令会就此落库。这里手工落审计，只记动作与结果。
     */
    public void changePassword(String oldPassword, String newPassword, String clientIp) {
        Long uid = StpUtil.getLoginIdAsLong();
        if (!rateLimiter.allow("ticket:rl:pwd:" + uid, PWD_LIMIT, PWD_WINDOW)) {
            throw new BusinessException(429, "修改口令过于频繁，请稍后再试");
        }
        User user = userMapper.selectById(uid);
        if (user == null) {
            throw BusinessException.notFound("用户不存在");
        }
        if (!PasswordHasher.matches(oldPassword, user.getPassword())) {
            audit("user.password_change", uid, user.getUsername(), false, clientIp, "原口令校验失败");
            throw new BusinessException(400, "原口令不正确");
        }
        if (oldPassword.equals(newPassword)) {
            throw new BusinessException(400, "新口令不能与原口令相同");
        }
        validateStrength(newPassword);

        int updated = userMapper.update(null, Wrappers.<User>lambdaUpdate()
                .eq(User::getId, uid)
                // 并发改密时，只有仍持有本次验证的旧哈希才能更新成功。
                .eq(User::getPassword, user.getPassword())
                .set(User::getPassword, PasswordHasher.hash(newPassword)));
        if (updated != 1) {
            throw new BusinessException(409, "口令已变更，请使用最新口令后重试");
        }
        userCache.evict(uid);
        log.info("账号 {} 口令已修改", user.getUsername());

        audit("user.password_change", uid, user.getUsername(), true, clientIp, "口令已修改（参数不落库）");

        // 吊销本次令牌并退出：改密后必须重新登录
        String token = StpUtil.getTokenValue();
        if (token != null) {
            tokenStore.logout(uid, TokenStore.hash(token), remainingTokenTtl());
        }
        StpUtil.logout();
    }

    private void validateStrength(String newPassword) {
        if (WEAK_PASSWORDS.contains(newPassword.toLowerCase(Locale.ROOT))) {
            throw new BusinessException(400, "新口令过于简单，请更换");
        }
        // 全数字或全同字符的口令太容易被撞库
        if (newPassword.chars().allMatch(Character::isDigit)) {
            throw new BusinessException(400, "新口令不能为纯数字");
        }
        if (newPassword.chars().distinct().count() <= 2) {
            throw new BusinessException(400, "新口令字符过于单一，请更换");
        }
    }

    /** 手工落审计：只记动作与结果，不记任何口令内容。 */
    private void audit(String action, Long uid, String username, boolean success, String clientIp, String detail) {
        try {
            auditService.record(uid, username, action, "user", String.valueOf(uid),
                    success, clientIp, detail);
        } catch (Exception e) {
            log.warn("改密审计落库失败（不影响主流程）：{}", e.getMessage());
        }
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
