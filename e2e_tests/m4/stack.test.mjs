import assert from 'node:assert/strict';
import { test } from 'node:test';
import { ApiClient } from '../lib/http_client.mjs';
import { SocketIoClient } from '../lib/socketio_client.mjs';
import { createAndPayBookingViaVnPay, createPriceTourAndOpenDeparture, eventually, registerAndLoginCustomer } from '../tests/_helpers.mjs';

const gateway = process.env.GATEWAY_URL ?? 'http://127.0.0.1:18888';
const frontend = process.env.FRONTEND_URL ?? 'http://127.0.0.1:18080';
const config = {
  baseUrl: gateway,
  vnpayTmnCode: process.env.VNPAY_TMN_CODE,
  vnpayHashSecret: process.env.VNPAY_HASH_SECRET,
};
const api = new ApiClient(config);
const proxy = new ApiClient({ baseUrl: frontend });

test('Gateway routes public Catalog and AI APIs and Nginx serves the client and proxies the same calls', async () => {
  const home = await fetch(frontend);
  assert.equal(home.status, 200);
  assert.match(await home.text(), /<div[^>]*id="root"/);

  const tours = (await proxy.api('/api/v1/tour/tours/list')).result;
  assert.ok(tours.length > 0);
  const search = (await api.api('/api/v1/search/tours/search?page=0&size=3')).result;
  assert.ok(search.content.length > 0);
  const prices = (await proxy.api('/api/v1/pricing/prices/1')).result;
  assert.equal(prices.id, 1);
  const media = await api.raw('/api/v1/file/media/tours?tourIds=1');
  assert.equal(media.status, 200);
  assert.ok(Array.isArray(media.data));
  const policies = await proxy.api('/api/v1/ai/policies');
  assert.ok(policies.result);
});

test('Nginx forwards a Socket.IO connection to Auth', async () => {
  const socket = new SocketIoClient(frontend, { headers: { Origin: frontend } });
  try {
    await socket.connect();
    assert.equal(socket.connected, true);
  } finally {
    await socket.close();
  }
});

test('internal Order APIs are isolated and VNPay rejects an unsigned callback at the Gateway', async () => {
  const internal = await api.raw('/api/v1/booking/internal/booking/bookings/6');
  assert.ok([401, 403, 404].includes(internal.status));
  const invoice = await api.raw('/api/v1/invoice/direct/booking/6');
  assert.equal(invoice.status, 401);
  const callback = await api.raw('/api/v1/payment/vnpay/ipn');
  assert.equal(callback.status, 200);
  assert.equal(callback.data.RspCode, '97');
});

test('Admin publishes a departure, customer buys a tour and the order produces an invoice via RabbitMQ', async () => {
  assert.ok(config.vnpayHashSecret && config.vnpayTmnCode, 'Set the isolated VNPay test credentials');
  const admin = await proxy.login(process.env.ADMIN_EMAIL ?? 'admin@example.com', process.env.ADMIN_PASSWORD ?? 'admin123');
  const customer = await registerAndLoginCustomer(proxy);

  const denied = await proxy.raw('/api/v1/admin/audit-logs', { token: customer.token });
  assert.equal(denied.status, 403);
  const audit = await proxy.api('/api/v1/admin/audit-logs', { token: admin.token });
  assert.ok(audit.result);

  const { departure, meetingPoints } = await createPriceTourAndOpenDeparture(proxy, admin.token);
  await eventually(async () => {
    const { result } = await proxy.api('/api/v1/admin/audit-logs?targetType=DEPARTURE&keyword=' + departure.id, {
      token: admin.token,
    });
    assert.ok(result.items.some(row =>
      row.targetId === String(departure.id) && row.actionCode === 'DEPARTURE_OPENED'));
  }, { timeoutMs: 15000, label: 'departure audit projected by Reporting' });

  const paid = await createAndPayBookingViaVnPay(proxy, config, customer, departure.id, meetingPoints[0].confirmationKey);
  assert.equal(paid.ipnRes.data.RspCode, '00');
  assert.equal(paid.ipnRes.data.Message, 'Confirm Success');

  const { result: invoice } = await eventually(async () => {
    const result = await proxy.api('/api/v1/invoice/direct/booking/' + paid.booking.id, { token: customer.token });
    assert.equal(result.result.status, 'PAID');
    return result;
  }, { timeoutMs: 15000, label: 'paid invoice' });
  assert.equal(Number(invoice.bookingId), Number(paid.booking.id));

  const pickup = await eventually(async () => {
    const result = await proxy.api('/api/v1/booking/book/' + paid.booking.id + '/pickup', { token: customer.token });
    assert.equal(result.result.pickupStatus, 'CONFIRMED');
    return result.result;
  }, { timeoutMs: 15000, label: 'booking confirmation and pickup' });
  assert.equal(pickup.selectedKey, meetingPoints[0].confirmationKey);

  const help = await proxy.api('/api/v1/ai/booking-help', {
    method: 'POST', token: customer.token, json: { message: `Booking #${paid.booking.id} đã thanh toán chưa?` },
  });
  assert.equal(help.result.selectedBookingId, Number(paid.booking.id));
  assert.equal(help.result.handled, true);

  await eventually(async () => {
    const { result } = await proxy.api('/api/v1/booking/operations/deliveries/' + paid.booking.id, {
      token: admin.token,
    });
    assert.ok(result.some(row => row.event_type === 'PAYMENT_SUCCEEDED'));
  }, { timeoutMs: 15000, label: 'payment confirmation queued in Notification' });
});
