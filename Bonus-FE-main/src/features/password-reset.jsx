// Chức năng quên mật khẩu và đặt lại mật khẩu qua email
import { useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { Alert, App, Button, Form, Input, Result } from 'antd';
import { LockOutlined, MailOutlined } from '@ant-design/icons';
import { api } from '@shared/api.js';
import { isEmail, isStrongPassword } from '@shared/lib.js';
import { useAction } from '@shared/ui.jsx';

/* ---------- API ---------- */
const requestReset = (email) => api('/api/auth/forgot-password', { method: 'POST', auth: false, body: { email } });
const resetPassword = (token, newPassword) => api('/api/auth/reset-password', { method: 'POST', auth: false, body: { token, newPassword } });

/* ---------- Bước 1: nhập email để nhận link ---------- */
export function ForgotPasswordForm() {
  const [form] = Form.useForm();
  const [sentMessage, setSentMessage] = useState(null);
  const [submit, loading] = useAction(async ({ email }) => {
    const res = await requestReset(email.trim());
    setSentMessage(res?.message || 'Nếu email đã đăng ký, chúng tôi đã gửi mật khẩu mới qua email.');
  }, { form });

  if (sentMessage) {
    return <Alert type="success" showIcon message="Đã gửi yêu cầu" description={sentMessage} />;
  }
  return (
    <Form form={form} layout="vertical" size="large" requiredMark={false} onFinish={submit}>
      <Form.Item name="email" label="Email đã đăng ký"
        rules={[{ required: true, whitespace: true, message: 'Vui lòng nhập email.' },
          { validator: (_, v) => (!v || isEmail(v.trim()) ? Promise.resolve() : Promise.reject(new Error('Email không hợp lệ.'))) }]}>
        <Input prefix={<MailOutlined />} placeholder="ten@gmail.com" autoComplete="email" />
      </Form.Item>
      <Button type="primary" htmlType="submit" block loading={loading} className="btn-accent">Gửi mật khẩu mới qua email</Button>
    </Form>
  );
}

/* ---------- Bước 2: mở link trong mail, nhập mật khẩu mới ---------- */
export function ResetPasswordForm({ token }) {
  const [form] = Form.useForm();
  const { message } = App.useApp();
  const navigate = useNavigate();
  const [submit, loading] = useAction(async ({ password }) => {
    await resetPassword(token, password);
    message.success('Đặt lại mật khẩu thành công. Hãy đăng nhập bằng mật khẩu mới.');
    navigate('/login', { replace: true });
  }, { form });

  if (!token) {
    return <Result status="warning" title="Link không hợp lệ"
      subTitle="Link đặt lại mật khẩu bị thiếu hoặc sai. Vui lòng yêu cầu link mới."
      extra={<Link to="/forgot">Yêu cầu link mới</Link>} />;
  }
  return (
    <Form form={form} layout="vertical" size="large" requiredMark={false} onFinish={submit}>
      <Form.Item name="password" label="Mật khẩu mới" extra="Tối thiểu 8 ký tự, gồm chữ và số."
        rules={[{ validator: (_, v) => (isStrongPassword(v) ? Promise.resolve() : Promise.reject(new Error('Mật khẩu tối thiểu 8 ký tự, gồm chữ và số.'))) }]}>
        <Input.Password prefix={<LockOutlined />} autoComplete="new-password" />
      </Form.Item>
      <Form.Item name="password2" label="Nhập lại mật khẩu mới" dependencies={['password']}
        rules={[({ getFieldValue }) => ({ validator: (_, v) => (v && v === getFieldValue('password') ? Promise.resolve() : Promise.reject(new Error('Mật khẩu nhập lại không khớp.'))) })]}>
        <Input.Password prefix={<LockOutlined />} autoComplete="new-password" />
      </Form.Item>
      <Button type="primary" htmlType="submit" block loading={loading} className="btn-accent">Đặt lại mật khẩu</Button>
    </Form>
  );
}
