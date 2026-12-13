import React, { useState } from 'react';
import type { components } from '../api/schema';

type ClearingInstructionResponse = components['schemas']['ClearingInstructionResponse'];

interface ProblemDetails {
  type?: string;
  title?: string;
  status?: number;
  code?: string;
  detail?: string;
  correlation_id?: string;
}

const INTERMEDIATE_STATUSES = new Set([
  'RECEIVED',
  'PENDING_REVIEW',
  'FUNDS_RESERVED',
  'CLEARING',
  'ACCEPTED',
  'PROCESSING',
  'PENDING',
  'PARTIAL',
]);

const SUCCESS_STATUSES = new Set(['COMPLETED', 'SETTLED', 'SETTLED_CONFIRMED']);

function statusLabel(status: string): string {
  switch (status) {
    case 'RECEIVED':
      return 'دریافت‌شده (RECEIVED)';
    case 'PENDING_REVIEW':
      return 'در انتظار بررسی ریسک (PENDING_REVIEW)';
    case 'FUNDS_RESERVED':
      return 'مبلغ بلوکه‌شده (FUNDS_RESERVED)';
    case 'CLEARING':
      return 'در حال تسویه بین‌بانکی (CLEARING)';
    case 'ACCEPTED':
      return 'پذیرفته‌شده در صف تسویه (ACCEPTED)';
    case 'PROCESSING':
      return 'در حال پردازش تسویه (PROCESSING)';
    case 'PENDING':
      return 'در انتظار پردازش (PENDING)';
    case 'PARTIAL':
      return 'تطبیق ناقص (PARTIAL)';
    case 'COMPLETED':
    case 'SETTLED':
    case 'SETTLED_CONFIRMED':
      return `تسویه‌شده (${status})`;
    case 'REJECTED':
      return 'رد شده (REJECTED)';
    case 'FAILED':
      return 'ناموفق (FAILED)';
    case 'REVERSED':
      return 'برگشت‌خورده (REVERSED)';
    default:
      return status;
  }
}

