import assert from 'node:assert/strict';
import { setTimeout as delay } from 'node:timers/promises';
import { test } from 'node:test';
import { signVnpayParams } from '../../e2e_tests/lib/vnpay_signer.mjs';

const base = process.env.M3_ORDER_URL ?? 'http://127.0.0.1:18081';
const [bookingId, txnRef, paidAt] = (process.env.M3_SETTLEMENT_FIXTURE ?? '').split(/\s+/);
const bookingPath = '/booking/internal/booking/bookings/' + bookingId;
const invoicePath = '/invoice/internal/invoice/booking/' + bookingId;
const paymentPath = '/payment/internal/payment/booking/' + bookingId;
const keys = {
  Booking: process.env.BOOKING_INTERNAL_KEY,
  Payment: process.env.PAYMENT_INTERNAL_KEY,
  Invoice: process.env.INVOICE_INTERNAL_KEY,
};

async function read(path, domain) {
  const headers = domain ? { [`X-Internal-${domain}-Key`]: keys[domain] } : {};
  const response = await fetch(base + path, { headers, signal: AbortSignal.timeout(15000) });
  assert.equal(response.status, 200, path);
  return response.json();
}

async function eventually(readBody, expected) {
  for (let attempt = 0; attempt < 25; attempt++) {
    if (await readBody() === expected) return;
    await delay(500);
  }
  assert.fail('Asynchronous projection did not reach ' + expected);
}

function notify(txnRef, paidAt, amount = '20000000') {
  assert.match(txnRef, /^[\da-f]{32}$/);
  assert.match(paidAt, /^\d{14}$/);
  assert.ok(process.env.VNPAY_HASH_SECRET && process.env.VNPAY_TMN_CODE);
  const fields = {
    vnp_Amount: amount,
    vnp_PayDate: paidAt,
    vnp_ResponseCode: '00',
    vnp_TmnCode: process.env.VNPAY_TMN_CODE,
    vnp_TransactionNo: '123456',
    vnp_TransactionStatus: '00',
    vnp_TxnRef: txnRef,
  };
  const signature = signVnpayParams(fields, process.env.VNPAY_HASH_SECRET);
  const params = new URLSearchParams({ ...fields, vnp_SecureHash: signature });
  return read('/payment/vnpay/ipn?' + params);
}

test('signed VNPay settles once, confirms Booking and creates Invoice; refund projects to Invoice', async () => {
  assert.match(bookingId, /^\d+$/);
  assert.equal((await read(bookingPath, 'Booking')).status, 'PENDING_PAYMENT');
  assert.equal((await notify(txnRef, paidAt, '1000')).RspCode, '04');
  assert.equal((await read(bookingPath, 'Booking')).status, 'PENDING_PAYMENT');
  const accepted = await notify(txnRef, paidAt);
  assert.equal(accepted.RspCode, '00');
  assert.equal(accepted.Message, 'Confirm Success');
  assert.equal((await notify(txnRef, paidAt)).RspCode, '02');
  assert.equal((await read(paymentPath, 'Payment')).status, 'PAID');

  await eventually(async () => (await read(bookingPath + '/reservation', 'Booking')).status, 'PAID');
  assert.equal((await read(bookingPath, 'Booking')).status, 'CONFIRMED');
  await eventually(async () => {
    const response = await fetch(base + invoicePath, {
      headers: { 'X-Internal-Invoice-Key': keys.Invoice }, signal: AbortSignal.timeout(6000),
    });
    if (response.status === 404) return null;
    assert.equal(response.status, 200);
    return (await response.json()).status;
  }, 'PAID');

  const params = new URLSearchParams({ bookingId, amountVnd: '200000', reference: 'm3-refund-' + txnRef });
  const refund = await fetch(base + '/payment/internal/payment/refund?' + params, {
    method: 'POST', headers: { 'X-Internal-Payment-Key': keys.Payment }, signal: AbortSignal.timeout(6000),
  });
  assert.equal(refund.status, 200, await refund.text());
  assert.equal((await read(paymentPath, 'Payment')).status, 'REFUNDED');
  await eventually(async () => (await read(invoicePath, 'Invoice')).status, 'REFUNDED');
});

test('late VNPay payment opens reconciliation and leaves the booking unpaid', async () => {
  const [lateBookingId, lateTxnRef, , latePaidAt] = (process.env.M3_LATE_FIXTURE ?? '').split(/\s+/);
  assert.match(lateBookingId, /^\d+$/);
  const lateBooking = '/booking/internal/booking/bookings/' + lateBookingId;
  const evidencePath = '/payment/internal/payment/bookings/' + lateBookingId + '/evidence';

  assert.equal((await read(lateBooking, 'Booking')).status, 'PENDING_PAYMENT');
  for (let attempt = 0; attempt < 2; attempt++) {
    const response = await notify(lateTxnRef, latePaidAt);
    assert.equal(response.RspCode, '00');
    assert.equal(response.Message, 'Received for reconciliation');
  }
  const evidence = await read(evidencePath, 'Payment');
  assert.equal(evidence.openReconciliation, true);
  assert.equal(evidence.paidPayment, false);
  assert.equal((await read(lateBooking, 'Booking')).status, 'PENDING_PAYMENT');
});
