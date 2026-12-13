import { describe, test, expect, beforeEach, vi } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { ClearingInstructionForm } from './ClearingInstructionForm';

describe('ClearingInstructionForm (Session 09 Resilience)', () => {
  beforeEach(() => {
    vi.restoreAllMocks();
  });

  test('generates Idempotency-Key with crypto.randomUUID(), reuses on retry, regenerates only on new form', async () => {
    let seq = 0;
    const uuidSpy = vi.spyOn(globalThis.crypto, 'randomUUID').mockImplementation(() => {
      seq += 1;
      return `00000000-0000-4000-8000-${String(seq).padStart(12, '0')}`;
    });

    const fetchMock = vi.fn().mockResolvedValue({
      ok: true,
      status: 202,
      json: async () => ({
        instruction_id: '11111111-1111-4111-8111-111111111111',
        transaction_id: '11111111-1111-4111-8111-111111111111',
        external_reference: 'STL-11111111',
        idempotency_key: '00000000-0000-4000-8000-000000000001',
        correlation_id: 'corr-1',
        destination_iban: 'IR430120000000000000000001',
        amount: 2500000,
        currency: 'IRR',
        settlement_type: 'RTGS',
        status: 'ACCEPTED',
        created_at: '2026-12-06T12:00:00Z',
      }),
    } as Response);
    globalThis.fetch = fetchMock;

    render(<ClearingInstructionForm />);

    const initialKey = screen.getByTestId('idempotency-key-display').textContent;
    expect(initialKey).toBe('00000000-0000-4000-8000-000000000001');
    expect(uuidSpy).toHaveBeenCalledTimes(1);

    const submitBtn = screen.getByTestId('submit-instruction-btn') as HTMLButtonElement;
    fireEvent.click(submitBtn);
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(submitBtn.disabled).toBe(false));

    // Re-submitting same form keeps the exact same Idempotency-Key
    fireEvent.click(submitBtn);
    await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2));
    await waitFor(() => expect(submitBtn.disabled).toBe(false));

    const firstCallHeaders = fetchMock.mock.calls[0][1]?.headers as Record<string, string>;
    const secondCallHeaders = fetchMock.mock.calls[1][1]?.headers as Record<string, string>;
    expect(firstCallHeaders['Idempotency-Key']).toBe(initialKey);
    expect(secondCallHeaders['Idempotency-Key']).toBe(initialKey);

    // Opening a fresh form creates a fresh Idempotency-Key
    fireEvent.click(screen.getByTestId('new-instruction-btn'));
    const freshKey = screen.getByTestId('idempotency-key-display').textContent;
    expect(freshKey).not.toBe(initialKey);
  });

  test('disables submit button while request is in flight so double click sends only once', async () => {
    let resolveFetch!: (value: Response) => void;
    const pendingPromise = new Promise<Response>((resolve) => {
      resolveFetch = resolve;
    });
    const fetchMock = vi.fn().mockReturnValue(pendingPromise);
    globalThis.fetch = fetchMock;

    render(<ClearingInstructionForm />);
    const submitBtn = screen.getByTestId('submit-instruction-btn') as HTMLButtonElement;

    fireEvent.click(submitBtn);
    expect(submitBtn.disabled).toBe(true);

    // Second click while disabled does not trigger a second fetch
    fireEvent.click(submitBtn);
    expect(fetchMock).toHaveBeenCalledTimes(1);

    resolveFetch({
      ok: true,
      status: 202,
      json: async () => ({
        instruction_id: '22222222-2222-4222-8222-222222222222',
        transaction_id: '22222222-2222-4222-8222-222222222222',
        external_reference: 'STL-22222222',
        idempotency_key: 'k',
        correlation_id: 'c',
        destination_iban: 'IR430120000000000000000001',
        amount: 2500000,
        currency: 'IRR',
        settlement_type: 'RTGS',
        status: 'CLEARING',
        created_at: '2026-12-06T12:00:00Z',
      }),
    } as Response);

    await waitFor(() => expect(submitBtn.disabled).toBe(false));
  });

  test.each([503, 504])('shows unknown outcome (never failed) on HTTP %i and allows status recheck', async (httpCode) => {
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce({
        ok: false,
        status: httpCode,
      } as Response)
      .mockResolvedValueOnce({
        ok: true,
        status: 200,
        json: async () => ({
          instruction_id: '33333333-3333-4333-8333-333333333333',
          transaction_id: '33333333-3333-4333-8333-333333333333',
          external_reference: 'STL-33333333',
          idempotency_key: 'k',
          correlation_id: 'c',
          destination_iban: 'IR430120000000000000000001',
          amount: 2500000,
          currency: 'IRR',
          settlement_type: 'RTGS',
          status: 'CLEARING',
          created_at: '2026-12-06T12:00:00Z',
        }),
      } as Response);
    globalThis.fetch = fetchMock;

    render(<ClearingInstructionForm />);
    fireEvent.click(screen.getByTestId('submit-instruction-btn'));

    await waitFor(() => {
      const unknownPanel = screen.getByTestId('unknown-outcome-panel');
      expect(unknownPanel.textContent).toContain('نتیجه هنوز معلوم نیست');
      expect(unknownPanel.textContent).not.toContain('شکست خورد');
    });
    expect(screen.queryByTestId('instruction-error-banner')).toBeNull();

    // User clicks recheck status button -> intermediate status CLEARING shown as status badge, not error
    fireEvent.click(screen.getByTestId('recheck-status-btn'));
    await waitFor(() => {
      const badge = screen.getByTestId('instruction-status-badge');
      expect(badge.textContent).toContain('CLEARING');
    });
    expect(screen.queryByTestId('instruction-error-banner')).toBeNull();
  });

  test('displays intermediate statuses as status badge rather than error banner', async () => {
    globalThis.fetch = vi.fn().mockResolvedValue({
      ok: true,
      status: 202,
      json: async () => ({
        instruction_id: '44444444-4444-4444-8444-444444444444',
        transaction_id: '44444444-4444-4444-8444-444444444444',
        external_reference: 'STL-44444444',
        idempotency_key: 'k',
        correlation_id: 'c',
        destination_iban: 'IR430120000000000000000001',
        amount: 2500000,
        currency: 'IRR',
        settlement_type: 'RTGS',
        status: 'PROCESSING',
        created_at: '2026-12-06T12:00:00Z',
      }),
    } as Response);

    render(<ClearingInstructionForm />);
    fireEvent.click(screen.getByTestId('submit-instruction-btn'));

    await waitFor(() => {
      expect(screen.getByTestId('instruction-status-badge').textContent).toContain('PROCESSING');
    });
    expect(screen.queryByTestId('instruction-error-banner')).toBeNull();
  });
});