export const ClearingInstructionForm: React.FC = () => {
  const [idempotencyKey, setIdempotencyKey] = useState<string>(() => crypto.randomUUID());
  const [destinationIban, setDestinationIban] = useState<string>('IR430120000000000000000001');
  const [sourceIban, setSourceIban] = useState<string>('');
  const [amount, setAmount] = useState<string>('2500000');
  const [settlementType, setSettlementType] = useState<'RTGS' | 'SATNA' | 'PAYA' | 'ACH'>('RTGS');

  const [submitting, setSubmitting] = useState<boolean>(false);
  const [checkingStatus, setCheckingStatus] = useState<boolean>(false);
  const [instruction, setInstruction] = useState<ClearingInstructionResponse | null>(null);
  const [unknownOutcomeMessage, setUnknownOutcomeMessage] = useState<string | null>(null);
  const [errorBanner, setErrorBanner] = useState<string | null>(null);

  const handleNewForm = () => {
    setIdempotencyKey(crypto.randomUUID());
    setInstruction(null);
    setUnknownOutcomeMessage(null);
    setErrorBanner(null);
  };

  const handleSubmit = async (event: React.FormEvent) => {
    event.preventDefault();
    if (submitting) {
      return;
    }

    const parsedAmount = Number(amount);
    if (!Number.isInteger(parsedAmount) || parsedAmount <= 0) {
      setErrorBanner('مبلغ باید عدد صحیح مثبت (ریال) باشد.');
      return;
    }

    setSubmitting(true);
    setUnknownOutcomeMessage(null);
    setErrorBanner(null);

    const payload: Record<string, unknown> = {
      destination_iban: destinationIban.trim(),
      amount: parsedAmount,
      currency: 'IRR',
      settlement_type: settlementType,
    };
    if (sourceIban.trim()) {
      payload.source_iban = sourceIban.trim();
    }

    try {
      const response = await fetch('/api/v1/clearing-instructions', {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'Idempotency-Key': idempotencyKey,
          'X-Correlation-ID': crypto.randomUUID(),
        },
        body: JSON.stringify(payload),
      });

      if (response.status === 503 || response.status === 504) {
        setUnknownOutcomeMessage(
          'نتیجه هنوز معلوم نیست (پاسخ قطعی از سرور نرسید). با دکمه‌ی زیر وضعیت را دوباره ببینید یا با همین کلید دوباره بفرستید.'
        );
        return;
      }

      if (!response.ok) {
        let detail = `خطا در اعتبارسنجی یا ثبت درخواست (HTTP ${response.status})`;
        try {
          const problem: ProblemDetails = await response.json();
          if (problem.detail) {
            detail = problem.code ? `${problem.code}: ${problem.detail}` : problem.detail;
          }
        } catch {
          // keep fallback detail
        }
        setErrorBanner(detail);
        return;
      }

      const data: ClearingInstructionResponse = await response.json();
      setInstruction(data);
    } catch {
      setUnknownOutcomeMessage(
        'نتیجه هنوز معلوم نیست (ارتباط شبکه قطع شد). برای جلوگیری از ثبت تکراری، فرم جدید باز نکنید و وضعیت را دوباره ببینید.'
      );
    } finally {
      setSubmitting(false);
    }
  };

  const handleRefreshStatus = async () => {
    if (checkingStatus) {
      return;
    }
    setCheckingStatus(true);
    setErrorBanner(null);

    try {
      const url = instruction?.instruction_id
        ? `/api/v1/clearing-instructions/${instruction.instruction_id}`
        : `/api/v1/clearing-instructions/by-key/${encodeURIComponent(idempotencyKey)}`;

      const response = await fetch(url, {
        headers: {
          'X-Correlation-ID': crypto.randomUUID(),
        },
      });

      if (response.status === 503 || response.status === 504) {
        setUnknownOutcomeMessage('نتیجه هنوز معلوم نیست؛ سرویس موقتاً در دسترس نیست. لطفاً دوباره وضعیت را ببینید.');
        return;
      }

      if (response.status === 404) {
        setUnknownOutcomeMessage(
          'نتیجه هنوز معلوم نیست و درخواستی با این کلید ثبت نشده است. می‌توانید همین فرم را دوباره ثبت کنید.'
        );
        return;
      }

      if (!response.ok) {
        setErrorBanner(`خطا در استعلام وضعیت (HTTP ${response.status})`);
        return;
      }

      const data: ClearingInstructionResponse = await response.json();
      setInstruction(data);
      setUnknownOutcomeMessage(null);
    } catch {
      setUnknownOutcomeMessage('نتیجه هنوز معلوم نیست (خطای شبکه هنگام استعلام وضعیت).');
    } finally {
      setCheckingStatus(false);
    }
  };

  return (
    <div style={cardStyle}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '12px' }}>
        <h3 style={{ margin: 0, fontSize: '16px', color: '#1e293b' }}>
          ثبت دستور تسویه بیرونی (POST /api/v1/clearing-instructions)
        </h3>
        <button
          type="button"
          data-testid="new-instruction-btn"
          onClick={handleNewForm}
          disabled={submitting}
          style={secondaryBtnStyle}
        >
          فرم جدید (کلید تازه)
        </button>
      </div>

      <div style={{ fontSize: '12px', color: '#475569', marginBottom: '14px' }}>
        <span>Idempotency-Key فعلی: </span>
        <code data-testid="idempotency-key-display" style={{ direction: 'ltr', display: 'inline-block' }}>
          {idempotencyKey}
        </code>
      </div>

      <form onSubmit={handleSubmit}>
        <div style={gridStyle}>
          <div>
            <label htmlFor="dest-iban-input" style={labelStyle}>
              شبای مقصد (اجباری)
            </label>
            <input
              id="dest-iban-input"
              data-testid="dest-iban-input"
              type="text"
              value={destinationIban}
              onChange={(e) => setDestinationIban(e.target.value)}
              placeholder="IR430120000000000000000001"
              style={{ ...inputStyle, direction: 'ltr' }}
              required
            />
          </div>

          <div>
            <label htmlFor="source-iban-input" style={labelStyle}>
              شبای مبدأ (اختیاری)
            </label>
            <input
              id="source-iban-input"
              data-testid="source-iban-input"
              type="text"
              value={sourceIban}
              onChange={(e) => setSourceIban(e.target.value)}
              placeholder="IR120120000000000000000001"
              style={{ ...inputStyle, direction: 'ltr' }}
            />
          </div>

          <div>
            <label htmlFor="amount-input" style={labelStyle}>
              مبلغ (ریال)
            </label>
            <input
              id="amount-input"
              data-testid="amount-input"
              type="number"
              min={1}
              value={amount}
              onChange={(e) => setAmount(e.target.value)}
              style={inputStyle}
              required
            />
          </div>

          <div>
            <label htmlFor="type-select" style={labelStyle}>
              نوع تسویه
            </label>
            <select
              id="type-select"
              data-testid="type-select"
              value={settlementType}
              onChange={(e) => setSettlementType(e.target.value as 'RTGS' | 'SATNA' | 'PAYA' | 'ACH')}
              style={inputStyle}
            >
              <option value="RTGS">RTGS (لحظه‌ای)</option>
              <option value="SATNA">SATNA</option>
              <option value="PAYA">PAYA (دسته‌ای)</option>
              <option value="ACH">ACH</option>
            </select>
          </div>
        </div>

        <button
          type="submit"
          data-testid="submit-instruction-btn"
          disabled={submitting}
          style={{
            ...submitBtnStyle,
            opacity: submitting ? 0.65 : 1,
            cursor: submitting ? 'not-allowed' : 'pointer',
          }}
        >
          {submitting ? 'در حال ارسال...' : 'ثبت دستور تسویه'}
        </button>
      </form>

      {unknownOutcomeMessage && (
        <div data-testid="unknown-outcome-panel" style={unknownCardStyle}>
          <div style={{ fontWeight: 600, color: '#92400e', marginBottom: '6px' }}>وضعیت نامعلوم (۵۰۳ / ۵۰۴ / قطعی ارتباط)</div>
          <p style={{ margin: '0 0 10px 0', fontSize: '13px', color: '#78350f' }}>{unknownOutcomeMessage}</p>
          <button
            type="button"
            data-testid="recheck-status-btn"
            onClick={handleRefreshStatus}
            disabled={checkingStatus}
            style={warningBtnStyle}
          >
            {checkingStatus ? 'در حال استعلام...' : 'بررسی مجدد وضعیت'}
          </button>
        </div>
      )}

      {errorBanner && (
        <div data-testid="instruction-error-banner" style={errorCardStyle}>
          <span style={{ fontSize: '13px', color: '#b91c1c' }}>{errorBanner}</span>
        </div>
      )}

      {instruction && (
        <div data-testid="instruction-status-card" style={statusCardStyle}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: '8px' }}>
            <span style={{ fontSize: '14px', fontWeight: 600 }}>وضعیت دستور تسویه:</span>
            <span data-testid="instruction-status-badge" style={getBadgeStyle(instruction.status)}>
              {statusLabel(instruction.status)}
            </span>
          </div>

          <div style={{ fontSize: '13px', color: '#334155', lineHeight: 1.7 }}>
            <div>
              <strong>شناسه‌ی دستور:</strong>{' '}
              <code style={{ direction: 'ltr', display: 'inline-block' }}>{instruction.instruction_id}</code>
            </div>
            <div>
              <strong>مرجع بیرونی:</strong>{' '}
              <code style={{ direction: 'ltr', display: 'inline-block' }}>{instruction.external_reference}</code>
            </div>
            {instruction.failure_reason && (
              <div>
                <strong>علت نهایی:</strong> {instruction.failure_reason}
              </div>
            )}
          </div>

          <button
            type="button"
            data-testid="refresh-instruction-btn"
            onClick={handleRefreshStatus}
            disabled={checkingStatus}
            style={{ ...secondaryBtnStyle, marginTop: '10px' }}
          >
            {checkingStatus ? 'در حال به‌روزرسانی...' : 'مشاهده مجدد وضعیت'}
          </button>
        </div>
      )}
    </div>
  );
};

