// FEATURE: CS Staff / Manager gộp phiếu trùng vào phiếu gốc (POST /api/feedbacks/{id}/merge).
import { useEffect, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { Alert, Button, Card, Form, Input, Select, Space, Tag } from 'antd';
import { useAction } from '@shared/ui.jsx';
import { listTickets, locationText, mergeTicket } from '@entities/ticket.jsx';
import './features.css';

const FINAL_STATUSES = ['Closed', 'Rejected', 'Merged'];

export function MergeCard({ ticket: c, user, onDone }) {
  const [form] = Form.useForm();
  const [allTickets, setAllTickets] = useState([]);
  const [loadingTickets, setLoadingTickets] = useState(false);

  const canMerge = user?.role === 'cs_staff' || user?.role === 'manager';
  const basePath = user?.role === 'manager' ? '/manager/complaints' : '/staff/complaints';
  const suspected = useMemo(
    () => (Array.isArray(c.suspectedDuplicateIds) ? c.suspectedDuplicateIds.filter((id) => id !== c.id) : []),
    [c.id, c.suspectedDuplicateIds],
  );
  const suspectedSet = useMemo(() => new Set(suspected), [suspected]);

  useEffect(() => {
    if (!canMerge || FINAL_STATUSES.includes(c.status) || c.duplicateCount > 0) return;
    let cancelled = false;
    setLoadingTickets(true);
    listTickets()
      .then((list) => {
        if (!cancelled) setAllTickets(Array.isArray(list) ? list : []);
      })
      .catch(() => {})
      .finally(() => {
        if (!cancelled) setLoadingTickets(false);
      });
    return () => { cancelled = true; };
  }, [canMerge, c.id, c.status, c.duplicateCount]);

  useEffect(() => {
    form.setFieldsValue({ originalFeedbackId: suspected[0] ?? undefined, note: '' });
  }, [form, c.id, suspected]);

  const [submit, loading] = useAction(
    (v) => mergeTicket(c.id, {
      originalFeedbackId: Number(v.originalFeedbackId),
      note: (v.note || '').trim() || undefined,
    }),
    { form, success: 'Đã gộp phiếu trùng vào phiếu gốc.', onDone },
  );

  if (!canMerge) return null;

  if (c.status === 'Merged' && c.duplicateOfId) {
    return (
      <Card title={<>Gộp phiếu trùng lặp <span className="uc">BE</span></>} className="lift">
        <Alert
          type="info"
          showIcon
          message="Phiếu này đã được gộp vào phiếu gốc"
          description={(
            <Space style={{ marginTop: 4 }}>
              <span>Xem phiếu gốc đang xử lý:</span>
              <Link to={`${basePath}/${c.duplicateOfId}`}>
                <Tag color="blue">Phiếu #{c.duplicateOfId}</Tag>
              </Link>
            </Space>
          )}
        />
      </Card>
    );
  }

  if (FINAL_STATUSES.includes(c.status)) return null;

  if (c.duplicateCount > 0) {
    return (
      <Card title={<>Gộp phiếu trùng lặp <span className="uc">BE</span></>} className="lift">
        <Alert
          type="info"
          showIcon
          message={`Phiếu này đang là phiếu gốc (đã gộp ${c.duplicateCount} phiếu trùng)`}
          description="Phiếu đã chứa các phiếu trùng được gộp vào nên không thể gộp tiếp vào phiếu khác."
        />
      </Card>
    );
  }

  const ticketById = new Map(allTickets.map((t) => [t.id, t]));
  const openCandidates = allTickets
    .filter((t) => t.id !== c.id && !FINAL_STATUSES.includes(t.status) && !t.duplicateOfId)
    .sort((a, b) => {
      const aSus = suspectedSet.has(a.id) ? 0 : 1;
      const bSus = suspectedSet.has(b.id) ? 0 : 1;
      if (aSus !== bSus) return aSus - bSus;
      return a.id - b.id;
    });

  const options = openCandidates.map((t) => {
    const prefix = suspectedSet.has(t.id) ? '[Nghi trùng] ' : '';
    const loc = locationText(t.location);
    const label = `${prefix}#${t.id} · ${t.tracking_code} — ${t.title}${loc && loc !== '–' ? ` (${loc})` : ''}`;
    return { value: t.id, label };
  });

  // Đảm bảo các ID nghi trùng vẫn chọn được ngay cả khi danh sách chưa kịp tải xong
  for (const dupId of suspected) {
    if (!options.some((o) => o.value === dupId)) {
      options.unshift({ value: dupId, label: `[Nghi trùng] Phiếu #${dupId}` });
    }
  }

  return (
    <Card title={<>Gộp phiếu trùng lặp <span className="uc">BE</span></>} className="lift">
      {suspected.length > 0 && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message={`Hệ thống phát hiện ${suspected.length} phiếu có dấu hiệu trùng lặp`}
          description={(
            <Space direction="vertical" size={6} style={{ marginTop: 6, width: '100%' }}>
              {suspected.map((dupId) => {
                const dup = ticketById.get(dupId);
                return (
                  <Space key={dupId} wrap size={[6, 4]}>
                    <Link to={`${basePath}/${dupId}`}>
                      <Tag color="orange">
                        {dup ? `${dup.tracking_code} (#${dupId})` : `Phiếu #${dupId}`}
                      </Tag>
                    </Link>
                    {dup?.title && <span>{dup.title}</span>}
                    <Button
                      size="small"
                      type="link"
                      style={{ padding: 0, height: 'auto' }}
                      onClick={() => form.setFieldValue('originalFeedbackId', dupId)}
                    >
                      Chọn làm phiếu gốc
                    </Button>
                  </Space>
                );
              })}
            </Space>
          )}
        />
      )}
      <Form key={c.id} form={form} layout="vertical" onFinish={submit}
        initialValues={{ originalFeedbackId: suspected[0] ?? undefined }}>
        <div className="row2">
          <Form.Item name="originalFeedbackId" label="Chọn phiếu gốc muốn gộp vào"
            rules={[{ required: true, message: 'Vui lòng chọn phiếu gốc.' }]}>
            <Select
              showSearch
              loading={loadingTickets}
              placeholder="Tìm theo mã phiếu, tiêu đề, vị trí hoặc ID..."
              optionFilterProp="label"
              options={options}
              notFoundContent="Không có phiếu gốc nào đang mở."
            />
          </Form.Item>
          <Form.Item name="note" label="Ghi chú gộp phiếu (không bắt buộc)">
            <Input placeholder="Trùng nội dung phản ánh..." maxLength={300} />
          </Form.Item>
        </div>
        <Button type="primary" htmlType="submit" loading={loading}>Gộp vào phiếu gốc</Button>
      </Form>
    </Card>
  );
}
