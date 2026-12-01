import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { test } from 'node:test';

const base = process.env.M3_ORDER_URL ?? 'http://127.0.0.1:18081';
const credentials = {
  Booking: process.env.BOOKING_INTERNAL_KEY,
  Payment: process.env.PAYMENT_INTERNAL_KEY,
  Invoice: process.env.INVOICE_INTERNAL_KEY,
  Notification: process.env.NOTIFICATION_INTERNAL_KEY,
  Reporting: process.env.REPORTING_INTERNAL_KEY,
};

async function request(path, status, { method = 'GET', domain, body } = {}) {
  const headers = {};
  if (domain) {
    assert.ok(credentials[domain], `Missing test key for ${domain}`);
    headers[`X-Internal-${domain}-Key`] = credentials[domain];
  }
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const response = await fetch(base + path, {
    method, headers, body: JSON.stringify(body), signal: AbortSignal.timeout(6000),
  });
  const text = await response.text();
  assert.equal(response.status, status, `${method} ${path}: ${text}`);
  return text ? JSON.parse(text) : undefined;
}

const booking = '/booking/internal/booking/bookings/6';
const payment = '/payment/internal/payment/booking/6';
const invoice = '/invoice/internal/invoice/booking/6';
const mail = '/notification/internal/notifications/mail';
const audit = '/reporting/internal/reports/audit';

test('MySQL and RabbitMQ are available to the Order application', async () => {
  assert.equal((await request('/actuator/health', 200)).status, 'UP');
});

test('all five internal domains require their own key', async () => {
  for (const [path, domain] of [
    [booking, 'Booking'], [payment, 'Payment'], [invoice, 'Invoice'],
    [mail + '/bookings/6', 'Notification'], [audit, 'Reporting'],
  ]) {
    await request(path, 401);
    await request(path, 401, { domain: domain === 'Booking' ? 'Payment' : 'Booking' });
  }
  await request(booking + '/ticket-mail', 401, { domain: 'Booking' });
  const mailKeyConfigured = (process.env.MAIL_INTERNAL_API_KEY?.length ?? 0) >= 32;
  await request('/booking/internal/mail/reminders/dispatch', mailKeyConfigured ? 401 : 503, { method: 'POST' });
});

test('the five domains read seed data and keep their internal contracts', async () => {
  assert.equal((await request(booking, 200, { domain: 'Booking' })).id, 6);
  assert.equal((await request(booking + '/reservation', 200, { domain: 'Booking' })).status, 'PAID');
  assert.equal((await request(payment, 200, { domain: 'Payment' })).status, 'PAID');
  assert.equal((await request(invoice, 200, { domain: 'Invoice' })).bookingId, 6);
  assert.equal((await request(mail + '/bookings/6', 200, { domain: 'Notification' }))[0].status, 'SENT');
  assert.ok(Array.isArray((await request(audit, 200, { domain: 'Reporting' })).content));
});

test('legacy error envelopes remain scoped to the intended business routes', async () => {
  const wrongMethod = await request(booking, 405, { domain: 'Booking', method: 'PUT' });
  assert.equal(wrongMethod.code, 1405);
  const unknown = await request(booking + '/unsupported-path', 404, { domain: 'Booking' });
  assert.equal(unknown.code, 1404);
  await request('/invoice/internal/invoice/booking/99999999', 404, { domain: 'Invoice' });
  await request('/invoice/direct/all', 401);
  await request('/booking/admin/audit-logs', 401);
  await request('/payment/reconciliation', 401);
  await request('/notification/internal/notifications', 401);
});

test('VNPay callback stays public and rejects an unsigned notification', async () => {
  const reply = await request('/payment/vnpay/ipn', 200);
  assert.equal(reply.RspCode, '97');
});

test('Notification validates and deduplicates writes on the Order schema', async () => {
  const domain = 'Notification';
  const method = 'POST';
  const eventKey = 'm3-test:' + randomUUID();
  const body = {
    eventKey, eventType: 'CUSTOM_NOTIFICATION', sourceService: 'order-smoke',
    bookingId: 999999, recipient: 'fixture@example.invalid', subject: 'M3 fixture',
    html: '<p>Fixture</p>', scheduledAt: '2099-01-01T00:00:00',
  };
  await request(mail, 400, { domain, method, body: { ...body, recipient: 'invalid' } });
  assert.equal((await request(mail, 202, { domain, method, body })).created, true);
  assert.equal((await request(mail, 202, { domain, method, body })).created, false);
});

test('Reporting persists an audit entry and excludes automated events from admin audit', async () => {
  const domain = 'Reporting';
  const entityId = randomUUID();
  const row = await request(audit, 201, {
    method: 'POST', domain, body: { actorId: 'm3-fixture', action: 'M3_TEST', entityType: 'BOOKING', entityId },
  });
  assert.ok(Number.isInteger(row.id));
  const all = await request(audit + '?page=0&size=100', 200, { domain });
  assert.ok(all.content.some(entry => entry.id === row.id && entry.actorType === 'SYSTEM'));
  const admin = await request('/reporting/internal/reports/admin-audit?keyword=' + entityId, 200, { domain });
  assert.equal(admin.totalElements, 0);
});

test('Booking reads payment and invoice evidence across the Order domains', async () => {
  const evidence = await request(booking + '/payment-evidence', 200, { domain: 'Booking' });
  assert.ok(evidence.evidence_count >= 2);
});
