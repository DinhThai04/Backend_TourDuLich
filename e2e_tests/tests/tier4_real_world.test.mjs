import { describe, it, before, after, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { resolveRuntimeConfig, shutdownMockRuntime } from '../lib/config.mjs';
import { ApiClient, assertRequestIdHeader } from '../lib/http_client.mjs';
import { SocketIoClient } from '../lib/socketio_client.mjs';
import {
  alphaToken,
  futureLocalDateTime,
  uniqueClientKey,
  uniqueEmail,
  uniquePersonName,
  uniquePhone,
  validAdultPassenger,
  validChildPassenger,
  validPermissionPayload,
  validRolePayload,
} from '../lib/fixtures.mjs';
import {
  completePastDueDepartureEndToEnd,
  createAndPayBookingViaVnPay,
  clearScenarioCustomer,
  createPriceTourAndOpenDeparture,
  createTourGuide,
  eventually,
  findCompletedDepartureWithPassenger,
  findPastDueOpenDeparture,
  getOrCreateCustomer,
  registerAndLoginCustomer,
} from './_helpers.mjs';

let config;
let client;
let admin;

async function loginWithIp(email, password, synthIp) {
  const { result } = await client.api('/api/v1/auth/users/login', {
    method: 'POST',
    headers: { 'X-Forwarded-For': synthIp },
    json: { email, password },
  });
  return { token: result.token, refreshToken: result.refreshToken, user: result.user };
}

before(async () => {
  config = await resolveRuntimeConfig();
  client = new ApiClient(config);
  admin = await client.getAdminSession();
});


beforeEach(() => {
  clearScenarioCustomer();
  client.useIsolatedFixturePeer();
});

after(async () => {
  await shutdownMockRuntime();
});

describe('Tier 4 — End-to-End Real-World Application Scenarios (Gateway + Nginx :80)', () => {
  it('T4-01: Customer Journey via Nginx :80 — SPA -> Browse -> Book Adult+Child -> VNPay IPN -> Invoice -> Closeout -> Review approval via Socket.IO', async () => {
    const edgeBase = config.frontendEnabled ? config.frontendUrl : config.gatewayUrl;
    if (config.frontendEnabled) {
      const spaHome = await client.raw('/', { method: 'GET', baseUrl: config.frontendUrl, verifyRequestId: false });
      assert.equal(spaHome.status, 200);
      assert.match(spaHome.headers.get('content-type') || '', /text\/html/i);
    }

    const proxyTours = await client.raw('/api/v1/tour/tours/list', {
      method: 'GET',
      baseUrl: edgeBase,
      verifyRequestId: false,
    });
    assert.equal(proxyTours.status, 200);
    assertRequestIdHeader(proxyTours, 'T4-01 edge /api/v1/tour/tours/list');

    const cust = await registerAndLoginCustomer(client);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { capacity: 15 });

    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
      [validAdultPassenger(), validChildPassenger()],
    );
    assert.equal(paid.ipnRes.data.RspCode, '00');

    await eventually(async () => {
      const { result: b } = await client.api(`/api/v1/booking/book/${paid.booking.id}`, {
        method: 'GET',
        baseUrl: edgeBase,
        token: cust.token,
        verifyRequestId: false,
      });
      assert.equal(b.status, 'CONFIRMED');
      const { result: invoice } = await client.api(`/api/v1/invoice/direct/booking/${paid.booking.id}`, {
        method: 'GET',
        baseUrl: edgeBase,
        token: cust.token,
        verifyRequestId: false,
      });
      assert.equal(invoice.status, 'PAID');
    }, { label: 'T4-01 booking CONFIRMED & invoice PAID' });

    // Confirm uncompleted future tour booking is NOT eligible for review
    const { result: futureElig } = await client.api(`/api/v1/auth/reviews/eligibility?tourId=${bundle.tour.id}`, {
      method: 'GET',
      token: cust.token,
    });
    assert.equal(futureElig.eligible, false);

    // Complete past-due departure end-to-end and exercise real eligible review + approval-triggered Socket.IO new_review
    const opsResult = await completePastDueDepartureEndToEnd(client, admin.token);
    const completed = opsResult.completed
      ? { departure: opsResult.departure, manifest: opsResult.manifest }
      : await findCompletedDepartureWithPassenger(client, admin.token);

    if (config.mode === 'mock') {
      assert.ok(completed, 'Expected completed departure with passenger in mock mode for T4-01 review');
    }

    if (completed) {
      let reviewerToken = null;
      try {
        const seedCust = await loginWithIp('seed.customer@example.test', 'TestPass@2026!', '198.51.100.51');
        const { result: elig } = await client.api(
          `/api/v1/auth/reviews/eligibility?tourId=${completed.departure.tourId}`,
          { method: 'GET', token: seedCust.token },
        );
        if (elig.eligible) reviewerToken = seedCust.token;
      } catch {}

      if (config.mode === 'mock') {
        assert.ok(reviewerToken, 'Expected seed.customer@example.test review-eligible in mock mode');
      }

      if (reviewerToken) {
        const sock = new SocketIoClient(config.socketUrl);
        await sock.connect(5000);
        sock.emit('join_room', `tour_${completed.departure.tourId}`);
        const content = `Trai nghiem tuyet voi T4 ${alphaToken(6)}`;
        const waitEv = sock.waitForEvent('new_review', 5000, (e) => e?.content === content);
        const { result: rev } = await client.api('/api/v1/auth/reviews', {
          method: 'POST',
          token: reviewerToken,
          json: { tourId: completed.departure.tourId, content, rating: 5 },
        });
        assert.equal(rev.content, content);
        assert.equal(rev.moderationStatus, 'PENDING');
        const publicFeed = await client.api(`/api/v1/auth/reviews/tour/${rev.tourId}`);
        assert.ok(!publicFeed.result.some(item => item.id === rev.id));
        await client.api(`/api/v1/auth/reviews/${rev.id}/moderation`, {
          method: 'PATCH', token: admin.token, json: { status: 'APPROVED', expectedStatus: 'PENDING' },
        });
        const ev = await waitEv;
        assert.equal(ev.content, content);
        sock.emit('leave_room', `tour_${completed.departure.tourId}`);
        await sock.close();
      }
    }
  });

  it('T4-02: Multi-Guest Family Booking (Adults + Underage Guardian), VNPay Settlement, Invoice, Pickup & Mail Reminder Dispatch', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, {
      daysAhead: 12,
      capacity: 20,
      adultPrice: 3600000,
      childPrice: 2400000,
    });

    const familyPax = [validAdultPassenger(), validAdultPassenger(), validChildPassenger()];
    const expectedTotal = 3600000 * 2 + 2400000;
    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
      familyPax,
    );
    assert.equal(Number(paid.quote.amount), expectedTotal);
    assert.equal(paid.ipnRes.data.RspCode, '00');

    const settledInv = await eventually(async () => {
      const { result: b } = await client.api(`/api/v1/booking/book/${paid.booking.id}`, {
        method: 'GET',
        token: cust.token,
      });
      assert.equal(b.status, 'CONFIRMED');
      const { result: inv } = await client.api(`/api/v1/invoice/direct/booking/${paid.booking.id}`, {
        method: 'GET',
        token: cust.token,
      });
      assert.equal(inv.status, 'PAID');
      return inv;
    }, { label: 'T4-02 family booking/invoice settled' });
    assert.equal(Number(settledInv.totalAmount), expectedTotal);

    const { result: txns } = await client.getInvoiceTransactions(admin.token, paid.booking.id);
    assert.ok(Array.isArray(txns) && txns.length >= 1);

    const { result: switched } = await client.selectBookingPickup(
      cust.token,
      paid.booking.id,
      bundle.meetingPoints[1].confirmationKey,
    );
    assert.equal(switched.selectedKey, bundle.meetingPoints[1].confirmationKey);

    if (config.mailInternalApiKey && config.mailInternalApiKey.length >= 32) {
      const { result: dry } = await client.api('/api/v1/booking/internal/mail/reminders/dispatch', {
        method: 'POST',
        headers: { 'X-Internal-Mail-Key': config.mailInternalApiKey },
        json: { dryRun: true, batchSize: 50, afterBookingId: 0 },
      });
      assert.equal(dry.dryRun, true);
    }

    const { result: deliveries } = await client.getDeliveries(admin.token, paid.booking.id);
    assert.ok(deliveries.some((d) => String(d.templateCode || '').includes('PAYMENT')));
    assert.ok(deliveries.some((d) => String(d.templateCode || '').includes('PICKUP')));
  });

  it('T4-03: Tour Launch (DRAFT->OPEN Gate) -> Meeting Point Revision -> Vehicle -> INCIDENT Proposal -> Refund & Activate', async () => {
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, {
      daysAhead: 3,
      includeImage: config.mode === 'mock' || config.cloudinaryLiveEnabled,
    });

    // 1. Verify brand-new DRAFT cannot open before meeting point is configured
    const { result: draft2 } = await client.api('/api/v1/tour/tour-departures', {
      method: 'POST',
      token: admin.token,
      json: {
        tourId: bundle.tour.id,
        departureDate: futureLocalDateTime(35, 8, 0),
        returnDate: futureLocalDateTime(38, 18, 0),
        capacity: 20,
      },
    });
    const blockedOpen = await client.raw(`/api/v1/tour/tour-departures/${draft2.id}/open`, {
      method: 'POST',
      token: admin.token,
    });
    assert.equal(blockedOpen.status, 409);

    // 2. Assign operating vehicle + create paid booking
    const { result: vehUpdated } = await client.api(`/api/v1/tour/tour-departures/${bundle.departure.id}/vehicle`, {
      method: 'PUT',
      token: admin.token,
      json: { vehicleId: 'VH-OTO-45' },
    });
    assert.equal(vehUpdated.operatingVehicleId, 'VH-OTO-45');

    const cust = await getOrCreateCustomer(client, admin.token);
    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
    );
    await eventually(async () => {
      const { result: b } = await client.api(`/api/v1/booking/book/${paid.booking.id}`, {
        method: 'GET',
        token: cust.token,
      });
      assert.equal(b.status, 'CONFIRMED');
    }, { label: 'T4-03 booking settled' });

    // 3. Revise meeting points -> NEEDS_RECONFIRMATION alert -> Admin pickup resolution
    const { result: newPoints } = await client.api(
      `/api/v1/tour/tour-departures/${bundle.departure.id}/meeting-point/options`,
      {
        method: 'PUT',
        token: admin.token,
        json: [
          {
            address: 'Cong Vien Cau Giay, Ha Noi',
            landmark: 'Cong chinh Duong Thanh Thai',
            arrivalTime: '06:15:00',
            directionsUrl: 'https://maps.example.com/caugiay',
          },
        ],
      },
    );
    const { result: alerts } = await client.api(
      `/api/v1/booking/operations/departures/alerts?bookingId=${paid.booking.id}`,
      { method: 'GET', token: admin.token },
    );
    assert.ok(alerts.items.some((a) => a.issue === 'NEEDS_RECONFIRMATION'));

    const pickupReason = `Cap nhat diem don cho khach T4 ${alphaToken(5)}`;
    const { result: resolvedPickup } = await client.assignAdminBookingPickup(admin.token, paid.booking.id, {
      confirmationKey: newPoints[0].confirmationKey,
      reason: pickupReason,
    });
    assert.equal(resolvedPickup.pickupStatus, 'CONFIRMED');

    // 4. Force-majeure INCIDENT proposal -> Customer REFUND -> Admin refund -> Shop activate
    const { result: latestDep } = await client.api(`/api/v1/tour/tour-departures/${bundle.departure.id}`, {
      method: 'GET',
      token: admin.token,
    });
    const { result: proposal } = await client.createShopBookingChange(admin.token, {
      clientKey: uniqueClientKey(),
      sourceId: bundle.departure.id,
      expectedVersion: latestDep.version ?? bundle.departure.version,
      reasonCode: 'UNAVOIDABLE_TRANSPORT_DISRUPTION',
      reason: `Cam duong dot xuat do sat lo quoc lo ${alphaToken(6)}`,
      evidence: 'Thong bao so 88/GTVT-QLVT ngay 27/11',
      originalCannotDepart: true,
      departureAt: futureLocalDateTime(26, 7, 30),
      returnAt: futureLocalDateTime(29, 18, 0),
      capacity: 20,
      responseDeadline: futureLocalDateTime(2, 12, 0),
    });

    const { result: mine } = await client.api('/api/v1/booking/changes/mine', {
      method: 'GET',
      token: cust.token,
    });
    const cr = (Array.isArray(mine) ? mine : []).find((c) => Number(c.booking_id ?? c.bookingId) === Number(paid.booking.id));
    assert.ok(cr);

    const { result: responded } = await client.respondBookingChange(cust.token, cr.id, {
      action: 'REFUND',
      expectedVersion: cr.version ?? 0,
      note: 'Yeu cau hoan tien T4-03',
    });

    const refundAmount = Number(paid.booking.totalAmount ?? paid.quote?.amount);
    await client.refundBookingChange(admin.token, cr.id, {
      expectedVersion: responded.version ?? ((cr.version ?? 0) + 1),
      externalRefundCompleted: true,
      amount: refundAmount,
      reference: `T4-REF-${paid.booking.id}`,
      note: 'Da hoan tien cho khach hang trong T4-03',
    });

    const { result: activated } = await client.activateShopBookingChange(admin.token, proposal.id);
    assert.equal(activated.status, 'COMPLETED');

    await eventually(async () => {
      const { result: audits } = await client.api('/api/v1/admin/audit-logs?page=0&size=20', {
        method: 'GET',
        token: admin.token,
      });
      assert.ok(Array.isArray(audits.items) && audits.items.length > 0);
    }, { label: 'T4-03 audit logs' });
  });

  it('T4-04: Customer >72h Self-Service Reschedule -> Admin Approve -> Updated Booking & Capacity Swap Verification', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const srcBundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 14, capacity: 15 });
    const { result: tgtDraft } = await client.api('/api/v1/tour/tour-departures', {
      method: 'POST',
      token: admin.token,
      json: {
        tourId: srcBundle.tour.id,
        departureDate: futureLocalDateTime(21, 7, 30),
        returnDate: futureLocalDateTime(24, 18, 0),
        capacity: 15,
      },
    });
    await client.api(`/api/v1/tour/tour-departures/${tgtDraft.id}/meeting-point/options`, {
      method: 'PUT',
      token: admin.token,
      json: [{ address: 'Nha hat lon Ha Noi', arrivalTime: '06:30:00', directionsUrl: 'https://maps.example.com/1' }],
    });
    const { result: tgtOpen } = await client.api(`/api/v1/tour/tour-departures/${tgtDraft.id}/open`, {
      method: 'POST',
      token: admin.token,
    });

    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      srcBundle.departure.id,
      srcBundle.meetingPoints[0].confirmationKey,
      [validAdultPassenger(), validAdultPassenger()],
    );
    await eventually(async () => {
      const { result: b } = await client.api(`/api/v1/booking/book/${paid.booking.id}`, {
        method: 'GET',
        token: cust.token,
      });
      assert.equal(b.status, 'CONFIRMED');
    }, { label: 'T4-04 booking CONFIRMED' });

    const { result: eligible } = await client.getEligibleBookingChanges(cust.token);
    assert.ok(eligible.some((r) => Number(r.id) === Number(paid.booking.id)));

    const { result: options } = await client.getBookingChangeOptions(cust.token, paid.booking.id);
    assert.ok(options.some((o) => Number(o.id) === Number(tgtOpen.id)));

    const { result: cr } = await client.createCustomerBookingChange(cust.token, {
      clientKey: uniqueClientKey(),
      bookingId: Number(paid.booking.id),
      targetId: tgtOpen.id,
      reason: 'Khach chu dong doi lich truoc 72h do thay doi lich bay',
    });

    const { result: approved } = await client.reviewBookingChange(admin.token, cr.id, {
      action: 'APPROVE',
      expectedVersion: cr.version ?? 0,
      note: 'Phe duyet doi lich T4-04',
    });
    assert.equal(approved.status, 'APPROVED');

    const { result: updatedBooking } = await client.api(`/api/v1/booking/book/${paid.booking.id}`, {
      method: 'GET',
      token: cust.token,
    });
    assert.equal(Number(updatedBooking.tourDepartureId), Number(tgtOpen.id));

    const { result: srcCap } = await client.api(`/api/v1/tour/tour-departures/${srcBundle.departure.id}/capacity`, {
      method: 'GET',
      token: admin.token,
    });
    const { result: tgtCap } = await client.api(`/api/v1/tour/tour-departures/${tgtOpen.id}/capacity`, {
      method: 'GET',
      token: admin.token,
    });
    assert.equal(srcCap.availableSeats, 15);
    assert.equal(tgtCap.availableSeats, 13);
  });

  it('T4-05: Guide Operations Lifecycle — Assign, Conflict Check, confirm-departure, Attendance, Checkpoints, Report & Closeout', async () => {
    const guide = await createTourGuide(client, admin.token);
    const found = await findPastDueOpenDeparture(client, admin.token);
    if (config.mode === 'mock') {
      assert.ok(found, 'Expected seeded past-due OPEN departure in mock mode for T4-05');
    }
    if (!found) {
      const { result: assigned } = await client.api('/api/v1/booking/operations/departures/assigned', {
        method: 'GET',
        token: guide.token,
      });
      assert.ok(Array.isArray(assigned));
      const futureBundle = await createPriceTourAndOpenDeparture(client, admin.token);
      const guardRes = await client.raw(`/api/v1/tour/departures/${futureBundle.departure.id}/confirm-departure`, {
        method: 'POST',
        token: admin.token,
        json: {},
      });
      assert.equal(guardRes.status, 409);
      return;
    }

    const { result: conflicts } = await client.getGuideConflicts(admin.token, found.departure.id, [guide.created.id]);
    assert.equal(conflicts[String(guide.created.id)], undefined);

    await client.api(`/api/v1/booking/operations/departures/${found.departure.id}/manifest/guide`, {
      method: 'PUT',
      token: admin.token,
      json: { accountId: guide.created.id, forceOverride: true, reason: 'T4 field execution' },
    });

    const { result: assigned } = await client.api('/api/v1/booking/operations/departures/assigned', {
      method: 'GET',
      token: guide.token,
    });
    assert.ok(assigned.includes(found.departure.id));

    const { result: confirmed } = await client.api(
      `/api/v1/tour/departures/${found.departure.id}/confirm-departure`,
      {
        method: 'POST',
        token: guide.token,
        json: { actualDepartureAt: found.departure.departureDate, reason: 'T4 guide departed on schedule' },
      },
    );
    assert.ok(['IN_PROGRESS', 'AWAITING_CLOSEOUT'].includes(confirmed.phase));

    for (const pax of found.manifest.passengers || []) {
      if (pax.status === 'EXPECTED') {
        await client.api(
          `/api/v1/booking/operations/departures/${found.departure.id}/manifest/passengers/${pax.customerId}`,
          { method: 'PUT', token: guide.token, json: { status: 'BOARDED', note: 'Checked in' } },
        );
        await client.api(
          `/api/v1/booking/operations/departures/${found.departure.id}/manifest/passengers/${pax.customerId}`,
          { method: 'PUT', token: guide.token, json: { status: 'RETURNED', note: 'Returned safely' } },
        );
      } else if (pax.status === 'BOARDED') {
        await client.api(
          `/api/v1/booking/operations/departures/${found.departure.id}/manifest/passengers/${pax.customerId}`,
          { method: 'PUT', token: guide.token, json: { status: 'RETURNED', note: 'Returned safely' } },
        );
      }
    }

    const { result: checkpoints } = await client.api(
      `/api/v1/booking/operations/departures/${found.departure.id}/manifest/itinerary`,
      { method: 'GET', token: guide.token },
    );
    for (const cp of checkpoints) {
      await client.api(
        `/api/v1/booking/operations/departures/${found.departure.id}/manifest/itinerary/${cp.id}`,
        { method: 'PATCH', token: guide.token, json: { status: 'COMPLETED', note: 'Done' } },
      );
    }

    await client.api(`/api/v1/booking/operations/departures/${found.departure.id}/manifest/report`, {
      method: 'PUT',
      token: guide.token,
      json: { submit: true, summary: 'Bao cao ket thuc chuyen T4 thanh cong', handoverNote: 'Ban giao ho so va khach hang day du' },
    });
    await client.api(`/api/v1/booking/operations/departures/${found.departure.id}/manifest/report/review`, {
      method: 'POST',
      token: admin.token,
      json: { approve: true, comment: 'Phe duyet T4' },
    });
    if (Date.parse(found.departure.returnDate) <= Date.now()) {
      const { result: done } = await client.api(
        `/api/v1/booking/operations/departures/${found.departure.id}/manifest/completion`,
        { method: 'PUT', token: admin.token, json: { note: 'Dong chuyen T4', override: false } },
      );
      assert.equal(done.phase, 'COMPLETED');
    }

    const { result: audits } = await client.api(
      `/api/v1/admin/audit-logs?targetType=DEPARTURE&page=0&size=20`,
      { method: 'GET', token: admin.token },
    );
    assert.ok(Array.isArray(audits.items) && audits.items.length >= 1);
  });

  it('T4-06: Admin RBAC Role/Permission Mutation -> sessionEpoch JWT Invalidation -> Re-login -> User Lock/Archive/Events Audit', async () => {
    const { result: perm } = await client.createPermission(admin.token, validPermissionPayload());
    const { result: role } = await client.createRole(
      admin.token,
      validRolePayload({ permissions: [{ id: perm.id }] }),
    );
    const email = uniqueEmail('rbacjourney');
    const password = 'TestPass@2026!';
    const { result: user } = await client.createManagedUser(admin.token, {
      username: uniquePersonName('RbacJourney'),
      email,
      phone: uniquePhone(),
      address: '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
      password,
      roleId: role.id,
    });

    const sess1 = await loginWithIp(email, password, '198.51.100.52');
    const epoch1 = JSON.parse(Buffer.from(sess1.token.split('.')[1], 'base64url').toString('utf8')).sessionEpoch;

    await client.updateRole(admin.token, {
      id: role.id,
      name: role.name,
      description: 'Mutated role permissions',
      active: true,
      permissions: [],
    });

    const staleCall = await client.raw(`/api/v1/auth/users/${user.id}`, {
      method: 'GET',
      token: sess1.token,
    });
    assert.equal(staleCall.status, 401);

    const sess2 = await loginWithIp(email, password, '198.51.100.52');
    const epoch2 = JSON.parse(Buffer.from(sess2.token.split('.')[1], 'base64url').toString('utf8')).sessionEpoch;
    assert.ok(Number(epoch2) > Number(epoch1));

    await client.updateUserStatus(admin.token, user.id, {
      status: 'LOCKED',
      reason: 'Tam khoa trong hanh trinh T4-06',
    });
    const afterLock = await client.raw(`/api/v1/auth/users/${user.id}`, {
      method: 'GET',
      token: sess2.token,
    });
    assert.equal(afterLock.status, 401);

    await client.archiveUser(admin.token, user.id, {
      reason: 'Luu tru tai khoan sau kiem tra T4-06',
    });
    const { result: events } = await client.getUserEvents(admin.token, user.id);
    assert.ok(events.length >= 2);
  });

  it('T4-07: Payment Anomaly -> Reconciliation Actionable Queue -> History -> Resolve & Delivery Retry + Integrity Rescan', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
    );

    const { result: rec } = await client.api('/api/v1/payment/reconciliation?view=ACTIONABLE', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(rec && Array.isArray(rec.items) && typeof rec.hasNext === 'boolean' && typeof rec.total === 'number');

    if (rec.items.length > 0) {
      const ref = rec.items[0].txnRef || rec.items[0].txn_ref;
      const { result: hist } = await client.getReconciliationHistory(admin.token, ref);
      assert.ok(Array.isArray(hist));
      const { result: resolved } = await client.resolveReconciliation(admin.token, ref, {
        action: 'PAYMENT_FOUND',
        amountVnd: Number(rec.items[0].amountVnd || 3500000),
        reference: `T4-REC-${Date.now()}`,
        note: 'Giai quyet doi soat thanh cong trong T4-07',
        confirmed: true,
      });
      assert.equal(resolved.status, 'RESOLVED');

      const { result: histView } = await client.api(
        `/api/v1/payment/reconciliation?view=HISTORY&txnRef=${encodeURIComponent(ref)}`,
        { method: 'GET', token: admin.token },
      );
      assert.ok(histView.items.some((r) => (r.txnRef || r.txn_ref) === ref));
    }

    const deliveries = await eventually(async () => {
      const { result: rows } = await client.getDeliveries(admin.token, paid.booking.id);
      assert.ok(Array.isArray(rows) && rows.length >= 1);
      return rows;
    }, { label: 'T4-07 deliveries >= 1' });

    if (config.mode === 'mock') {
      const { result: retried } = await client.retryDelivery(admin.token, paid.booking.id, deliveries[0].id, true);
      assert.equal(retried, true);
    }

    const { result: rescan } = await client.rescanOperationsIntegrity(admin.token);
    assert.ok(rescan && typeof rescan.checkedAt === 'string' && Array.isArray(rescan.items));
  });

  it('T4-08: AI Assistant Discovery -> Reset -> Authenticated booking-help & Nginx SPA/Proxy Fallback Journey', async () => {
    const { result: policies } = await client.api('/api/v1/ai/policies', { method: 'GET' });
    assert.ok(policies);

    const { result: conv } = await client.api('/api/v1/ai/conversations', {
      method: 'POST',
      expectedStatus: 201,
      headers: { 'X-Forwarded-For': '198.51.100.53' },
      json: {},
    });

    const { result: tourQa } = await client.api('/api/v1/ai/chat', {
      method: 'POST',
      headers: { 'X-Forwarded-For': '198.51.100.53' },
      json: {
        conversationId: conv.conversationId,
        requestId: crypto.randomUUID(),
        message: 'Điểm tập trung của tour này ở đâu?',
        selectedTourId: 1,
      },
    });
    assert.ok(tourQa.reply && tourQa.reply.length > 0);

    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
    );

    const { result: help } = await client.api('/api/v1/ai/booking-help', {
      method: 'POST',
      token: cust.token,
      json: {
        message: `Kiểm tra trạng thái mã đơn #${paid.booking.id}`,
        selectedBookingId: Number(paid.booking.id),
      },
    });
    assert.equal(help.handled, true);
    assert.equal(Number(help.selectedBookingId), Number(paid.booking.id));
    assert.ok(typeof help.reply === 'string' && help.reply.includes(String(paid.booking.id)));

    const { result: reset } = await client.api('/api/v1/ai/conversations/reset', {
      method: 'POST',
      headers: { 'X-Forwarded-For': '198.51.100.53' },
      json: { conversationId: conv.conversationId },
    });
    assert.notEqual(reset.conversationId, conv.conversationId);

    const llmRes = await client.raw('/api/v1/ai/chat', {
      method: 'POST',
      headers: { 'X-Forwarded-For': '198.51.100.53' },
      json: {
        conversationId: reset.conversationId,
        requestId: crypto.randomUUID(),
        message: 'Tư vấn lịch trình tự túc ngoài danh sách tour',
      },
    });
    if (config.aiLiveEnabled) {
      assert.ok([200, 503].includes(llmRes.status));
    } else {
      assert.equal(llmRes.status, 503);
    }

    if (config.frontendEnabled) {
      for (const spaPath of ['/', '/tours/detail/1', '/admin/inbox']) {
        const spaRes = await client.raw(spaPath, {
          method: 'GET',
          baseUrl: config.frontendUrl,
          verifyRequestId: false,
        });
        assert.equal(spaRes.status, 200);
        assert.match(spaRes.headers.get('content-type') || '', /text\/html/i);
      }
      const missingAsset = await client.raw('/assets/missing-t4-bundle.js', {
        method: 'GET',
        baseUrl: config.frontendUrl,
        verifyRequestId: false,
      });
      assert.equal(missingAsset.status, 404);
    } else {
      const gwProxy = await client.api('/api/v1/tour/locations/all', {
        method: 'GET',
        baseUrl: config.gatewayUrl,
      });
      assert.equal(gwProxy.status, 200);
    }
  });
});
