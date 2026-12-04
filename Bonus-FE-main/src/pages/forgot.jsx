// Chức năng trang quên mật khẩu (nhập email để nhận mật khẩu tạm)
import { Link } from 'react-router-dom';
import { Page } from '@shared/ui.jsx';
import { AuthShell } from '@widgets/auth-shell.jsx';
import { ForgotPasswordForm } from '@features/password-reset.jsx';

export function ForgotPage() {
  return (
    <Page>
      <AuthShell title="Quên mật khẩu" subtitle="Nhập email bạn đã đăng ký, chúng tôi sẽ gửi mật khẩu mới về email của bạn."
        footer={<Link to="/login">← Về đăng nhập</Link>}>
        <ForgotPasswordForm />
      </AuthShell>
    </Page>
  );
}
