package com.bql.feedback.security;

import com.bql.feedback.exception.TooManyRequestsException;
import com.bql.feedback.service.AuditService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class LoginAttemptService {

    private final int maxAttempts;
    private final long lockSeconds;
    private final Clock clock;
    private final ConcurrentHashMap<String, AttemptState> attempts = new ConcurrentHashMap<>();

    @Autowired(required = false)
    private AuditService auditService;

    @Autowired
    public LoginAttemptService(
            @Value("${app.security.login.max-failed-attempts:5}") int maxAttempts,
            @Value("${app.security.login.lock-minutes:15}") long lockMinutes,
            @Value("${app.security.login.lock-seconds:30}") long lockSeconds
    ) {
        this(maxAttempts, lockSeconds > 0 ? Duration.ofSeconds(lockSeconds) : Duration.ofMinutes(lockMinutes), Clock.systemUTC());
    }

    public LoginAttemptService(int maxAttempts, long lockMinutes) {
        this(maxAttempts, Duration.ofMinutes(lockMinutes), Clock.systemUTC());
    }

    LoginAttemptService(int maxAttempts, long lockMinutes, Clock clock) {
        this(maxAttempts, Duration.ofMinutes(lockMinutes), clock);
    }

    LoginAttemptService(int maxAttempts, Duration lockDuration, Clock clock) {
        if (maxAttempts <= 0) {
            throw new IllegalStateException("app.security.login.max-failed-attempts phải lớn hơn 0");
        }
        if (lockDuration == null || lockDuration.isZero() || lockDuration.isNegative()) {
            throw new IllegalStateException("Thời gian khóa tạm phải lớn hơn 0");
        }
        this.maxAttempts = maxAttempts;
        this.lockSeconds = lockDuration.getSeconds();
        this.clock = clock;
    }

    private record AttemptState(int failedCount, Instant lockedUntil, int lockoutCount) {
    }

    public record FailureOutcome(
            int failedCount,
            int maxAttempts,
            int remainingAttempts,
            boolean temporarilyLocked,
            boolean permanentlyLocked,
            long retryAfterSeconds,
            int lockoutCount
    ) {
    }

    public long getLockSeconds() {
        return lockSeconds;
    }

    public String getLockDurationLabel() {
        if (lockSeconds < 60) {
            return lockSeconds + " giây";
        }
        if (lockSeconds % 60 == 0) {
            return (lockSeconds / 60) + " phút";
        }
        return (lockSeconds / 60) + " phút " + (lockSeconds % 60) + " giây";
    }

    public void checkAllowed(String username) {
        String key = normalizeKey(username);
        if (key == null) {
            return;
        }
        AttemptState state = attempts.get(key);
        if (state == null || state.lockedUntil() == null) {
            return;
        }
        Instant now = clock.instant();
        if (now.isBefore(state.lockedUntil())) {
            long remainingMillis = Duration.between(now, state.lockedUntil()).toMillis();
            long retryAfterSeconds = Math.max(1L, (remainingMillis + 999L) / 1000L);
            throw new TooManyRequestsException(
                    "Tài khoản tạm bị khóa " + getLockDurationLabel()
                            + " do đăng nhập sai quá nhiều lần. Vui lòng thử lại sau.",
                    retryAfterSeconds
            );
        }
        // Hết thời gian khóa tạm: mở lại nhưng giữ nguyên lockoutCount để theo dõi đợt sai tiếp theo
        attempts.replace(key, state, new AttemptState(0, null, state.lockoutCount()));
    }

    public FailureOutcome recordFailure(String username) {
        String key = normalizeKey(username);
        if (key == null) {
            return new FailureOutcome(0, maxAttempts, maxAttempts, false, false, 0, 0);
        }
        Instant now = clock.instant();
        AttemptState updated = attempts.compute(key, (k, existing) -> {
            int count;
            int prevLockoutCount;
            if (existing == null) {
                count = 1;
                prevLockoutCount = 0;
            } else if (existing.lockedUntil() != null && !now.isBefore(existing.lockedUntil())) {
                // Hết thời gian khóa tạm đợt trước, bắt đầu đếm đợt sai mới
                count = 1;
                prevLockoutCount = existing.lockoutCount();
            } else {
                count = existing.failedCount() + 1;
                prevLockoutCount = existing.lockoutCount();
            }

            if (count >= maxAttempts) {
                int newLockoutCount = prevLockoutCount + 1;
                if (newLockoutCount == 1) {
                    // Đợt 1: khóa tạm lockSeconds giây
                    return new AttemptState(count, now.plusSeconds(lockSeconds), newLockoutCount);
                }
                // Đợt 2 trở đi: đánh dấu vượt quá 2 đợt -> khóa tài khoản, yêu cầu xuống BQL mở lại
                return new AttemptState(count, null, newLockoutCount);
            }
            return new AttemptState(count, null, prevLockoutCount);
        });

        boolean permanentlyLocked = updated.failedCount() >= maxAttempts && updated.lockoutCount() >= 2;
        boolean temporarilyLocked = updated.lockedUntil() != null;
        long retryAfterSeconds = temporarilyLocked
                ? Math.max(1L, (Duration.between(now, updated.lockedUntil()).toMillis() + 999L) / 1000L)
                : 0L;
        int remaining = Math.max(0, maxAttempts - updated.failedCount());

        if (auditService != null && permanentlyLocked) {
            auditService.record(
                    key,
                    "LOGIN_PERMANENTLY_LOCKED",
                    "user_accounts:" + key,
                    AuditService.resolveClientIp(),
                    "LOCKED",
                    "Khóa tài khoản vĩnh viễn sau 2 đợt đăng nhập sai liên tiếp, yêu cầu xuống BQL mở lại"
            );
        } else if (auditService != null && temporarilyLocked && updated.failedCount() == maxAttempts) {
            auditService.record(
                    key,
                    "LOGIN_LOCKED",
                    "user_accounts:" + key,
                    AuditService.resolveClientIp(),
                    "LOCKED",
                    "Khóa tạm " + getLockDurationLabel() + " sau " + updated.failedCount() + " lần đăng nhập sai"
            );
        }

        return new FailureOutcome(
                updated.failedCount(),
                maxAttempts,
                remaining,
                temporarilyLocked,
                permanentlyLocked,
                retryAfterSeconds,
                updated.lockoutCount()
        );
    }

    public void recordSuccess(String username) {
        String key = normalizeKey(username);
        if (key != null) {
            attempts.remove(key);
        }
    }

    private String normalizeKey(String username) {
        if (username == null || username.isBlank()) {
            return null;
        }
        return username.trim().toLowerCase(Locale.ROOT);
    }
}
