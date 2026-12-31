import { beforeEach, describe, expect, test, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import ClearingInstructionForm from './ClearingInstructionForm';

describe('ClearingInstructionForm', () => {
  const transferId = '11111111-1111-4111-8111-111111111111';

  beforeEach(() => {
    vi.stubGlobal('crypto', {
      randomUUID: vi.fn()
        .mockReturnValueOnce(transferId)
        .mockReturnValueOnce('key-1')
        .mockReturnValue('99999999-9999-4999-8999-999999999999'),
    });
  });

  test('blocks a second click while the first request is pending', async () => {
    let resolveRequest!: (response: Response) => void;
    const pending = new Promise<Response>((resolve) => { resolveRequest = resolve; });
    const fetchMock = vi.fn()
      .mockReturnValueOnce(pending)
      .mockResolvedValueOnce({ ok: true, json: async () => ({ transfer_id: transferId, status: 'ACCEPTED' }) });
    vi.stubGlobal('fetch', fetchMock);
    render(<ClearingInstructionForm />);
    fireEvent.change(screen.getByLabelText('شماره شبای مقصد'), { target: { value: 'IR123456789012345678901234' } });
    fireEvent.change(screen.getByLabelText('مبلغ (ریال)'), { target: { value: '1000' } });
    fireEvent.click(screen.getByRole('button', { name: 'ثبت دستور' }));
    fireEvent.click(screen.getByRole('button', { name: 'در حال ثبت…' }));
    expect(fetchMock).toHaveBeenCalledTimes(1);
    resolveRequest({ status: 202, ok: true, json: async () => ({ transfer_id: transferId, status: 'ACCEPTED' }) } as Response);
    await waitFor(() => expect(screen.getByText('دستور ثبت شد؛ وضعیت فعلی از سرویس دریافت شد.')).toBeTruthy());
  });

  test('reloads current instruction status after a conflict', async () => {
    const fetchMock = vi.fn()
      .mockResolvedValueOnce({ status: 409, ok: false, json: async () => ({ detail: 'برای این شناسه قبلاً دستور ثبت شده است.' }) })
      .mockResolvedValueOnce({ status: 200, ok: true, json: async () => ({ transfer_id: transferId, status: 'PROCESSING' }) });
    vi.stubGlobal('fetch', fetchMock);
    render(<ClearingInstructionForm />);
    fireEvent.change(screen.getByLabelText('شماره شبای مقصد'), { target: { value: 'IR123456789012345678901234' } });
    fireEvent.change(screen.getByLabelText('مبلغ (ریال)'), { target: { value: '1000' } });
    fireEvent.click(screen.getByRole('button', { name: 'ثبت دستور' }));
    await waitFor(() => expect(screen.getByText(/وضعیت: PROCESSING/)).toBeTruthy());
    expect(screen.getByText('برای این شناسه قبلاً دستور ثبت شده است. وضعیت فعلی دوباره بارگذاری شد.')).toBeTruthy();
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  test('rejects a malformed destination IBAN before sending a request', () => {
    const fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
    render(<ClearingInstructionForm />);
    fireEvent.change(screen.getByLabelText('شماره شبای مقصد'), { target: { value: '1111565656' } });
    fireEvent.change(screen.getByLabelText('مبلغ (ریال)'), { target: { value: '1000' } });
    fireEvent.click(screen.getByRole('button', { name: 'ثبت دستور' }));
    expect(fetchMock).not.toHaveBeenCalled();
    expect(screen.getByText('شماره شبای مقصد باید با IR شروع شود و پس از آن ۲۴ رقم داشته باشد.')).toBeTruthy();
  });

  test('two forms sharing a transfer ID use distinct keys and show the server conflict', async () => {
    const fetchMock = vi.fn()
      .mockResolvedValueOnce({ status: 202, ok: true, json: async () => ({ transfer_id: transferId, status: 'ACCEPTED' }) })
      .mockResolvedValueOnce({ ok: true, json: async () => ({ transfer_id: transferId, status: 'ACCEPTED' }) })
      .mockResolvedValueOnce({ status: 409, ok: false, json: async () => ({ detail: 'برای این شناسه قبلاً دستور ثبت شده است.' }) })
      .mockResolvedValueOnce({ ok: true, json: async () => ({ transfer_id: transferId, status: 'SETTLED' }) });
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('crypto', { randomUUID: vi.fn()
      .mockReturnValueOnce(transferId).mockReturnValueOnce('key-one')
      .mockReturnValueOnce('22222222-2222-4222-8222-222222222222').mockReturnValueOnce('key-two')
      .mockReturnValue('44444444-4444-4444-8444-444444444444') });
    render(<><ClearingInstructionForm /><ClearingInstructionForm /></>);
    const ids = screen.getAllByLabelText('شناسه دستور');
    fireEvent.change(ids[1], { target: { value: transferId } });
    const ibans = screen.getAllByLabelText('شماره شبای مقصد');
    const amounts = screen.getAllByLabelText('مبلغ (ریال)');
    for (const iban of ibans) fireEvent.change(iban, { target: { value: 'IR123456789012345678901234' } });
    fireEvent.change(amounts[0], { target: { value: '1000' } });
    fireEvent.change(amounts[1], { target: { value: '2000' } });

    const buttons = screen.getAllByRole('button', { name: 'ثبت دستور' });
    fireEvent.click(buttons[0]);
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
    fireEvent.click(buttons[1]);
    await waitFor(() => expect(screen.getByText('برای این شناسه قبلاً دستور ثبت شده است. وضعیت فعلی دوباره بارگذاری شد.')).toBeTruthy());
    const firstKey = fetchMock.mock.calls[0][1].headers['Idempotency-Key'];
    const secondKey = fetchMock.mock.calls[2][1].headers['Idempotency-Key'];
    expect(firstKey).not.toBe(secondKey);
    expect(screen.getByText(/وضعیت: SETTLED/)).toBeTruthy();
  });

  test('rotates Idempotency-Key and transfer_id after a successful 202 submission', async () => {
    const fetchMock = vi.fn()
      .mockResolvedValueOnce({ status: 202, ok: true, json: async () => ({ transfer_id: 'id-1', status: 'ACCEPTED' }) })
      .mockResolvedValueOnce({ ok: true, json: async () => ({ transfer_id: 'id-1', status: 'SETTLED' }) })
      .mockResolvedValueOnce({ status: 202, ok: true, json: async () => ({ transfer_id: 'id-2', status: 'ACCEPTED' }) })
      .mockResolvedValueOnce({ ok: true, json: async () => ({ transfer_id: 'id-2', status: 'ACCEPTED' }) });
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('crypto', {
      randomUUID: vi.fn()
        .mockReturnValueOnce('11111111-1111-4111-8111-111111111111')
        .mockReturnValueOnce('key-1')
        .mockReturnValueOnce('33333333-3333-4333-8333-333333333333')
        .mockReturnValueOnce('key-2')
        .mockReturnValue('55555555-5555-4555-8555-555555555555'),
    });

    render(<ClearingInstructionForm />);
    fireEvent.change(screen.getByLabelText('شماره شبای مقصد'), { target: { value: 'IR123456789012345678901234' } });
    fireEvent.change(screen.getByLabelText('مبلغ (ریال)'), { target: { value: '1000' } });
    fireEvent.click(screen.getByRole('button', { name: 'ثبت دستور' }));

    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));

    fireEvent.click(screen.getByRole('button', { name: 'ثبت دستور' }));
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(4));

    const firstHeaders = fetchMock.mock.calls[0][1].headers;
    const secondHeaders = fetchMock.mock.calls[2][1].headers;
    expect(firstHeaders['Idempotency-Key']).toBe('key-1');
    expect(secondHeaders['Idempotency-Key']).toBe('key-2');
    const firstBody = JSON.parse(fetchMock.mock.calls[0][1].body);
    const secondBody = JSON.parse(fetchMock.mock.calls[2][1].body);
    expect(firstBody.transfer_id).not.toBe(secondBody.transfer_id);
  });
});