function getBadgeStyle(status: string): React.CSSProperties {
  if (SUCCESS_STATUSES.has(status)) {
    return {
      backgroundColor: '#dcfce7',
      color: '#15803d',
      padding: '4px 10px',
      borderRadius: '9999px',
      fontSize: '12px',
      fontWeight: 600,
    };
  }
  if (INTERMEDIATE_STATUSES.has(status)) {
    return {
      backgroundColor: '#dbeafe',
      color: '#1d4ed8',
      padding: '4px 10px',
      borderRadius: '9999px',
      fontSize: '12px',
      fontWeight: 600,
    };
  }
  return {
    backgroundColor: '#fee2e2',
    color: '#b91c1c',
    padding: '4px 10px',
    borderRadius: '9999px',
    fontSize: '12px',
    fontWeight: 600,
  };
}

const cardStyle: React.CSSProperties = {
  backgroundColor: '#fff',
  border: '1px solid #e2e8f0',
  borderRadius: '10px',
  padding: '20px',
  boxShadow: '0 1px 3px rgba(0,0,0,0.06)',
  marginTop: '24px',
};

const gridStyle: React.CSSProperties = {
  display: 'grid',
  gridTemplateColumns: 'repeat(auto-fit, minmax(220px, 1fr))',
  gap: '12px',
  marginBottom: '14px',
};

