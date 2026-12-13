import http from 'node:http';

const PORT = Number(process.env.PORT || 8083);

// Simulated S3 transfer + S2 ledger balance tracker for Session 09 & M8 local Compose testing
const processedEventIds = new Set();
const transfers = new Map();
const callbackLog = [];
const sourceAccount = { initialBalance: 10000000, available: 10000000, held: 0 };

function ensureTransfer(txId, amount) {
  if (!transfers.has(txId)) {
    const amt = Number(amount || 0);
    sourceAccount.available -= amt;
    sourceAccount.held += amt;
    transfers.set(txId, {
      transaction_id: txId,
      amount: amt,
      status: 'CLEARING',
      hold_resolution: 'HELD',
      last_occurred_at: null,
      events_applied: 0,
    });
  }
  return transfers.get(txId);
}

const server = http.createServer((req, res) => {
  if (req.method === 'GET' && req.url === '/health') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ status: 'UP' }));
    return;
  }

  if (req.method === 'GET' && req.url === '/state') {
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(
      JSON.stringify(
        {
          source_account: sourceAccount,
          processed_event_ids: [...processedEventIds],
          transfers: Object.fromEntries(transfers),
          callbacks: callbackLog,
        },
        null,
        2
      )
    );
    return;
  }

  if (req.method === 'POST' && req.url === '/reset') {
    processedEventIds.clear();
    transfers.clear();
    callbackLog.length = 0;
    sourceAccount.available = sourceAccount.initialBalance;
    sourceAccount.held = 0;
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ reset: true }));
    return;
  }

  if (req.method === 'POST' && req.url === '/api/v1/settlement-callbacks') {
    let bodyText = '';
    req.on('data', (chunk) => {
      bodyText += chunk;
    });
    req.on('end', () => {
      const eventId = req.headers['x-labbank-event-id'] || '';
      const correlationId = req.headers['x-correlation-id'] || '';
      let payload;
      try {
        payload = JSON.parse(bodyText || '{}');
      } catch {
        res.writeHead(400, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ code: 'VALIDATION_ERROR', detail: 'Invalid JSON' }));
        return;
      }

      const data = payload.data || {};
      const txId = data.transaction_id || payload.aggregate_id || 'unknown';
      const status = data.status || 'UNKNOWN';
      const transfer = ensureTransfer(txId, data.amount || 0);

      if (eventId && processedEventIds.has(eventId)) {
        const entry = {
          received_at: new Date().toISOString(),
          event_id: eventId,
          correlation_id: correlationId,
          transaction_id: txId,
          status,
          action: 'DUPLICATE_EVENT_IGNORED',
        };
        callbackLog.push(entry);
        console.log(JSON.stringify(entry));
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ status: 'duplicate_ignored', transfer_status: transfer.status }));
        return;
      }

      if (eventId) {
        processedEventIds.add(eventId);
      }

      const isTerminal = transfer.status === 'COMPLETED' || transfer.status === 'FAILED';
      const incomingTime = payload.occurred_at ? Date.parse(payload.occurred_at) : Date.now();
      const lastTime = transfer.last_occurred_at ? Date.parse(transfer.last_occurred_at) : 0;

      if (isTerminal || incomingTime < lastTime) {
        const entry = {
          received_at: new Date().toISOString(),
          event_id: eventId,
          correlation_id: correlationId,
          transaction_id: txId,
          status,
          action: 'OUT_OF_ORDER_OR_TERMINAL_IGNORED',
        };
        callbackLog.push(entry);
        console.log(JSON.stringify(entry));
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ status: 'stale_ignored', transfer_status: transfer.status }));
        return;
      }

      if (status === 'SETTLED') {
        transfer.status = 'COMPLETED';
        transfer.hold_resolution = 'CAPTURED_ONCE';
        sourceAccount.held -= transfer.amount;
        transfer.last_occurred_at = payload.occurred_at || new Date().toISOString();
        transfer.events_applied += 1;
      } else if (status === 'FAILED' || status === 'REJECTED') {
        transfer.status = 'FAILED';
        transfer.hold_resolution = 'RELEASED_ONCE';
        sourceAccount.held -= transfer.amount;
        sourceAccount.available += transfer.amount;
        transfer.last_occurred_at = payload.occurred_at || new Date().toISOString();
        transfer.events_applied += 1;
      }

      const entry = {
        received_at: new Date().toISOString(),
        event_id: eventId,
        correlation_id: correlationId,
        transaction_id: txId,
        status,
        action: `APPLIED_${transfer.hold_resolution}`,
        source_account: { ...sourceAccount },
      };
      callbackLog.push(entry);
      console.log(JSON.stringify(entry));

      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ status: 'accepted', transfer_status: transfer.status }));
    });
    return;
  }

  res.writeHead(404, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify({ error: 'not_found' }));
});

server.listen(PORT, '0.0.0.0', () => {
  console.log(`S3 webhook stub listening on 0.0.0.0:${PORT}`);
});
