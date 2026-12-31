import { useRef, useState } from 'react';

type Instruction = { transfer_id: string; status: string; failure_code?: string | null; failure_reason?: string | null };
type Problem = { detail?: string; title?: string };

export default function ClearingInstructionForm() {
  const [transferId, setTransferId] = useState<string>(() => crypto.randomUUID());
  const [idempotencyKey, setIdempotencyKey] = useState<string>(() => crypto.randomUUID());
  const [iban, setIban] = useState('');
  const [amount, setAmount] = useState('');
  const [serviceKey, setServiceKey] = useState('');
  const [busy, setBusy] = useState(false);
  const inFlight = useRef(false);
  const [message, setMessage] = useState('');
  const [instruction, setInstruction] = useState<Instruction | null>(null);

  async function submit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (inFlight.current) return;
    const normalizedIban = iban.trim().toUpperCase();
    if (!/^IR\d{24}$/.test(normalizedIban)) {
      setMessage('شماره شبای مقصد باید با IR شروع شود و پس از آن ۲۴ رقم داشته باشد.');
      return;
    }
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(transferId)) {
      setMessage('شناسه دستور باید یک UUID معتبر باشد.');
      return;
    }
    if (!Number.isSafeInteger(Number(amount)) || Number(amount) <= 0) {
      setMessage('مبلغ باید یک عدد صحیح بزرگ‌تر از صفر باشد.');
      return;
    }
    inFlight.current = true;
    setBusy(true);
    setMessage('');
    const auth: Record<string, string> = serviceKey ? { Authorization: `Bearer ${serviceKey}` } : {};
    try {
      const response = await fetch('/api/v1/clearing-instructions', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', 'Idempotency-Key': idempotencyKey, ...auth },
        body: JSON.stringify({ transfer_id: transferId, dest_iban: normalizedIban, amount: Number(amount), currency: 'IRR' }),
      });
      if (response.status === 202) {
        const accepted = await response.json() as Instruction;
        let latest = accepted;
        try {
          const current = await fetch(`/api/v1/clearing-instructions/${transferId}`, { headers: auth });
          if (current.ok) latest = await current.json() as Instruction;
        } catch {
          // The accepted response remains useful if the status refresh is temporarily unavailable.
        }
        setInstruction(latest);
        setTransferId(crypto.randomUUID());
        setIdempotencyKey(crypto.randomUUID());
        setMessage('دستور ثبت شد؛ وضعیت فعلی از سرویس دریافت شد.');
      } else if (response.status === 409) {
        const problem = await response.json() as Problem;
        const detail = problem.detail || problem.title || 'این دستور با درخواست دیگری تداخل دارد.';
        let refreshed = false;
        try {
          const current = await fetch(`/api/v1/clearing-instructions/${transferId}`, { headers: auth });
          if (current.ok) {
            setInstruction(await current.json() as Instruction);
            refreshed = true;
          }
        } catch {
          // Keep the server's conflict detail visible even if the follow-up read fails.
        }
        setMessage(refreshed ? `${detail} وضعیت فعلی دوباره بارگذاری شد.` : `${detail} دریافت وضعیت فعلی ممکن نشد.`);
      } else {
        const problem = await response.json().catch(() => ({})) as Problem;
        setMessage(problem.detail || `ثبت دستور ناموفق بود (${response.status}).`);
      }
    } catch {
      setMessage('ارتباط با سرویس برقرار نشد. وضعیت دستور را دوباره بررسی کنید.');
    } finally {
      inFlight.current = false;
      setBusy(false);
    }
  }

  return (
    <section className="card" aria-labelledby="instruction-title">
      <h3 id="instruction-title">ثبت دستور تسویه</h3>
      <form onSubmit={submit}>
        <label>شناسه دستور
          <input required value={transferId} onChange={(event) => setTransferId(event.target.value)} />
        </label>
        <small>برای آزمون دو تب، این شناسه را در تب دیگر هم وارد کنید؛ کلید تکرار هر تب جداگانه ساخته می‌شود.</small>
        <label>شماره شبای مقصد
          <input required maxLength={26} value={iban} onChange={(event) => setIban(event.target.value)} />
        </label>
        <label>مبلغ (ریال)
          <input required min="1" type="number" value={amount} onChange={(event) => setAmount(event.target.value)} />
        </label>
        <label>کلید سرویس (فقط برای آزمون محلی)
          <input type="password" autoComplete="off" value={serviceKey} onChange={(event) => setServiceKey(event.target.value)} />
        </label>
        <button type="submit" disabled={busy}>{busy ? 'در حال ثبت…' : 'ثبت دستور'}</button>
      </form>
      {message && <p role="status">{message}</p>}
      {instruction && <p>شناسه: <code>{instruction.transfer_id}</code> — وضعیت: {instruction.status}
        {instruction.failure_reason && <><br />دلیل رد: {instruction.failure_reason}</>}
        {instruction.failure_code && <> ({instruction.failure_code})</>}
      </p>}
    </section>
  );
}
