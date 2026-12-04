package com.bql.feedback.passwordreset;

import com.bql.feedback.exception.BusinessException;
import com.bql.feedback.model.AccountStatus;
import com.bql.feedback.model.Customer;
import com.bql.feedback.model.UserAccount;
import com.bql.feedback.repository.CustomerRepository;
import com.bql.feedback.repository.UserAccountRepository;
import com.bql.feedback.service.AuthService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;

// Chức năng xử lý nghiệp vụ quên mật khẩu và đặt lại mật khẩu
@Service
public class PasswordResetService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);

    private final CustomerRepository customerRepository;
    private final UserAccountRepository userAccountRepository;
    private final PasswordResetTokenRepository tokenRepository;
    private final PasswordResetMailService mailService;
    private final PasswordEncoder passwordEncoder;
    private final String frontendResetUrl;
    private final long expirationMinutes;
    private final int maxRequestsPerHour;

    public PasswordResetService(
            CustomerRepository customerRepository,
            UserAccountRepository userAccountRepository,
            PasswordResetTokenRepository tokenRepository,
            PasswordResetMailService mailService,
            PasswordEncoder passwordEncoder,
            @Value("${app.password-reset.frontend-url:http://localhost:5173/reset-password}") String frontendResetUrl,
            @Value("${app.password-reset.expiration-minutes:30}") long expirationMinutes,
            @Value("${app.password-reset.max-requests-per-hour:3}") int maxRequestsPerHour
    ) {
        this.customerRepository = customerRepository;
        this.userAccountRepository = userAccountRepository;
        this.tokenRepository = tokenRepository;
        this.mailService = mailService;
        this.passwordEncoder = passwordEncoder;
        this.frontendResetUrl = frontendResetUrl;
        this.expirationMinutes = expirationMinutes;
        this.maxRequestsPerHour = maxRequestsPerHour;
    }

    /**
     * Bước 1: khách nhập email. Luôn "thành công" ra ngoài (kể cả email không tồn tại)
     * để kẻ xấu không dò được email nào đã đăng ký.
     */
    @Transactional
    public void requestReset(String rawEmail) {
        if (rawEmail == null || rawEmail.isBlank()) {
            throw new BusinessException("Email không được để trống");
        }
        String email = rawEmail.trim();

        Customer customer = customerRepository.findByEmailIgnoreCase(email).orElse(null);
        if (customer == null) {
            log.warn("[PasswordReset] No resident found with email '{}' -> skipping email", email);
            return;
        }
        if (!customer.isActive()) {
            log.warn("[PasswordReset] Resident id={} is inactive -> skipping email", customer.getId());
            return;
        }
        UserAccount account = userAccountRepository.findByCustomerId(customer.getId()).orElse(null);
        // Cho phép tài khoản đã duyệt (APPROVED) và đang chờ duyệt (PENDING).
        // Không gửi cho tài khoản bị từ chối (REJECTED) hoặc vô hiệu hóa (DISABLED).
        if (account == null) {
            log.warn("[PasswordReset] Resident id={} has no login account -> skipping email", customer.getId());
            return;
        }
        if (account.isDeleted() || !canResetPassword(account.getAccountStatus())) {
            log.warn("[PasswordReset] Account '{}' has status {} (deleted={}) -> skipping email",
                    account.getUsername(), account.getAccountStatus(), account.isDeleted());
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        if (tokenRepository.countByUserAccountIdAndCreatedAtAfter(account.getId(), now.minusHours(1)) >= maxRequestsPerHour) {
            log.warn("[PasswordReset] Account '{}' exceeded {} requests/hour -> skipping email",
                    account.getUsername(), maxRequestsPerHour);
            return; // chống spam hộp thư của khách
        }

        tokenRepository.invalidateAllForAccount(account.getId(), now);
        // Ghi nhận 1 lượt yêu cầu trong giờ để giữ giới hạn maxRequestsPerHour
        PasswordResetToken auditToken = new PasswordResetToken(hash(generateToken()), account.getId(), now, now.plusMinutes(expirationMinutes));
        auditToken.setUsedAt(now);
        tokenRepository.save(auditToken);

        String temporaryPassword = generateTemporaryPassword();
        account.setPassword(passwordEncoder.encode(temporaryPassword));
        account.setMustChangePassword(false);
        userAccountRepository.save(account);

        log.info("[PasswordReset] Generated temporary password for account '{}', sending email...", account.getUsername());
        mailService.sendTemporaryPassword(customer.getEmail(), customer.getFullName(), account.getUsername(), temporaryPassword);
    }

    /** Bước 2: khách mở link, nhập mật khẩu mới. */
    @Transactional
    public void resetPassword(String rawToken, String newPassword) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new BusinessException("Link đặt lại mật khẩu không hợp lệ");
        }
        if (newPassword == null || newPassword.length() < AuthService.MIN_PASSWORD_LENGTH) {
            throw new BusinessException("Mật khẩu mới phải có ít nhất " + AuthService.MIN_PASSWORD_LENGTH + " ký tự");
        }

        LocalDateTime now = LocalDateTime.now();
        PasswordResetToken token = tokenRepository.findByTokenHash(hash(rawToken.trim()))
                .filter(t -> t.isUsable(now))
                .orElseThrow(() -> new BusinessException("Link đặt lại mật khẩu không hợp lệ hoặc đã hết hạn"));

        UserAccount account = userAccountRepository.findById(token.getUserAccountId())
                .orElseThrow(() -> new BusinessException("Link đặt lại mật khẩu không hợp lệ hoặc đã hết hạn"));

        account.setPassword(passwordEncoder.encode(newPassword));
        account.setMustChangePassword(false);
        userAccountRepository.save(account);

        tokenRepository.invalidateAllForAccount(account.getId(), now);
    }

    /** Muốn đổi trạng thái nào được quên mật khẩu thì sửa ở đây. */
    private static boolean canResetPassword(AccountStatus status) {
        return status == AccountStatus.APPROVED || status == AccountStatus.PENDING;
    }

    private static String generateToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String generateTemporaryPassword() {
        final String upper = "ABCDEFGHJKLMNPQRSTUVWXYZ";
        final String lower = "abcdefghijkmnopqrstuvwxyz";
        final String digits = "23456789";
        final String all = upper + lower + digits;
        char[] chars = new char[10];
        chars[0] = upper.charAt(RANDOM.nextInt(upper.length()));
        chars[1] = lower.charAt(RANDOM.nextInt(lower.length()));
        chars[2] = digits.charAt(RANDOM.nextInt(digits.length()));
        for (int i = 3; i < chars.length; i++) {
            chars[i] = all.charAt(RANDOM.nextInt(all.length()));
        }
        for (int i = chars.length - 1; i > 0; i--) {
            int j = RANDOM.nextInt(i + 1);
            char tmp = chars[i];
            chars[i] = chars[j];
            chars[j] = tmp;
        }
        return new String(chars);
    }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
