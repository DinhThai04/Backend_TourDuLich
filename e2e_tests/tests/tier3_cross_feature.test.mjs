import { describe, it, before, after, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { resolveRuntimeConfig, shutdownMockRuntime } from '../lib/config.mjs';
import { ApiClient } from '../lib/http_client.mjs';
import { SocketIoClient } from '../lib/socketio_client.mjs';
import {
  alphaToken,
  buildMultipartImageFormData,
  buildTourFormData,
  futureLocalDateTime,
  minimalJpegBuffer,
  minimalPngBuffer,
  uniqueClientKey,
  uniqueEmail,
  uniquePersonName,
  uniquePhone,
  validAdultPassenger,
  validPermissionPayload,
  validRolePayload,
} from '../lib/fixtures.mjs';
import {
  completePastDueDepartureEndToEnd,
  createAndPayBookingViaVnPay,
  clearScenarioCustomer,
  departureVersion,
  createPriceTourAndOpenDeparture,
  createTourGuide,
  eventually,
  findCompletedDepartureWithPassenger,
  findPastDueOpenDeparture,
  getOrCreateCustomer,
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

describe('Tier 3 — Cross-Feature Pairwise Integration Flows', () => {
  it('T3-01: Auth -> Catalog -> Booking -> VNPay IPN -> Invoice PAID -> Mail Outbox Delivery', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { capacity: 12 });
    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
    );
    assert.equal(paid.ipnRes.data.RspCode, '00');

    await eventually(async () => {
      const { result: booking } = await client.api(`/api/v1/booking/book/${paid.booking.id}`, {
        method: 'GET',
        token: cust.token,
      });
      assert.equal(booking.status, 'CONFIRMED');
    }, { label: 'T3-01 booking CONFIRMED' });

    await eventually(async () => {
      const { result: invoice } = await client.api(`/api/v1/invoice/direct/booking/${paid.booking.id}`, {
        method: 'GET',
        token: cust.token,
      });
      assert.equal(invoice.status, 'PAID');
    }, { label: 'T3-01 invoice PAID' });

    await eventually(async () => {
      const { result: deliveries } = await client.getDeliveries(admin.token, paid.booking.id);
      assert.ok(Array.isArray(deliveries) && deliveries.length >= 1);
    }, { label: 'T3-01 deliveries >= 1' });
  });

  it('T3-02: Paid Booking -> Guide -> confirm-departure -> Attendance/Report -> Closeout -> Review approval + Socket.IO new_review', async () => {
    const sock = new SocketIoClient(config.socketUrl);
    await sock.connect(5000);

    // 1. Verify fresh customer on future departure is NOT eligible (completion gate)
    const freshCust = await getOrCreateCustomer(client, admin.token, { fresh: true });
    const futureBundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 15 });
    const futurePaid = await createAndPayBookingViaVnPay(
      client,
      config,
      freshCust,
      futureBundle.departure.id,
      futureBundle.meetingPoints[0].confirmationKey,
    );
    await eventually(async () => {
      const { result: b } = await client.api(`/api/v1/booking/book/${futurePaid.booking.id}`, {
        method: 'GET',
        token: freshCust.token,
      });
      assert.equal(b.status, 'CONFIRMED');
    }, { label: 'T3-02 future booking CONFIRMED' });
    const { result: ineligible } = await client.api(
      `/api/v1/auth/reviews/eligibility?tourId=${futureBundle.tour.id}`,
      { method: 'GET', token: freshCust.token },
    );
    assert.equal(ineligible.eligible, false, 'Uncompleted future departure must NOT be review-eligible');

    // 2. Complete a past-due OPEN departure end-to-end (or verify 409 pre-departure guard if none seeded in live)
    const opsResult = await completePastDueDepartureEndToEnd(client, admin.token);
    if (config.mode === 'mock') {
      assert.equal(opsResult.completed, true, 'Expected past-due OPEN departure completed in mock mode');
      assert.equal(opsResult.manifest.phase, 'COMPLETED');
    } else if (opsResult.mode === 'PRE_DEPARTURE_GUARD') {
      assert.equal(opsResult.guardStatus, 409);
    }

    // 3. Verify eligible review + approval-triggered Socket.IO new_review broadcast on completed departure
    const completed = opsResult.completed
      ? { departure: opsResult.departure, manifest: opsResult.manifest }
      : await findCompletedDepartureWithPassenger(client, admin.token);

    if (config.mode === 'mock') {
      assert.ok(completed, 'Expected completed departure with passenger for T3-02 review');
    }

    if (completed) {
      let reviewer = null;
      try {
        const seedCust = await loginWithIp('seed.customer@example.test', 'TestPass@2026!', '198.51.100.41');
        const { result: elig } = await client.api(
          `/api/v1/auth/reviews/eligibility?tourId=${completed.departure.tourId}`,
          { method: 'GET', token: seedCust.token },
        );
        if (elig.eligible) {
          reviewer = seedCust;
        }
      } catch {}

      if (config.mode === 'mock') {
        assert.ok(reviewer, 'Expected seed.customer@example.test to be review-eligible in mock mode');
      }

      if (reviewer) {
        sock.emit('join_room', `tour_${completed.departure.tourId}`);
        const marker = `T3-02 Eligible Review ${alphaToken(6)}`;
        const waitPromise = sock.waitForEvent('new_review', 5000, (ev) => ev?.content === marker);
        const { result: rev } = await client.api('/api/v1/auth/reviews', {
          method: 'POST',
          token: reviewer.token,
          json: { tourId: completed.departure.tourId, content: marker, rating: 5 },
        });
        assert.equal(rev.content, marker);
        assert.equal(rev.moderationStatus, 'PENDING');
        const publicFeed = await client.api(`/api/v1/auth/reviews/tour/${rev.tourId}`);
        assert.ok(!publicFeed.result.some(item => item.id === rev.id));
        await client.api(`/api/v1/auth/reviews/${rev.id}/moderation`, {
          method: 'PATCH', token: admin.token, json: { status: 'APPROVED', expectedStatus: 'PENDING' },
        });
        const broadcast = await waitPromise;
        assert.equal(broadcast.content, marker);
        sock.emit('leave_room', `tour_${completed.departure.tourId}`);
      }
    }
    await sock.close();
  });

  it('T3-03: Meeting Point edit rotates confirmationKey -> NEEDS_RECONFIRMATION Alert -> Admin Pickup + reason -> Audit Log', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 3 });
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
      const { result: inv } = await client.api(`/api/v1/invoice/direct/booking/${paid.booking.id}`, {
        method: 'GET',
        token: cust.token,
      });
      assert.equal(inv.status, 'PAID');
    }, { label: 'T3-03 booking/invoice settled' });

    const { result: rotatedPoints } = await client.api(
      `/api/v1/tour/tour-departures/${bundle.departure.id}/meeting-point/options`,
      {
        method: 'PUT',
        token: admin.token,
        json: [
          {
            address: 'Ben Xe My Dinh, Nam Tu Liem, Ha Noi',
            landmark: 'Cong so 2',
            arrivalTime: '05:45:00',
            directionsUrl: 'https://maps.example.com/mydinh',
          },
        ],
      },
    );
    assert.notEqual(rotatedPoints[0].confirmationKey, bundle.meetingPoints[0].confirmationKey);

    const { result: pickupBefore } = await client.getBookingPickup(cust.token, paid.booking.id);
    assert.equal(pickupBefore.pickupStatus, 'NEEDS_RECONFIRMATION');
    assert.equal(pickupBefore.selectedKey, null);

    const { result: alerts } = await client.api(
      `/api/v1/booking/operations/departures/alerts?bookingId=${paid.booking.id}`,
      { method: 'GET', token: admin.token },
    );
    assert.ok(Array.isArray(alerts.items));
    assert.ok(alerts.items.some((a) => a.issue === 'NEEDS_RECONFIRMATION'));

    const reasonText = `Admin xac nhan lai diem don E2E ${alphaToken(5)}`;
    const { result: assigned } = await client.assignAdminBookingPickup(admin.token, paid.booking.id, {
      confirmationKey: rotatedPoints[0].confirmationKey,
      reason: reasonText,
    });
    assert.equal(assigned.pickupStatus, 'CONFIRMED');
    assert.equal(assigned.selectedKey, rotatedPoints[0].confirmationKey);

    await eventually(async () => {
      const { result: auditPage } = await client.api(
        `/api/v1/admin/audit-logs?keyword=${encodeURIComponent(reasonText)}`,
        { method: 'GET', token: admin.token },
      );
      assert.ok(Array.isArray(auditPage.items) && auditPage.items.length >= 1);
    }, { label: 'T3-03 pickup audit log' });
  });

  it('T3-04: Force-Majeure INCIDENT suspension -> Replacement departure -> Customer Refund -> Admin Refund Audit', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 14 });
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
      const { result: inv } = await client.api(`/api/v1/invoice/direct/booking/${paid.booking.id}`, {
        method: 'GET',
        token: cust.token,
      });
      assert.equal(inv.status, 'PAID');
    }, { label: 'T3-04 booking/invoice settled' });

    const incidentReason = `Bao lon gay chia cat giao thong khu vuc mien Trung ${alphaToken(6)}`;
    const { result: shopRes } = await client.createShopBookingChange(admin.token, {
      clientKey: uniqueClientKey(),
      sourceId: bundle.departure.id,
      expectedVersion: await departureVersion(client, admin.token, bundle.departure.id),
      reasonCode: 'NATURAL_DISASTER',
      reason: incidentReason,
      evidence: 'Cong van canh bao thoi tiet so 123/TB-KTTV',
      originalCannotDepart: true,
      departureAt: futureLocalDateTime(22, 7, 30),
      returnAt: futureLocalDateTime(25, 18, 0),
      capacity: 20,
      responseDeadline: futureLocalDateTime(12, 12, 0),
    });
    assert.ok(shopRes);

    const { result: myChanges } = await client.api('/api/v1/booking/changes/mine', {
      method: 'GET',
      token: cust.token,
    });
    const list = Array.isArray(myChanges) ? myChanges : myChanges.items || myChanges.content || [];
    const cr = list.find((c) => Number(c.booking_id ?? c.bookingId) === Number(paid.booking.id));
    assert.ok(cr, 'Expected change request created for affected paid booking');

    const { result: responded } = await client.respondBookingChange(cust.token, cr.id, {
      action: 'REFUND',
      expectedVersion: cr.version ?? 0,
      note: 'Khach chon hoan tien',
    });

    const refundAmount = Number(paid.booking.totalAmount ?? paid.quote?.amount);
    const { result: refunded } = await client.refundBookingChange(admin.token, cr.id, {
      expectedVersion: responded?.version ?? ((cr.version ?? 0) + 1),
      externalRefundCompleted: true,
      amount: refundAmount,
      reference: `REFUND-${paid.booking.id}`,
      note: 'Da hoan tien day du qua chuyen khoan ngan hang',
    });
    assert.ok(refunded);

    await eventually(async () => {
      const { result: audits } = await client.api('/api/v1/admin/audit-logs?page=0&size=20', {
        method: 'GET',
        token: admin.token,
      });
      assert.ok(Array.isArray(audits.items) && audits.items.length >= 1);
    }, { label: 'T3-04 refund audit log' });
  });

  it('T3-05: Catalog Tour/Price create -> Search -> AI Deterministic Tour Chat', async () => {
    const title = `Tour Bien Nha Trang ${alphaToken(6)}`;
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, {
      tourTitle: title,
      adultPrice: 4400000,
    });

    const { result: searchRes } = await client.api(
      `/api/v1/tour/tours/search?title=${encodeURIComponent(title)}&page=0&size=5`,
      { method: 'GET' },
    );
    assert.ok(searchRes.content.some((t) => t.id === bundle.tour.id));

    const { result: conv } = await client.api('/api/v1/ai/conversations', {
      method: 'POST',
      expectedStatus: 201,
      headers: { 'X-Forwarded-For': '198.51.100.42' },
      json: {},
    });
    const { result: aiReply } = await client.api('/api/v1/ai/chat', {
      method: 'POST',
      headers: { 'X-Forwarded-For': '198.51.100.42' },
      json: {
        conversationId: conv.conversationId,
        requestId: crypto.randomUUID(),
        message: 'Điểm tập trung của tour này ở đâu?',
        selectedTourId: bundle.tour.id,
        selectedDepartureId: bundle.departure.id,
      },
    });
    assert.ok(aiReply.reply && aiReply.reply.length > 0);
  });

  it('T3-06: Booking Hold -> Capacity Decremented -> AI booking-help -> Cancel -> Capacity Restored', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { capacity: 8 });
    const { result: booking } = await client.api('/api/v1/booking/book/create', {
      method: 'POST',
      token: cust.token,
      json: {
        userId: String(cust.user.id),
        tourDepartureId: String(bundle.departure.id),
        clientKey: uniqueClientKey(),
        pickupConfirmationKey: bundle.meetingPoints[0].confirmationKey,
        listOfCustomers: [validAdultPassenger(), validAdultPassenger()],
      },
    });

    const { result: capAfterHold } = await client.api(
      `/api/v1/tour/tour-departures/${bundle.departure.id}/capacity`,
      { method: 'GET', token: admin.token },
    );
    assert.equal(capAfterHold.availableSeats, 6);

    const { result: help } = await client.api('/api/v1/ai/booking-help', {
      method: 'POST',
      token: cust.token,
      json: {
        message: `Kiểm tra trạng thái mã đơn #${booking.id}`,
        selectedBookingId: Number(booking.id),
      },
    });
    assert.equal(help.handled, true);
    assert.equal(Number(help.selectedBookingId), Number(booking.id));
    assert.ok(typeof help.reply === 'string' && help.reply.includes(String(booking.id)));

    await client.api(`/api/v1/booking/book/${booking.id}`, {
      method: 'DELETE',
      token: cust.token,
    });
    const { result: capRestored } = await client.api(
      `/api/v1/tour/tour-departures/${bundle.departure.id}/capacity`,
      { method: 'GET', token: admin.token },
    );
    assert.equal(capRestored.availableSeats, 8);
  });

  it('T3-07: Change-password revokes prior user token while anonymous catalog reads stay open', async () => {
    const cust = await getOrCreateCustomer(client, admin.token, { fresh: true });
    const staleToken = cust.token;
    await client.api('/api/v1/auth/users/Change-password', {
      method: 'POST',
      token: staleToken,
      json: {
        oldPassword: cust.payload.password,
        newPassword: 'UpdatedPass@2026!',
        confirmPassword: 'UpdatedPass@2026!',
      },
    });

    const protectedWithStale = await client.raw(`/api/v1/auth/users/${cust.user.id}`, {
      method: 'GET',
      token: staleToken,
    });
    assert.equal(protectedWithStale.status, 401);

    const anonCatalog = await client.api('/api/v1/tour/tours/search?page=0&size=3', {
      method: 'GET',
      token: staleToken,
    });
    assert.equal(anonCatalog.status, 200);
  });

  it('T3-08: Gateway confirm-departure precedence & admin-audit-logs actors/detail routing', async () => {
    const found = await findPastDueOpenDeparture(client, admin.token);
    if (config.mode === 'mock') {
      assert.ok(found, 'Expected seeded past-due OPEN departure in mock mode for T3-08');
    }
    if (found) {
      await client.api(`/api/v1/tour/departures/${found.departure.id}/confirm-departure`, {
        method: 'POST',
        token: admin.token,
        json: { actualDepartureAt: found.departure.departureDate, reason: 'Gateway precedence verify' },
      });
    } else {
      const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
      const res = await client.raw(`/api/v1/tour/departures/${bundle.departure.id}/confirm-departure`, {
        method: 'POST',
        token: admin.token,
        json: {},
      });
      assert.equal(res.status, 409);
    }

    const { result: actors } = await client.api('/api/v1/admin/audit-logs/actors?keyword=', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(Array.isArray(actors));
    const logs = await eventually(async () => {
      const { result: page } = await client.api('/api/v1/admin/audit-logs?page=0&size=5', {
        method: 'GET',
        token: admin.token,
      });
      assert.ok(page && Array.isArray(page.items));
      if (found) {
        assert.ok(page.items.length >= 1);
      }
      return page;
    }, { label: 'T3-08 admin audit logs' });
    if (logs.items.length > 0) {
      const { result: detail } = await client.api(`/api/v1/admin/audit-logs/${logs.items[0].id}`, {
        method: 'GET',
        token: admin.token,
      });
      assert.equal(detail.id, logs.items[0].id);
    }
  });

  it('T3-09: Tour + Pricing + Image Upload -> File Media List -> Catalog & Search Service Consistency', async () => {
    const { result: depLocs } = await client.api('/api/v1/tour/locations/departures', { method: 'GET' });
    const { result: destLocs } = await client.api('/api/v1/tour/locations/destinations', { method: 'GET' });
    const { result: price } = await client.api('/api/v1/pricing/prices', {
      method: 'POST',
      token: admin.token,
      json: { adultPrice: 4250000, childPrice: 2950000, toddlerPrice: 1300000, infantPrice: 350000, singleSupplementPrice: 750000 },
    });
    const uniqueTitle = `Pairwise Tour ${alphaToken(6)}`;
    const fd = buildTourFormData({
      tourTitle: uniqueTitle,
      departureLocationId: depLocs[0].id,
      destinationLocationId: destLocs[0].id,
      basePrice: 4250000,
      tourPriceId: price.id,
      includeImage: config.mode === 'mock' || config.cloudinaryLiveEnabled,
    });
    const { result: tour } = await client.api('/api/v1/tour/tours', { method: 'POST', token: admin.token, body: fd });

    const media = await client.getTourMedia([tour.id]);
    assert.ok(Array.isArray(media.data));

    const { result: catSearch } = await client.api(
      `/api/v1/tour/tours/search?title=${encodeURIComponent(uniqueTitle)}&page=0&size=5`,
      { method: 'GET' },
    );
    assert.ok(catSearch.content.some((t) => Number(t.id) === Number(tour.id)));

    const destName = destLocs[0]?.locationName || 'Đà Nẵng';
    const { result: svcSearch } = await client.api(
      `/api/v1/search/tours/search?destinationLocation=${encodeURIComponent(destName)}&page=0&size=10`,
      { method: 'GET' },
    );
    assert.ok(Array.isArray(svcSearch.content));
  });

  it('T3-10: Vehicle Assign + Multi-Stop Meeting Points -> Paid Booking -> Pickup Switch -> Mail Outbox Deliveries', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 11 });
    await client.api(`/api/v1/tour/tour-departures/${bundle.departure.id}/vehicle`, {
      method: 'PUT',
      token: admin.token,
      json: { vehicleId: 'VH-OTO-45' },
    });

    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
    );
    await eventually(async () => {
      const { result: b } = await client.api(`/api/v1/booking/book/${paid.booking.id}`, { method: 'GET', token: cust.token });
      assert.equal(b.status, 'CONFIRMED');
    }, { label: 'T3-10 booking CONFIRMED' });

    const { result: switched } = await client.selectBookingPickup(
      cust.token,
      paid.booking.id,
      bundle.meetingPoints[1].confirmationKey,
    );
    assert.equal(switched.selectedKey, bundle.meetingPoints[1].confirmationKey);

    await client.announcePickup(admin.token, bundle.departure.id);
    const { result: deliveries } = await client.getDeliveries(admin.token, paid.booking.id);
    assert.ok(deliveries.some((d) => String(d.templateCode || '').includes('PICKUP')));
  });

  it('T3-11: Customer >=72h Reschedule -> Admin APPROVE -> Departure Capacity Swap & Audit Log', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const srcBundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 14, capacity: 10 });
    const { result: tgtDraft } = await client.api('/api/v1/tour/tour-departures', {
      method: 'POST',
      token: admin.token,
      json: {
        tourId: srcBundle.tour.id,
        departureDate: futureLocalDateTime(21, 7, 30),
        returnDate: futureLocalDateTime(24, 18, 0),
        capacity: 10,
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
    );
    await eventually(async () => {
      const { result: b } = await client.api(`/api/v1/booking/book/${paid.booking.id}`, { method: 'GET', token: cust.token });
      assert.equal(b.status, 'CONFIRMED');
    }, { label: 'T3-11 booking CONFIRMED' });

    const { result: cr } = await client.createCustomerBookingChange(cust.token, {
      clientKey: uniqueClientKey(),
      bookingId: Number(paid.booking.id),
      targetId: tgtOpen.id,
      reason: 'Doi lich sang tuan sau >=72h',
    });
    await client.reviewBookingChange(admin.token, cr.id, {
      action: 'APPROVE',
      expectedVersion: cr.version ?? 0,
      note: 'Duyet doi lich pairwise T3-11',
    });

    const { result: srcCap } = await client.api(`/api/v1/tour/tour-departures/${srcBundle.departure.id}/capacity`, {
      method: 'GET',
      token: admin.token,
    });
    const { result: tgtCap } = await client.api(`/api/v1/tour/tour-departures/${tgtOpen.id}/capacity`, {
      method: 'GET',
      token: admin.token,
    });
    assert.equal(srcCap.availableSeats, 10);
    assert.equal(tgtCap.availableSeats, 9);

    const { result: audits } = await client.api('/api/v1/admin/audit-logs?page=0&size=20', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(audits.items.some((a) => String(a.actionCode || '').includes('RESCHEDULED') || String(a.targetId) === String(paid.booking.id)));
  });

  it('T3-12: Shop INCIDENT Proposal -> Customer ACCEPT -> REPLACEMENT_ONLY Operability & Action Inbox Check', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 5 });
    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
    );
    await eventually(async () => {
      const { result: b } = await client.api(`/api/v1/booking/book/${paid.booking.id}`, { method: 'GET', token: cust.token });
      assert.equal(b.status, 'CONFIRMED');
    }, { label: 'T3-12 booking CONFIRMED' });

    const { result: prop } = await client.createShopBookingChange(admin.token, {
      clientKey: uniqueClientKey(),
      sourceId: bundle.departure.id,
      expectedVersion: await departureVersion(client, admin.token, bundle.departure.id),
      reasonCode: 'OFFICIAL_SAFETY_RESTRICTION',
      reason: 'Tam hoan lich cu va chuyen sang chuyen thay the an toan',
      evidence: 'Quyet dinh tam dung luu thong so 55/QD-UBND',
      originalCannotDepart: true,
      departureAt: futureLocalDateTime(12, 7, 30),
      returnAt: futureLocalDateTime(15, 18, 0),
      capacity: 20,
      responseDeadline: futureLocalDateTime(4, 12, 0),
    });

    const { result: mine } = await client.api('/api/v1/booking/changes/mine', { method: 'GET', token: cust.token });
    const cr = (Array.isArray(mine) ? mine : []).find((c) => Number(c.booking_id ?? c.bookingId) === Number(paid.booking.id));
    const { result: accepted } = await client.respondBookingChange(cust.token, cr.id, {
      action: 'ACCEPT',
      expectedVersion: cr.version ?? 0,
      note: 'Dong y di chuyen thay the',
    });
    assert.equal(accepted.status, 'ACCEPTED');

    const { result: repVeh } = await client.api(`/api/v1/tour/tour-departures/${prop.target_departure_id}/vehicle`, {
      method: 'PUT',
      token: admin.token,
      json: { vehicleId: 'VH-OTO-45' },
    });
    assert.equal(repVeh.operatingVehicleId, 'VH-OTO-45');

    const { result: repManifest } = await client.api(
      `/api/v1/booking/operations/departures/${prop.target_departure_id}/manifest`,
      { method: 'GET', token: admin.token },
    );
    assert.notEqual(repManifest.phase, 'OVERDUE_UNCONFIRMED');
  });

  it('T3-13: RBAC Role Mutation -> sessionEpoch JWT Revocation -> Re-login -> User Lock & Archive Audit', async () => {
    const { result: perms } = await client.api('/api/v1/auth/permissions/list', { method: 'GET', token: admin.token });
    const { result: role } = await client.createRole(
      admin.token,
      validRolePayload({ permissions: [{ id: perms[0].id }] }),
    );
    const email = uniqueEmail('rbacpair');
    const password = 'TestPass@2026!';
    const { result: user } = await client.createManagedUser(admin.token, {
      username: uniquePersonName('PairwiseUser'),
      email,
      phone: uniquePhone(),
      address: '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
      password,
      roleId: role.id,
    });
    const sess1 = await loginWithIp(email, password, '198.51.100.43');
    await client.updateRole(admin.token, {
      id: role.id,
      name: role.name,
      description: 'Updated pairwise role',
      active: true,
      permissions: [],
    });

    const staleRes = await client.raw(`/api/v1/auth/users/${user.id}`, { method: 'GET', token: sess1.token });
    assert.equal(staleRes.status, 401);

    const sess2 = await loginWithIp(email, password, '198.51.100.43');
    await client.updateUserStatus(admin.token, user.id, { status: 'LOCKED', reason: 'Lock pairwise check' });
    const afterLock = await client.raw(`/api/v1/auth/users/${user.id}`, { method: 'GET', token: sess2.token });
    assert.equal(afterLock.status, 401);

    await client.archiveUser(admin.token, user.id, { reason: 'Archive after lock pairwise check' });
    const { result: events } = await client.getUserEvents(admin.token, user.id);
    assert.ok(events.length >= 2);
  });

  it('T3-14: File Avatar Upload + Owner Lookup + Binary Download + Location Image + Orphan Cleanup', async (t) => {
    if (config.mode === 'live' && !config.cloudinaryLiveEnabled) {
      t.skip('Cloudinary credentials are required for the successful media lifecycle.');
      return;
    }
    const cust = await getOrCreateCustomer(client, admin.token);
    const avt = await client.uploadAvatar(cust.token, cust.user.id, minimalPngBuffer(), 'p3.png', 'image/png');
    assert.ok(avt.data?.url);

    const owner = await client.getFileByOwner(cust.user.id);
    assert.equal(owner.data.url, avt.data.url);

    if (config.mode === 'mock') {
      const bin = await client.downloadBinary(avt.data.url, { verifyRequestId: false });
      assert.equal(bin.status, 200);
      assert.ok(bin.buffer.length > 0);
    }

    const locUp = await client.uploadLocationImage(admin.token, minimalJpegBuffer(), { locationId: 1 });
    assert.ok(locUp.data?.url);

    const orphans = await client.getTourOrphans(admin.token, 0);
    if (orphans.data.content.length > 0) {
      await client.deleteTourOrphan(admin.token, orphans.data.content[0].id);
    }
  });

  it('T3-15: Reconciliation (ACTIONABLE -> history -> resolve -> HISTORY) + Delivery Retry + Integrity Rescan', async () => {
    const { result: actionable } = await client.api('/api/v1/payment/reconciliation?view=ACTIONABLE', {
      method: 'GET',
      token: admin.token,
    });
    if (actionable.items.length > 0) {
      const ref = actionable.items[0].txnRef || actionable.items[0].txn_ref;
      const { result: hist } = await client.getReconciliationHistory(admin.token, ref);
      assert.ok(Array.isArray(hist));
      await client.resolveReconciliation(admin.token, ref, {
        action: 'PAYMENT_FOUND',
        amountVnd: Number(actionable.items[0].amountVnd || 3500000),
        reference: `T3-REC-${Date.now()}`,
        note: 'Resolved in pairwise T3-15',
        confirmed: true,
      });
      const { result: histView } = await client.api(`/api/v1/payment/reconciliation?view=HISTORY&txnRef=${encodeURIComponent(ref)}`, {
        method: 'GET',
        token: admin.token,
      });
      assert.ok(histView.items.some((r) => (r.txnRef || r.txn_ref) === ref));
    }

    const { result: rescan } = await client.rescanOperationsIntegrity(admin.token);
    assert.ok(typeof rescan.checkedAt === 'string' && Array.isArray(rescan.items));
  });

  it('T3-16: Guide Conflict Check -> forceOverride Assignment -> Manifest Contacts -> Audit Log', async () => {
    const { result: roles } = await client.api('/api/v1/auth/roles', { method: 'GET', token: admin.token });
    const guideRole = roles.find(
      (r) => String(r.name || '').toLowerCase() === 'hướng dẫn viên' ||
        (Array.isArray(r.permissions) && r.permissions.some((p) => p.code === 'TOUR_GUIDE_OPERATE')),
    );
    const email = uniqueEmail('guidep3');
    const password = 'TestPass@2026!';
    const { result: guideUser } = await client.createManagedUser(admin.token, {
      username: uniquePersonName('GuidePairwise'),
      email,
      phone: uniquePhone(),
      address: '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
      password,
      roleId: guideRole.id,
    });
    const guideSess = await loginWithIp(email, password, '198.51.100.44');

    const depDate = futureLocalDateTime(44, 7, 30);
    const retDate = futureLocalDateTime(47, 18, 0);
    const b1 = await createPriceTourAndOpenDeparture(client, admin.token, { departureDate: depDate, returnDate: retDate });
    const b2 = await createPriceTourAndOpenDeparture(client, admin.token, { departureDate: depDate, returnDate: retDate });

    await client.api(`/api/v1/booking/operations/departures/${b1.departure.id}/manifest/guide`, {
      method: 'PUT',
      token: admin.token,
      json: { accountId: guideUser.id, forceOverride: false, reason: 'Primary guide T3-16' },
    });

    const { result: conflicts } = await client.getGuideConflicts(admin.token, b2.departure.id, [guideUser.id]);
    assert.equal(Number(conflicts[String(guideUser.id)]), Number(b1.departure.id));

    const overrideReason = `Override trung lich T3-16 ${alphaToken(4)}`;
    await client.api(`/api/v1/booking/operations/departures/${b2.departure.id}/manifest/guide`, {
      method: 'PUT',
      token: admin.token,
      json: { accountId: guideUser.id, forceOverride: true, reason: overrideReason },
    });

    const cust = await getOrCreateCustomer(client, admin.token);
    await createAndPayBookingViaVnPay(client, config, cust, b2.departure.id, b2.meetingPoints[0].confirmationKey);
    const contacts = await eventually(async () => {
      const { result: c } = await client.getManifestContacts(guideSess.token, b2.departure.id);
      assert.ok(c && Object.keys(c).length >= 1);
      return c;
    }, { label: 'T3-16 manifest contacts' });
    assert.ok(contacts[String(cust.user.id)]);

    await eventually(async () => {
      const { result: audits } = await client.api(
        `/api/v1/admin/audit-logs?keyword=${encodeURIComponent(overrideReason)}`,
        { method: 'GET', token: admin.token },
      );
      assert.ok(audits.items.length >= 1);
    }, { label: 'T3-16 guide conflict override audit' });
  });
});
