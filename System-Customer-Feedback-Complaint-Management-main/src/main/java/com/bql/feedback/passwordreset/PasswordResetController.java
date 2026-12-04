package com.bql.feedback.passwordreset;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

// Chức năng quên mật khẩu và đặt lại mật khẩu qua email
@RestController
@RequestMapping("/api/auth")
public class PasswordResetController {

    private final PasswordResetService passwordResetService;

    public PasswordResetController(PasswordResetService passwordResetService) {
        this.passwordResetService = passwordResetService;
    }

    // Gửi yêu cầu cấp mật khẩu tạm qua email đã đăng ký
    @PostMapping("/forgot-password")
    public ResponseEntity<Map<String, String>> forgotPassword(@RequestBody ForgotPasswordRequestDto request) {
        passwordResetService.requestReset(request == null ? null : request.email());
        return ResponseEntity.ok(Map.of("message",
                "Nếu email đã đăng ký, chúng tôi đã gửi mật khẩu mới qua email. Vui lòng kiểm tra hộp thư (cả mục Spam) để đăng nhập."));
    }

    // Đặt lại mật khẩu mới bằng token xác thực
    @PostMapping("/reset-password")
    public ResponseEntity<Map<String, String>> resetPassword(@RequestBody ResetPasswordWithTokenRequestDto request) {
        if (request == null) {
            passwordResetService.resetPassword(null, null);
        } else {
            passwordResetService.resetPassword(request.token(), request.newPassword());
        }
        return ResponseEntity.ok(Map.of("message", "Đặt lại mật khẩu thành công. Bạn có thể đăng nhập bằng mật khẩu mới."));
    }
}