const labelStyle: React.CSSProperties = {
  display: 'block',
  fontSize: '13px',
  fontWeight: 600,
  marginBottom: '4px',
  color: '#334155',
};

const inputStyle: React.CSSProperties = {
  width: '100%',
  boxSizing: 'border-box',
  padding: '8px 10px',
  border: '1px solid #cbd5e1',
  borderRadius: '6px',
  fontSize: '13px',
};

const submitBtnStyle: React.CSSProperties = {
  width: '100%',
  padding: '10px 16px',
  backgroundColor: '#2563eb',
  color: '#fff',
  border: 'none',
  borderRadius: '6px',
  fontSize: '14px',
  fontWeight: 600,
};

const secondaryBtnStyle: React.CSSProperties = {
  padding: '6px 12px',
  backgroundColor: '#f1f5f9',
  color: '#334155',
  border: '1px solid #cbd5e1',
  borderRadius: '6px',
  fontSize: '12px',
  fontWeight: 600,
  cursor: 'pointer',
};

const warningBtnStyle: React.CSSProperties = {
  padding: '7px 14px',
  backgroundColor: '#d97706',
  color: '#fff',
  border: 'none',
  borderRadius: '6px',
  fontSize: '13px',
  fontWeight: 600,
  cursor: 'pointer',
};

const unknownCardStyle: React.CSSProperties = {
  marginTop: '14px',
  backgroundColor: '#fffbeb',
  border: '1px solid #fcd34d',
  borderRadius: '8px',
  padding: '12px',
};

const errorCardStyle: React.CSSProperties = {
  marginTop: '14px',
  backgroundColor: '#fef2f2',
  border: '1px solid #fecaca',
  borderRadius: '8px',
  padding: '12px',
};

const statusCardStyle: React.CSSProperties = {
  marginTop: '14px',
  backgroundColor: '#f8fafc',
  border: '1px solid #cbd5e1',
  borderRadius: '8px',
  padding: '14px',
};
