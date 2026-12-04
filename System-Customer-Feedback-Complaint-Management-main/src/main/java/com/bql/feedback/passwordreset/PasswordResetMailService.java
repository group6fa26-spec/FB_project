package com.bql.feedback.passwordreset;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;

// Chức năng gửi email quên mật khẩu qua Gmail SMTP
@Service
public class PasswordResetMailService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetMailService.class);

    private final JavaMailSender mailSender;
    private final String fromAddress;
    private final String fromName;

    public PasswordResetMailService(
            ObjectProvider<JavaMailSender> mailSender,
            @Value("${app.mail.from:${spring.mail.username:no-reply@example.com}}") String fromAddress,
            @Value("${app.mail.from-name:Sunrise Apartment Management}") String fromName,
            @Value("${spring.mail.username:}") String smtpUsername
    ) {
        // Chưa điền MAIL_USERNAME thì coi như chưa cấu hình SMTP
        this.mailSender = smtpUsername.isBlank() ? null : mailSender.getIfAvailable();
        this.fromAddress = fromAddress;
        this.fromName = fromName;
        if (this.mailSender == null) {
            log.warn("[PasswordReset] Gmail SMTP not configured (MAIL_USERNAME/MAIL_PASSWORD blank) -> skipping real email, logging output only.");
        } else {
            log.info("[PasswordReset] SMTP mail sender configured for {}", smtpUsername);
        }
    }

    /** Gửi mật khẩu tạm thời bất đồng bộ để API trả về ngay. */
    @Async
    public void sendTemporaryPassword(String toEmail, String fullName, String username, String temporaryPassword) {
        if (mailSender == null) {
            log.warn("[PasswordReset] SMTP not configured - temporary password for {} ({}): {}", maskEmail(toEmail), username, temporaryPassword);
            return;
        }
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
            helper.setFrom(fromAddress, fromName);
            helper.setTo(toEmail);
            helper.setSubject("Mật khẩu mới để đăng nhập");
            helper.setText(buildTemporaryPasswordHtml(fullName, username, temporaryPassword), true);
            mailSender.send(message);
            log.info("[PasswordReset] Sent temporary password email to {}", maskEmail(toEmail));
        } catch (MessagingException | java.io.UnsupportedEncodingException | org.springframework.mail.MailException e) {
            log.error("[PasswordReset] Failed to send email to {}: {}", maskEmail(toEmail), e.getMessage(), e);
        }
    }

    /** Gửi bất đồng bộ để API trả về ngay, không bắt người dùng chờ SMTP. */
    @Async
    public void sendResetLink(String toEmail, String fullName, String resetLink, long expiresInMinutes) {
        if (mailSender == null) {
            // Chưa cấu hình spring.mail.* (ví dụ khi chạy local/test): in link ra log để vẫn test được luồng.
            log.warn("[PasswordReset] SMTP not configured - reset link for {}: {}", maskEmail(toEmail), resetLink);
            return;
        }
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
            helper.setFrom(fromAddress, fromName);
            helper.setTo(toEmail);
            helper.setSubject("Yêu cầu đặt lại mật khẩu");
            helper.setText(buildHtml(fullName, resetLink, expiresInMinutes), true);
            mailSender.send(message);
            log.info("[PasswordReset] Sent password reset link email to {}", maskEmail(toEmail));
        } catch (MessagingException | java.io.UnsupportedEncodingException | org.springframework.mail.MailException e) {
            log.error("[PasswordReset] Failed to send email to {}: {}", maskEmail(toEmail), e.getMessage(), e);
        }
    }

    private String buildTemporaryPasswordHtml(String fullName, String username, String temporaryPassword) {
        String name = fullName == null || fullName.isBlank() ? "bạn" : escape(fullName);
        String safeUser = username == null ? "" : escape(username);
        String safePass = escape(temporaryPassword);
        return """
                <div style="font-family:Arial,sans-serif;max-width:520px;margin:auto;color:#222">
                  <h2 style="color:#1677ff">Cấp lại mật khẩu đăng nhập</h2>
                  <p>Xin chào %s,</p>
                  <p>Chúng tôi nhận được yêu cầu cấp lại mật khẩu cho tài khoản <b>%s</b>.</p>
                  <p>Mật khẩu mới của bạn là:</p>
                  <p style="text-align:center;margin:24px 0">
                    <span style="display:inline-block;background:#f5f7fa;border:1px solid #d9e1ec;padding:12px 24px;border-radius:6px;font-size:20px;font-weight:bold;letter-spacing:2px;color:#111">%s</span>
                  </p>
                  <p>Bạn có thể dùng mật khẩu này để đăng nhập và sử dụng hệ thống ngay. Nếu muốn, bạn có thể đổi sang mật khẩu khác trong phần tài khoản bất kỳ lúc nào.</p>
                  <p style="font-size:12px;color:#888">Nếu bạn không yêu cầu cấp lại mật khẩu, hãy liên hệ Ban quản lý ngay để được hỗ trợ.</p>
                </div>
                """.formatted(name, safeUser, safePass);
    }

    private String buildHtml(String fullName, String resetLink, long expiresInMinutes) {
        String name = fullName == null || fullName.isBlank() ? "bạn" : escape(fullName);
        return """
                <div style="font-family:Arial,sans-serif;max-width:520px;margin:auto;color:#222">
                  <h2 style="color:#1677ff">Đặt lại mật khẩu</h2>
                  <p>Xin chào %s,</p>
                  <p>Chúng tôi nhận được yêu cầu đặt lại mật khẩu cho tài khoản của bạn.
                     Bấm vào nút dưới đây để tạo mật khẩu mới:</p>
                  <p style="text-align:center;margin:28px 0">
                    <a href="%s" style="background:#1677ff;color:#fff;padding:12px 24px;border-radius:6px;text-decoration:none">
                      Đặt lại mật khẩu</a>
                  </p>
                  <p>Link có hiệu lực trong <b>%d phút</b> và chỉ dùng được một lần.</p>
                  <p>Nếu bạn không yêu cầu, hãy bỏ qua email này — mật khẩu của bạn sẽ không thay đổi.</p>
                  <hr style="border:none;border-top:1px solid #eee">
                  <p style="font-size:12px;color:#888">Nếu nút không bấm được, hãy copy link sau vào trình duyệt:<br>%s</p>
                </div>
                """.formatted(name, resetLink, expiresInMinutes, resetLink);
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String maskEmail(String email) {
        int at = email.indexOf('@');
        return at <= 1 ? "***" + email.substring(Math.max(at, 0)) : email.charAt(0) + "***" + email.substring(at);
    }
}
