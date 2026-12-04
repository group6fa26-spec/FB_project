// FEATURE: Cư dân mở lại phiếu khi chưa hài lòng (SC-11). Tối đa MAX_REOPEN lần (lần 3 tự động chuyển cấp lên Quản lý).
import { Alert, App, Button, Form, Input } from 'antd';
import { api } from '@shared/api.js';
import { useAction } from '@shared/ui.jsx';
import { MAX_REOPEN } from '@entities/ticket.jsx';

const reopenTicket = (id, reason) => api(`/api/feedbacks/${id}/reopen`, { method: 'POST', body: { reason } });

export function ReopenForm({ ticket, onDone }) {
  const [form] = Form.useForm();
  const { message } = App.useApp();
  const count = ticket.reopenCount ?? ticket.reopen_count ?? 0;
  const nextCount = count + 1;
  const isFinalReopen = nextCount >= MAX_REOPEN;

  const [submit, loading] = useAction(
    async (v) => {
      const res = await reopenTicket(ticket.id, v.reason.trim());
      if (res?.escalated || isFinalReopen) {
        message.warning(`Phiếu đã mở lại lần ${MAX_REOPEN}/${MAX_REOPEN} và tự động chuyển lên Quản lý cấp trên xử lý.`, 5);
      } else {
        message.success(`Phiếu đã được mở lại (lần ${nextCount}/${MAX_REOPEN}) để xử lý lại như phiếu mới.`);
      }
      form.resetFields();
      return res;
    },
    { form, onDone },
  );

  return (
    <Form form={form} layout="vertical" onFinish={submit}>
      <p className="mu" style={{ marginTop: 0 }}>
        Chưa hài lòng? Bạn có thể mở lại phiếu để xử lý lại từ đầu (đã mở lại <b>{count}/{MAX_REOPEN}</b> lần).
      </p>
      {isFinalReopen && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={`Đây là lần mở lại cuối cùng (lần ${MAX_REOPEN}/${MAX_REOPEN}) — phiếu sẽ tự động được chuyển lên Quản lý cấp trên xử lý.`}
        />
      )}
      <Form.Item name="reason" label="Lý do mở lại" rules={[{ required: true, min: 5, message: 'Vui lòng nêu lý do (tối thiểu 5 ký tự).' }]}>
        <Input.TextArea rows={2} placeholder="Mô tả vấn đề chưa được giải quyết..." />
      </Form.Item>
      <Button danger={isFinalReopen} htmlType="submit" loading={loading}>
        {isFinalReopen ? `Mở lại & chuyển lên Quản lý (${nextCount}/${MAX_REOPEN})` : `Mở lại phiếu (${nextCount}/${MAX_REOPEN})`}
      </Button>
    </Form>
  );
}
