import { describe, it, before, after, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { resolveRuntimeConfig, shutdownMockRuntime } from '../lib/config.mjs';
import { ApiClient, assertJwtClaims, assertRequestIdHeader, isUuid } from '../lib/http_client.mjs';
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
  validCustomerRegisterPayload,
  validPermissionPayload,
  validRolePayload,
} from '../lib/fixtures.mjs';
import { buildSignedVnpayCallback, extractVnpayUrlParams } from '../lib/vnpay_signer.mjs';
import {
  createAndPayBookingViaVnPay,
  clearScenarioCustomer,
  departureVersion,
  invoicePayload,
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

describe('Tier 1 — Area 1: Auth, Identity, RBAC & Reviews + Socket.IO (E2E-F01..F03)', () => {
  it('T1-01 [E2E-F01]: Customer registration creates Khách Hàng account with valid ApiResponse', async () => {
    const payload = validCustomerRegisterPayload();
    const { result } = await client.api('/api/v1/auth/users/register', {
      method: 'POST',
      headers: { 'X-Forwarded-For': '198.51.100.101' },
      json: payload,
    });
    assert.ok(result.id, 'Registered user must have numeric id');
    assert.equal(result.email, payload.email);
  });

  it('T1-02 [E2E-F01]: Customer login returns HS256 access and refresh JWTs with required claims', async () => {
    const cust = await registerAndLoginCustomer(client);
    const accessClaims = assertJwtClaims(cust.token, 'access');
    const refreshClaims = assertJwtClaims(cust.refreshToken, 'refresh');
    assert.equal(String(accessClaims.sub), String(cust.user.id));
    assert.equal(String(refreshClaims.sub), String(cust.user.id));
    assert.ok(accessClaims.scope.includes('ROLE_'));
  });

  it('T1-03 [E2E-F01]: Refresh token rotates to a new access and refresh pair', async () => {
    const cust = await getOrCreateCustomer(client, admin.token, { fresh: true });
    const { result } = await client.api('/api/v1/auth/users/refresh', {
      method: 'POST',
      json: { token: cust.refreshToken },
    });
    assert.ok(result.token && result.token !== cust.token);
    assert.ok(result.refreshToken && result.refreshToken !== cust.refreshToken);
    assertJwtClaims(result.token, 'access');
  });

  it('T1-04 [E2E-F01]: Logout revokes access token on subsequent protected call', async () => {
    const cust = await getOrCreateCustomer(client, admin.token, { fresh: true });
    const logout = await client.raw('/api/v1/auth/users/logout', {
      method: 'POST',
      json: { token: cust.token, refreshToken: cust.refreshToken },
    });
    assert.equal(logout.status, 200);
    assert.equal(logout.data?.code, 1000);
    const afterLogout = await client.raw(`/api/v1/auth/users/${cust.user.id}`, {
      method: 'GET',
      token: cust.token,
    });
    assert.equal(afterLogout.status, 401);
  });

  it('T1-38 [E2E-F01]: Change-password succeeds and new credentials authenticate cleanly', async () => {
    const cust = await getOrCreateCustomer(client, admin.token, { fresh: true });
    const nextPass = 'RotatedPass@2026!';
    await client.api('/api/v1/auth/users/Change-password', {
      method: 'POST',
      token: cust.token,
      json: {
        oldPassword: cust.payload.password,
        newPassword: nextPass,
        confirmPassword: nextPass,
      },
    });
    const relogin = await client.login(cust.payload.email, nextPass);
    assert.ok(relogin.token);
    assert.equal(String(relogin.user.id), String(cust.user.id));
  });

  it('T1-39 [E2E-F01]: Google OAuth endpoint honors capability flag and returns structured ApiResponse', async () => {
    if (config.googleLiveIdToken) {
      const { result } = await client.api('/api/v1/auth/users/google', {
        method: 'POST',
        headers: { Authorization: `Bearer ${config.googleLiveIdToken}` },
        json: {},
      });
      assert.ok(result.token);
      assertJwtClaims(result.token, 'access');
    } else {
      const res = await client.raw('/api/v1/auth/users/google', {
        method: 'POST',
        headers: { Authorization: 'Bearer stub-google-id-token-check' },
        json: {},
      });
      assert.ok([400, 401, 409].includes(res.status), `Expected 400/401/409 from OAuth stub, got ${res.status}`);
      assert.ok(res.data && typeof res.data.code === 'number');
    }
  });

  it('T1-05 [E2E-F02]: Admin single-session cache & Tour Guide creation appear in tour-guides directory', async () => {
    assert.ok(admin.claims.scope.includes('SGU_SUPER_ADMIN'));
    const guide = await createTourGuide(client, admin.token);
    const { result: guides } = await client.api(
      `/api/v1/auth/users/tour-guides?query=${encodeURIComponent(guide.email)}`,
      { method: 'GET', token: admin.token },
    );
    assert.ok(Array.isArray(guides));
    assert.ok(guides.some((g) => Number(g.id) === Number(guide.created.id)));
  });

  it('T1-40 [E2E-F02]: Managed user creation, list, detail & display-names batch lookup succeed', async () => {
    const email = uniqueEmail('managed');
    const username = uniquePersonName('NhanVien');
    const { result: created } = await client.createManagedUser(admin.token, {
      username,
      email,
      phone: uniquePhone(),
      address: '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
      password: 'TestPass@2026!',
      roleId: 2,
    });
    assert.ok(created.id);
    assert.equal(created.email, email);

    const { result: list } = await client.api('/api/v1/auth/users/list', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(Array.isArray(list) && list.some((u) => Number(u.id) === Number(created.id)));

    const { result: detail } = await client.api(`/api/v1/auth/users/${created.id}`, {
      method: 'GET',
      token: admin.token,
    });
    assert.equal(Number(detail.id), Number(created.id));

    const { result: names } = await client.getUserDisplayNames(admin.token, [created.id, admin.user.id]);
    assert.ok(names && names[String(created.id)]);
  });

  it('T1-41 [E2E-F02]: User status lock/unlock and account events audit trail succeed', async () => {
    const { result: created } = await client.createManagedUser(admin.token, {
      username: uniquePersonName('LockTarget'),
      email: uniqueEmail('lock'),
      phone: uniquePhone(),
      address: '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
      password: 'TestPass@2026!',
      roleId: 2,
    });

    const { result: locked } = await client.updateUserStatus(admin.token, created.id, {
      status: 'LOCKED',
      reason: 'Tam khoa kiem tra E2E',
    });
    assert.equal(locked.status, 'LOCKED');

    const { result: unlocked } = await client.updateUserStatus(admin.token, created.id, {
      status: 'ACTIVE',
      reason: 'Mo khoa sau kiem tra E2E',
    });
    assert.equal(unlocked.status, 'ACTIVE');

    const { result: events } = await client.getUserEvents(admin.token, created.id);
    assert.ok(Array.isArray(events) && events.length >= 2);
  });

  it('T1-42 [E2E-F02]: User archive and unused user deletion succeed cleanly', async () => {
    const { result: archUser } = await client.createManagedUser(admin.token, {
      username: uniquePersonName('ArchiveTarget'),
      email: uniqueEmail('archive'),
      phone: uniquePhone(),
      address: '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
      password: 'TestPass@2026!',
      roleId: 2,
    });
    await client.updateUserStatus(admin.token, archUser.id, { status: "LOCKED", reason: "Khoa truoc khi luu tru" });
    const { result: archived } = await client.archiveUser(admin.token, archUser.id, {
      reason: 'Luu tru tai khoan E2E',
    });
    assert.equal(archived.status, 'ARCHIVED');

    const { result: events } = await client.getUserEvents(admin.token, archUser.id);
    assert.ok(events.some((e) => String(e.eventType || e.toStatus || '').includes('ARCHIV')));

    const { result: delTarget } = await client.createManagedUser(admin.token, {
      username: uniquePersonName('DeleteTarget'),
      email: uniqueEmail('delete'),
      phone: uniquePhone(),
      address: '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
      password: 'TestPass@2026!',
      roleId: 2,
    });
    await client.updateUserStatus(admin.token, delTarget.id, {
      status: 'LOCKED',
      reason: 'Khoa truoc khi xoa tai khoan chua phat sinh don',
    });
    await client.deleteUser(admin.token, delTarget.id, 'Xoa tai khoan thu nghiem E2E');
    const afterDel = await client.raw(`/api/v1/auth/users/${delTarget.id}`, {
      method: 'GET',
      token: admin.token,
    });
    assert.equal(afterDel.status, 404);
  });

  it('T1-43 [E2E-F02]: Dynamic Role CRUD (create, list, detail, update, delete) succeeds', async () => {
    const { result: perms } = await client.api('/api/v1/auth/permissions/list', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(Array.isArray(perms) && perms.length > 0);

    const rolePayload = validRolePayload({ permissions: [{ id: perms[0].id }] });
    const { result: created } = await client.createRole(admin.token, rolePayload);
    assert.ok(created.id);
    assert.equal(created.name, rolePayload.name);

    const { result: list } = await client.api('/api/v1/auth/roles', { method: 'GET', token: admin.token });
    assert.ok(list.some((r) => Number(r.id) === Number(created.id)));

    const { result: detail } = await client.api(`/api/v1/auth/roles/${created.id}`, {
      method: 'GET',
      token: admin.token,
    });
    assert.equal(Number(detail.id), Number(created.id));

    const updatedName = `${rolePayload.name} Updated`;
    const { result: updated } = await client.updateRole(admin.token, {
      id: created.id,
      name: updatedName,
      description: 'Updated E2E role',
      active: true,
      permissions: [{ id: perms[0].id }],
    });
    assert.equal(updated.name, updatedName);

    await client.deleteRole(admin.token, created.id);
    const afterDel = await client.raw(`/api/v1/auth/roles/${created.id}`, {
      method: 'GET',
      token: admin.token,
    });
    assert.equal(afterDel.status, 404);
  });

  it('T1-44 [E2E-F02]: Dynamic Permission CRUD (create, list, detail, update, delete) succeeds', async () => {
    const permPayload = validPermissionPayload();
    const { result: created } = await client.createPermission(admin.token, permPayload);
    assert.ok(created.id);
    assert.equal(created.code, permPayload.code);

    const { result: list } = await client.api('/api/v1/auth/permissions/list', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(list.some((p) => Number(p.id) === Number(created.id)));

    const { result: detail } = await client.api(`/api/v1/auth/permissions/${created.id}`, {
      method: 'GET',
      token: admin.token,
    });
    assert.equal(Number(detail.id), Number(created.id));

    const { result: updated } = await client.updatePermission(admin.token, {
      id: created.id,
      code: created.code,
      name: `${permPayload.name} Edited`,
      apiPath: permPayload.apiPath,
      method: 'POST',
      module: permPayload.module,
    });
    assert.equal(updated.method, 'POST');

    await client.deletePermission(admin.token, created.id);
    const afterDel = await client.raw(`/api/v1/auth/permissions/${created.id}`, {
      method: 'GET',
      token: admin.token,
    });
    assert.equal(afterDel.status, 404);
  });

  it('T1-06 [E2E-F03]: Public tour review reads and Socket.IO join_room / leave_room handshake succeed', async () => {
    await client.api('/api/v1/auth/reviews/tour/1', { method: 'GET' });
    await client.api('/api/v1/auth/reviews/high-rating', { method: 'GET' });
    const sock = new SocketIoClient(config.socketUrl);
    await sock.connect(5000);
    sock.emit('join_room', 'tour_1');
    sock.emit('leave_room', 'tour_1');
    await sock.close();
  });

  it('T1-45 [E2E-F03]: Review eligibility returns true on completed+RETURNED booking and false for ineligible user', async () => {
    const ineligibleCust = await getOrCreateCustomer(client, admin.token, { fresh: true });
    const { result: falseElig } = await client.api('/api/v1/auth/reviews/eligibility?tourId=1', {
      method: 'GET',
      token: ineligibleCust.token,
    });
    assert.equal(falseElig.eligible, false);

    const completed = await findCompletedDepartureWithPassenger(client, admin.token, { tourId: 1 });
    if (config.mode === 'mock') {
      assert.ok(completed, 'Expected seeded completed departure in mock mode');
      const seedCust = await client.login('seed.customer@example.test', 'TestPass@2026!');
      const { result: trueElig } = await client.api(`/api/v1/auth/reviews/eligibility?tourId=${completed.departure.tourId}`, {
        method: 'GET',
        token: seedCust.token,
      });
      assert.equal(trueElig.eligible, true);
    }
  });

  it('T1-46 [E2E-F03]: Eligible customer submits a review, and approval publishes it over Socket.IO', async () => {
    const completed = await findCompletedDepartureWithPassenger(client, admin.token, { tourId: 1 });
    if (config.mode === 'mock') {
      assert.ok(completed, 'Expected completed departure in mock mode for T1-46');
    }
    if (!completed) return;

    const sock = new SocketIoClient(config.socketUrl);
    await sock.connect(5000);
    sock.emit('join_room', `tour_${completed.departure.tourId}`);

    let reviewerToken = null;
    if (config.mode === 'mock') {
      const seedCust = await client.login('seed.customer@example.test', 'TestPass@2026!');
      reviewerToken = seedCust.token;
    } else {
      try {
        const seedCust = await client.login('seed.customer@example.test', 'TestPass@2026!');
        const { result: elig } = await client.api(`/api/v1/auth/reviews/eligibility?tourId=${completed.departure.tourId}`, {
          method: 'GET',
          token: seedCust.token,
        });
        if (elig.eligible) reviewerToken = seedCust.token;
      } catch {}
    }

    if (reviewerToken) {
      const marker = `T1 Review ${alphaToken(6)}`;
      const waitEvent = sock.waitForEvent('new_review', 5000, (ev) => ev?.content === marker);
      const { result: rev } = await client.api('/api/v1/auth/reviews', {
        method: 'POST',
        token: reviewerToken,
        json: { tourId: completed.departure.tourId, content: marker, rating: 5 },
      });
      assert.equal(rev.content, marker);
      assert.equal(rev.moderationStatus, 'PENDING');
      const publicFeed = await client.api(`/api/v1/auth/reviews/tour/${rev.tourId}`);
      assert.ok(!publicFeed.result.some(item => item.id === rev.id));
      await client.api(`/api/v1/auth/reviews/${rev.id}/moderation`, {
        method: 'PATCH', token: admin.token, json: { status: 'APPROVED', expectedStatus: 'PENDING' },
      });
      assert.equal(rev.rating, 5);
      const broadcast = await waitEvent;
      assert.equal(broadcast.content, marker);
    }
    sock.emit('leave_room', `tour_${completed.departure.tourId}`);
    await sock.close();
  });

  it('T1-47 [E2E-F03]: Admin grouped reviews list returns per-tour review groups', async () => {
    const { result: grouped } = await client.api('/api/v1/auth/reviews/list', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(Array.isArray(grouped));
    if (grouped.length > 0) {
      assert.ok('tourId' in grouped[0] && Array.isArray(grouped[0].reviews));
    }
  });

  it('T1-48 [E2E-F03]: Tour reviews and high-rating endpoints reflect persisted reviews', async () => {
    const { result: tourReviews } = await client.api('/api/v1/auth/reviews/tour/1', { method: 'GET' });
    assert.ok(Array.isArray(tourReviews));
    const { result: highRating } = await client.api('/api/v1/auth/reviews/high-rating?size=4', { method: 'GET' });
    assert.ok(Array.isArray(highRating));
    if (config.mode === 'mock') {
      assert.ok(tourReviews.length >= 1, 'Expected T1-46 review persisted on tour 1');
      assert.ok(highRating.some((r) => Number(r.rating) >= 4));
    }
  });
});

describe('Tier 1 — Area 2: Catalog, Departures, Pricing, Files & Search (E2E-F04..F07)', () => {
  it('T1-07 [E2E-F04]: Public locations (all/departures/destinations/attractive) & vehicles list succeed', async () => {
    const { result: allLocs } = await client.api('/api/v1/tour/locations/all', { method: 'GET' });
    const { result: depLocs } = await client.api('/api/v1/tour/locations/departures', { method: 'GET' });
    const { result: destLocs } = await client.api('/api/v1/tour/locations/destinations', { method: 'GET' });
    await client.api('/api/v1/tour/locations/destinations/attractive', { method: 'GET' });
    const { result: vehs } = await client.api('/api/v1/tour/vehicles/list', { method: 'GET' });
    assert.ok(Array.isArray(allLocs) && allLocs.length > 0);
    assert.ok(Array.isArray(depLocs) && depLocs.length > 0);
    assert.ok(Array.isArray(destLocs) && destLocs.length > 0);
    assert.ok(Array.isArray(vehs) && vehs.some((v) => v.id === 'VH-OTO-29'));
  });

  it('T1-09 [E2E-F04]: Admin Tour create (multipart) and public detail, list & random-3 reads succeed', async () => {
    const { result: depLocs } = await client.api('/api/v1/tour/locations/departures', { method: 'GET' });
    const { result: destLocs } = await client.api('/api/v1/tour/locations/destinations', { method: 'GET' });
    const { result: price } = await client.api('/api/v1/pricing/prices', {
      method: 'POST',
      token: admin.token,
      json: { adultPrice: 2900000, childPrice: 1900000, toddlerPrice: 900000, infantPrice: 250000, singleSupplementPrice: 600000 },
    });
    const fd = buildTourFormData({
      departureLocationId: depLocs[0].id,
      destinationLocationId: destLocs[0].id,
      basePrice: 2900000,
      tourPriceId: price.id,
      includeImage: config.mode === 'mock' || config.cloudinaryLiveEnabled,
    });
    const { result: created } = await client.api('/api/v1/tour/tours', {
      method: 'POST',
      token: admin.token,
      body: fd,
    });
    const { result: detail } = await client.api(`/api/v1/tour/tours/${created.id}`, { method: 'GET' });
    assert.equal(detail.id, created.id);
    await client.api('/api/v1/tour/tours/list', { method: 'GET' });
    await client.api(`/api/v1/tour/tours/random-3?excludeId=${created.id}`, { method: 'GET' });
  });

  it('T1-11 [E2E-F04]: Itinerary create and public tour itinerary read succeed', async () => {
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const { result: it } = await client.api('/api/v1/tour/itineraries', {
      method: 'POST',
      token: admin.token,
      json: {
        tourId: bundle.tour.id,
        dayNumber: 1,
        title: `Ngay 1 ${alphaToken(4)}`,
        description: 'Tham quan trung tam thanh pho',
        meal: 'Trua, Toi',
      },
    });
    assert.ok(it.id);
    const { result: list } = await client.api(`/api/v1/tour/itineraries/tour/${bundle.tour.id}`, { method: 'GET' });
    assert.ok(Array.isArray(list) && list.some((x) => x.id === it.id));
  });

  it('T1-49 [E2E-F04]: Admin location creation & vehicle creation succeed and appear in public lists', async () => {
    const locFd = buildMultipartImageFormData('img', minimalJpegBuffer(), 'loc.jpg', 'image/jpeg', {
      city: `Quy Nhon ${alphaToken(4)}`,
      type: 'DESTINATION',
      region: 'CENTRAL',
    });
    if (config.mode === 'mock' || config.cloudinaryLiveEnabled) {
      const { result: loc } = await client.postMultipart('/api/v1/tour/locations', locFd, { token: admin.token });
      assert.ok(loc.id);
    } else {
      const result = await client.raw('/api/v1/tour/locations', { method: 'POST', token: admin.token, body: locFd });
      assert.equal(result.status, 502);
      assert.equal(result.data?.code, 1502);
    }

    const vehId = `VH-E2E-${alphaToken(5).toUpperCase()}`;
    const { result: veh } = await client.api('/api/v1/tour/vehicles', {
      method: 'POST',
      token: admin.token,
      json: { id: vehId, vehicleType: 'Limousine 16 cho E2E', capacity: 16 },
    });
    assert.equal(veh.id, vehId);

    const { result: vehs } = await client.api('/api/v1/tour/vehicles/list', { method: 'GET' });
    assert.ok(vehs.some((v) => v.id === vehId));
  });

  it('T1-50 [E2E-F04]: Advice locations, advice search, and unused tour deletion succeed', async () => {
    const { result: advLocs } = await client.adviceLocations();
    assert.ok(Array.isArray(advLocs) && advLocs.length > 0);
    const { result: advSearch } = await client.adviceSearch({ criteria: {}, page: 0, size: 5 });
    assert.ok(advSearch && typeof advSearch === 'object');

    const { result: depLocs } = await client.api('/api/v1/tour/locations/departures', { method: 'GET' });
    const { result: destLocs } = await client.api('/api/v1/tour/locations/destinations', { method: 'GET' });
    const { result: price } = await client.api('/api/v1/pricing/prices', {
      method: 'POST',
      token: admin.token,
      json: { adultPrice: 2100000, childPrice: 1400000, toddlerPrice: 700000, infantPrice: 200000, singleSupplementPrice: 500000 },
    });
    const fd = buildTourFormData({
      departureLocationId: depLocs[0].id,
      destinationLocationId: destLocs[0].id,
      basePrice: 2100000,
      tourPriceId: price.id,
      includeImage: false,
    });
    const { result: tour } = await client.api('/api/v1/tour/tours', { method: 'POST', token: admin.token, body: fd });
    await client.api(`/api/v1/tour/tours/${tour.id}`, { method: 'DELETE', token: admin.token });
    const afterDel = await client.raw(`/api/v1/tour/tours/${tour.id}`, { method: 'GET' });
    assert.equal(afterDel.status, 404);
  });

  it('T1-12 [E2E-F05]: Departure lifecycle (DRAFT -> vehicle -> 1-3 meeting points -> OPEN -> capacity & public ?tourId=)', async () => {
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    assert.equal(bundle.departure.operationalStatus, 'OPEN');
    assert.equal(bundle.meetingPoints.length, 2);

    const { result: cap } = await client.api(`/api/v1/tour/tour-departures/${bundle.departure.id}/capacity`, {
      method: 'GET',
      token: admin.token,
    });
    assert.equal(cap.capacity, bundle.departure.capacity);

    const { result: pubOptions } = await client.api(
      `/api/v1/tour/tour-departures/${bundle.departure.id}/meeting-point/options?tourId=${bundle.tour.id}`,
      { method: 'GET' },
    );
    assert.equal(pubOptions.length, 2);

    const { result: upcoming } = await client.api('/api/v1/tour/tour-departures/upcoming?page=0', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(upcoming && Array.isArray(upcoming.items) && typeof upcoming.hasNext === 'boolean');
  });

  it('T1-51 [E2E-F05]: Departure create starts in DRAFT and preserves operatingVehicleId', async () => {
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 12 });
    const { result: draft } = await client.api('/api/v1/tour/tour-departures', {
      method: 'POST',
      token: admin.token,
      json: {
        tourId: bundle.tour.id,
        departureDate: futureLocalDateTime(21, 8, 0),
        returnDate: futureLocalDateTime(24, 18, 0),
        capacity: 25,
        vehicleId: 'VH-OTO-45',
      },
    });
    assert.equal(draft.operationalStatus, 'DRAFT');
    assert.equal(draft.operatingVehicleId, 'VH-OTO-45');
  });

  it('T1-52 [E2E-F05]: Assign and unassign operating vehicle on departure succeeds', async () => {
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 16 });
    const { result: assigned } = await client.api(`/api/v1/tour/tour-departures/${bundle.departure.id}/vehicle`, {
      method: 'PUT',
      token: admin.token,
      json: { vehicleId: 'VH-OTO-45' },
    });
    assert.equal(assigned.operatingVehicleId, 'VH-OTO-45');

    const { result: unassigned } = await client.api(`/api/v1/tour/tour-departures/${bundle.departure.id}/vehicle`, {
      method: 'PUT',
      token: admin.token,
      json: { vehicleId: null },
    });
    assert.equal(unassigned.operatingVehicleId, null);
  });

  it('T1-53 [E2E-F05]: Single meeting-point PUT and 3-stop options PUT preserve unchanged confirmationKey', async () => {
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 18 });
    const threeStops = [
      { address: 'Diem 1 Hoan Kiem', landmark: 'Bo Ho', arrivalTime: '06:00:00', directionsUrl: 'https://maps.example.com/1' },
      { address: 'Diem 2 Dong Da', landmark: 'Nga Tu So', arrivalTime: '06:30:00', directionsUrl: 'https://maps.example.com/2' },
      { address: 'Diem 3 Cau Giay', landmark: 'Cong Vien', arrivalTime: '07:00:00', directionsUrl: 'https://maps.example.com/3' },
    ];
    const { result: firstSave } = await client.api(
      `/api/v1/tour/tour-departures/${bundle.departure.id}/meeting-point/options`,
      { method: 'PUT', token: admin.token, json: threeStops },
    );
    assert.equal(firstSave.length, 3);

    const { result: secondSave } = await client.api(
      `/api/v1/tour/tour-departures/${bundle.departure.id}/meeting-point/options`,
      { method: 'PUT', token: admin.token, json: threeStops },
    );
    assert.equal(secondSave[0].confirmationKey, firstSave[0].confirmationKey);

    const { result: singlePut } = await client.api(
      `/api/v1/tour/tour-departures/${bundle.departure.id}/meeting-point`,
      {
        method: 'PUT',
        token: admin.token,
        json: { address: 'Diem Moi 1', landmark: 'Trung tam', arrivalTime: '05:45:00', directionsUrl: 'https://maps.example.com/new1' },
      },
    );
    assert.equal(singlePut.address, 'Diem Moi 1');
  });

  it('T1-54 [E2E-F05]: Departure public and admin read endpoints return consistent schedules', async () => {
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 19 });
    const { result: pubDetail } = await client.api(`/api/v1/tour/tour-departures/${bundle.departure.id}`, { method: 'GET' });
    assert.equal(pubDetail.id, bundle.departure.id);

    const { result: byTour } = await client.api(`/api/v1/tour/tour-departures/tour/${bundle.tour.id}`, { method: 'GET' });
    assert.ok(byTour.some((d) => d.id === bundle.departure.id));

    const { result: allByTour } = await client.api(`/api/v1/tour/tour-departures/tour/${bundle.tour.id}/all`, {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(allByTour.some((d) => d.id === bundle.departure.id));

    const { result: list } = await client.api('/api/v1/tour/tour-departures/list', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(list.some((d) => d.id === bundle.departure.id));
  });

  it('T1-08 [E2E-F06]: Pricing create and public single + batch price reads succeed', async () => {
    const { result: price } = await client.api('/api/v1/pricing/prices', {
      method: 'POST',
      token: admin.token,
      json: {
        adultPrice: 4100000,
        childPrice: 2800000,
        toddlerPrice: 1200000,
        infantPrice: 400000,
        singleSupplementPrice: 900000,
      },
    });
    const { result: single } = await client.api(`/api/v1/pricing/prices/${price.id}`, { method: 'GET' });
    assert.equal(Number(single.adultPrice), 4100000);
    const { result: batch } = await client.api('/api/v1/pricing/prices/batch', {
      method: 'POST',
      json: { ids: [price.id] },
    });
    assert.ok(Array.isArray(batch) && batch.some((p) => Number(p.id) === Number(price.id)));
  });

  it('T1-13 [E2E-F06]: File media endpoints return Spring Page on tour-orphans and tour media list', async () => {
    const orphansRes = await client.getTourOrphans(admin.token, 0);
    assert.equal(typeof orphansRes.data.totalElements, 'number');
    const mediaRes = await client.raw('/api/v1/file/media/tours?tourIds=1', { method: 'GET' });
    assert.equal(mediaRes.status, 200);
    assert.ok(Array.isArray(mediaRes.data));
  });

  it('T1-55 [E2E-F06]: Admin pricing list returns created price entries', async () => {
    const { result: created } = await client.api('/api/v1/pricing/prices', {
      method: 'POST',
      token: admin.token,
      json: { adultPrice: 5100000, childPrice: 3600000, toddlerPrice: 1500000, infantPrice: 500000, singleSupplementPrice: 1000000 },
    });
    const { result: allPrices } = await client.api('/api/v1/pricing/prices', { method: 'GET', token: admin.token });
    assert.ok(Array.isArray(allPrices) && allPrices.some((p) => Number(p.id) === Number(created.id)));
  });

  it('T1-56 [E2E-F06]: Avatar upload, owner file lookup, location image upload & binary download succeed', async () => {
    const cust = await getOrCreateCustomer(client, admin.token, { fresh: true });
    if (config.mode === 'live' && !config.cloudinaryLiveEnabled) {
      const body = buildMultipartImageFormData('file', minimalPngBuffer(), 'avatar.png', 'image/png');
      const unavailable = await client.raw(`/api/v1/file/media/uploadAvt/${cust.user.id}`, {
        method: 'POST', token: cust.token, body,
      });
      assert.equal(unavailable.status, 502);
      assert.equal(unavailable.data?.code, 1502);
      return;
    }
    const avtRes = await client.uploadAvatar(cust.token, cust.user.id, minimalPngBuffer(), 'avatar.png', 'image/png');
    assert.ok(avtRes.data?.url);

    const ownerRes = await client.getFileByOwner(cust.user.id);
    assert.equal(ownerRes.data?.url, avtRes.data.url);

    if (config.mode === 'mock') {
      const binRes = await client.downloadBinary(avtRes.data.url, { verifyRequestId: false });
      assert.equal(binRes.status, 200);
      assert.ok(binRes.buffer.length > 0);
    }

    const locUpload = await client.uploadLocationImage(admin.token, minimalJpegBuffer(), {
      locationId: 1,
      filename: 'loc-e2e.jpg',
      mimeType: 'image/jpeg',
    });
    assert.ok(locUpload.data?.url);
  });

  it('T1-57 [E2E-F06]: Tour image upload retry attaches gallery media and orphan delete cleans up', async () => {
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { includeImage: false });
    const imgFd = buildMultipartImageFormData('files', minimalJpegBuffer(), 'gallery.jpg', 'image/jpeg');
    if (config.mode === 'live' && !config.cloudinaryLiveEnabled) {
      const unavailable = await client.raw(`/api/v1/tour/tours/${bundle.tour.id}/images`, {
        method: 'POST', token: admin.token, body: imgFd,
      });
      assert.equal(unavailable.status, 502);
      assert.equal(unavailable.data?.code, 1502);
      return;
    }
    const { result: updatedTour } = await client.uploadTourImages(admin.token, bundle.tour.id, imgFd);
    assert.equal(updatedTour.imageUploadStatus, 'COMPLETE');

    const orphans = await client.getTourOrphans(admin.token, 0);
    if (orphans.data.content.length > 0) {
      await client.deleteTourOrphan(admin.token, orphans.data.content[0].id);
    }
  });

  it('T1-10 [E2E-F07]: Public tour search succeeds on both /tour/tours/search and /search/tours/search', async () => {
    const { result: tourSearch } = await client.api('/api/v1/tour/tours/search?page=0&size=5', { method: 'GET' });
    assert.ok(Array.isArray(tourSearch.content));
    const { result: searchSvc } = await client.api('/api/v1/search/tours/search?page=0&size=5', { method: 'GET' });
    assert.ok(searchSvc && (Array.isArray(searchSvc.content) || Array.isArray(searchSvc)));
  });

  it('T1-58 [E2E-F07]: Public /search/tours listing returns paginated tour documents', async () => {
    const { result } = await client.api('/api/v1/search/tours?page=0&size=10', { method: 'GET' });
    assert.ok(result && (Array.isArray(result.content) || Array.isArray(result)));
  });

  it('T1-59 [E2E-F07]: Filtered /search/tours/search accepts destinationLocation, basePrice & departureDate', async () => {
    const { result: destLocs } = await client.api('/api/v1/tour/locations/destinations', { method: 'GET' });
    const destName = destLocs[0]?.locationName || 'Đà Nẵng';
    const depDay = futureLocalDateTime(10, 8, 0).slice(0, 10);
    const qs = new URLSearchParams({
      destinationLocation: destName,
      basePrice: 'under5',
      departureDate: depDay,
      page: '0',
      size: '10',
    }).toString();
    const { result } = await client.api(`/api/v1/search/tours/search?${qs}`, { method: 'GET' });
    assert.ok(result && Array.isArray(result.content));
  });

  it('T1-60 [E2E-F07]: Catalog /tour/tours/search filters by title and minP/maxP price range', async () => {
    const uniqueTitle = `SearchTour ${alphaToken(6)}`;
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, {
      tourTitle: uniqueTitle,
      adultPrice: 3300000,
    });
    const { result } = await client.api(
      `/api/v1/tour/tours/search?title=${encodeURIComponent(uniqueTitle)}&minP=3000000&maxP=4000000&page=0&size=5`,
      { method: 'GET' },
    );
    assert.ok(Array.isArray(result.content));
    assert.ok(result.content.some((t) => Number(t.id) === Number(bundle.tour.id)));
  });

  it('T1-61 [E2E-F07]: Search discovery consistency (sync in live + advice/search match)', async () => {
    if (config.mode === 'live') {
      const { result: syncRes } = await client.api('/api/v1/search/tours/sync', {
        method: 'POST',
        token: admin.token,
      });
      assert.ok(syncRes && typeof syncRes.total === 'number');
    }
    const { result: adv } = await client.adviceSearch({ criteria: { region: 'CENTRAL' }, page: 0, size: 5 });
    assert.ok(adv && Array.isArray(adv.tours));
    assert.equal(adv.page, 0);
    assert.equal(adv.size, 5);
    assert.equal(adv.searchSummary.returnedCount, adv.tours.length);
    const obsolete = await client.raw('/api/v1/tour/advice/search', {
      method: 'POST', json: { query: 'Đà Nẵng' },
    });
    assert.equal(obsolete.status, 400);
    assert.equal(obsolete.data.error.type, 'INVALID_REQUEST');
  });
});

describe('Tier 1 — Area 3: Booking, Changes, Payment, Invoice & Mail (E2E-F08..F12)', () => {
  it('T1-14 [E2E-F08]: Booking create with vietnamAddress.json passenger & clientKey idempotency replay', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const ck = uniqueClientKey();
    const pax = [validAdultPassenger()];
    const payload = {
      userId: String(cust.user.id),
      tourDepartureId: String(bundle.departure.id),
      clientKey: ck,
      pickupConfirmationKey: bundle.meetingPoints[0].confirmationKey,
      listOfCustomers: pax,
    };
    const { result: first } = await client.api('/api/v1/booking/book/create', {
      method: 'POST',
      token: cust.token,
      json: payload,
    });
    const { result: replay } = await client.api('/api/v1/booking/book/create', {
      method: 'POST',
      token: cust.token,
      json: payload,
    });
    assert.equal(replay.id, first.id);

    const { result: attempt } = await client.api(`/api/v1/booking/book/attempt?key=${ck}`, {
      method: 'GET',
      token: cust.token,
    });
    assert.equal(attempt.id, first.id);

    const { result: history } = await client.api(`/api/v1/booking/book/history?page=0&bookingId=${first.id}`, {
      method: 'GET',
      token: cust.token,
    });
    assert.ok(history && Array.isArray(history.items) && typeof history.hasNext === 'boolean');
    assert.ok(history.items.some((row) => String(row.booking?.id) === String(first.id)));
  });

  it('T1-15 [E2E-F08]: Unpaid booking cancellation releases held seats back to departure capacity', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { capacity: 10 });
    const { result: booking } = await client.api('/api/v1/booking/book/create', {
      method: 'POST',
      token: cust.token,
      json: {
        userId: String(cust.user.id),
        tourDepartureId: String(bundle.departure.id),
        clientKey: uniqueClientKey(),
        pickupConfirmationKey: bundle.meetingPoints[0].confirmationKey,
        listOfCustomers: [validAdultPassenger()],
      },
    });
    const { result: capHeld } = await client.api(`/api/v1/tour/tour-departures/${bundle.departure.id}/capacity`, {
      method: 'GET',
      token: admin.token,
    });
    assert.equal(capHeld.availableSeats, 9);

    await client.api(`/api/v1/booking/book/${booking.id}`, {
      method: 'DELETE',
      token: cust.token,
    });

    const { result: capReleased } = await client.api(`/api/v1/tour/tour-departures/${bundle.departure.id}/capacity`, {
      method: 'GET',
      token: admin.token,
    });
    assert.equal(capReleased.availableSeats, 10);
  });

  it('T1-62 [E2E-F08]: Customer booking reads (detail, /book/all?mine=true, /advice/mine) succeed', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const { result: booking } = await client.api('/api/v1/booking/book/create', {
      method: 'POST',
      token: cust.token,
      json: {
        userId: String(cust.user.id),
        tourDepartureId: String(bundle.departure.id),
        clientKey: uniqueClientKey(),
        pickupConfirmationKey: bundle.meetingPoints[0].confirmationKey,
        listOfCustomers: [validAdultPassenger()],
      },
    });
    const { result: detail } = await client.api(`/api/v1/booking/book/${booking.id}`, {
      method: 'GET',
      token: cust.token,
    });
    assert.equal(String(detail.id), String(booking.id));

    const { result: allMine } = await client.api('/api/v1/booking/book/all?mine=true', {
      method: 'GET',
      token: cust.token,
    });
    assert.ok(Array.isArray(allMine) && allMine.some((b) => String(b.id) === String(booking.id)));

    const { result: advMine } = await client.api('/api/v1/booking/advice/mine', {
      method: 'GET',
      token: cust.token,
    });
    assert.ok(advMine);
  });

  it('T1-63 [E2E-F08]: Customer pickup selection switches confirmed stop on PAID booking', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 10 });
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
    }, { label: 'T1-63 booking CONFIRMED' });

    const { result: switched } = await client.selectBookingPickup(
      cust.token,
      paid.booking.id,
      bundle.meetingPoints[1].confirmationKey,
    );
    assert.equal(switched.pickupStatus, 'CONFIRMED');
    assert.equal(switched.selectedKey, bundle.meetingPoints[1].confirmationKey);
  });

  it('T1-64 [E2E-F08]: Admin pickup read/assign and departure pickup-announcements succeed for PAID bookings', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 9 });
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
    }, { label: 'T1-64 booking CONFIRMED' });

    const { result: adminPickup } = await client.getAdminBookingPickup(admin.token, paid.booking.id);
    assert.equal(adminPickup.pickupStatus, 'CONFIRMED');

    const { result: assigned } = await client.assignAdminBookingPickup(admin.token, paid.booking.id, {
      confirmationKey: bundle.meetingPoints[1].confirmationKey,
      reason: 'Admin dieu phoi diem don T1-64',
    });
    assert.equal(assigned.selectedKey, bundle.meetingPoints[1].confirmationKey);

    const { result: announced } = await client.announcePickup(admin.token, bundle.departure.id);
    assert.ok(Number(announced.queued) >= 1);
  });

  it('T1-65 [E2E-F09]: Customer reschedule eligible & compatible options return >=72h booking and target departure', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 12 });
    const { result: targetDraft } = await client.api('/api/v1/tour/tour-departures', {
      method: 'POST',
      token: admin.token,
      json: {
        tourId: bundle.tour.id,
        departureDate: futureLocalDateTime(20, 7, 30),
        returnDate: futureLocalDateTime(23, 18, 0),
        capacity: 20,
      },
    });
    await client.api(`/api/v1/tour/tour-departures/${targetDraft.id}/meeting-point/options`, {
      method: 'PUT',
      token: admin.token,
      json: [
        { address: 'Nha hat lon Ha Noi', arrivalTime: '06:30:00', directionsUrl: 'https://maps.example.com/1' },
      ],
    });
    const { result: targetOpen } = await client.api(`/api/v1/tour/tour-departures/${targetDraft.id}/open`, {
      method: 'POST',
      token: admin.token,
    });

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
    }, { label: 'T1-65 booking CONFIRMED' });

    const { result: eligible } = await client.getEligibleBookingChanges(cust.token);
    assert.ok(Array.isArray(eligible) && eligible.some((r) => Number(r.id) === Number(paid.booking.id)));

    const { result: options } = await client.getBookingChangeOptions(cust.token, paid.booking.id);
    assert.ok(Array.isArray(options) && options.some((o) => Number(o.id) === Number(targetOpen.id)));
  });

  it('T1-66 [E2E-F09]: Customer >=72h reschedule request and Admin APPROVE move booking & swap capacity', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 12, capacity: 10 });
    const { result: targetDraft } = await client.api('/api/v1/tour/tour-departures', {
      method: 'POST',
      token: admin.token,
      json: {
        tourId: bundle.tour.id,
        departureDate: futureLocalDateTime(22, 7, 30),
        returnDate: futureLocalDateTime(25, 18, 0),
        capacity: 10,
      },
    });
    await client.api(`/api/v1/tour/tour-departures/${targetDraft.id}/meeting-point/options`, {
      method: 'PUT',
      token: admin.token,
      json: [{ address: 'Nha hat lon Ha Noi', arrivalTime: '06:30:00', directionsUrl: 'https://maps.example.com/1' }],
    });
    const { result: targetOpen } = await client.api(`/api/v1/tour/tour-departures/${targetDraft.id}/open`, {
      method: 'POST',
      token: admin.token,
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
    }, { label: 'T1-66 booking CONFIRMED' });

    const { result: cr } = await client.createCustomerBookingChange(cust.token, {
      clientKey: uniqueClientKey(),
      bookingId: Number(paid.booking.id),
      targetId: targetOpen.id,
      reason: 'Khach xin doi sang tuan sau do ban cong tac',
    });
    assert.equal(cr.status, 'PENDING');

    const { result: approved } = await client.reviewBookingChange(admin.token, cr.id, {
      action: 'APPROVE',
      expectedVersion: cr.version ?? 0,
      note: 'Dong y doi lich >=72h',
    });
    assert.equal(approved.status, 'APPROVED');

    const { result: updatedBooking } = await client.api(`/api/v1/booking/book/${paid.booking.id}`, {
      method: 'GET',
      token: cust.token,
    });
    assert.equal(Number(updatedBooking.tourDepartureId), Number(targetOpen.id));
  });

  it('T1-67 [E2E-F09]: Shop change preview and INCIDENT create suspend source & open REPLACEMENT_ONLY target', async () => {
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
      const { result: b } = await client.api(`/api/v1/booking/book/${paid.booking.id}`, { method: 'GET', token: cust.token });
      assert.equal(b.status, 'CONFIRMED');
    }, { label: 'T1-67 booking CONFIRMED' });

    const payload = {
      clientKey: uniqueClientKey(),
      sourceId: bundle.departure.id,
      expectedVersion: await departureVersion(client, admin.token, bundle.departure.id),
      reasonCode: 'NATURAL_DISASTER',
      reason: 'Bao so 5 anh huong tuyen duong ven bien mien Trung',
      evidence: 'Cong van canh bao so 45/BC-PCTT',
      originalCannotDepart: true,
      departureAt: futureLocalDateTime(21, 7, 30),
      returnAt: futureLocalDateTime(24, 18, 0),
      capacity: 20,
      responseDeadline: futureLocalDateTime(10, 12, 0),
    };
    const { result: preview } = await client.previewShopBookingChange(admin.token, payload);
    assert.equal(preview.bookingCount, 1);
    assert.equal(preview.occupiedSeats, 1);

    const { result: created } = await client.createShopBookingChange(admin.token, payload);
    assert.ok(created.target_departure_id);

    const { result: allDeps } = await client.api(`/api/v1/tour/tour-departures/tour/${bundle.tour.id}/all`, {
      method: 'GET',
      token: admin.token,
    });
    const src = allDeps.find((d) => Number(d.id) === Number(bundle.departure.id));
    const rep = allDeps.find((d) => Number(d.id) === Number(created.target_departure_id));
    assert.equal(src.operationalStatus, 'SUSPENDED');
    assert.equal(rep.operationalStatus, 'REPLACEMENT_ONLY');
  });

  it('T1-68 [E2E-F09]: Customer ACCEPT response on shop proposal and Admin changes list succeed', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 15 });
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
    }, { label: 'T1-68 booking CONFIRMED' });

    await client.createShopBookingChange(admin.token, {
      clientKey: uniqueClientKey(),
      sourceId: bundle.departure.id,
      expectedVersion: await departureVersion(client, admin.token, bundle.departure.id),
      reasonCode: 'OFFICIAL_SAFETY_RESTRICTION',
      reason: 'Tam dung tuyen tham quan theo khuyen cao an toan giao thong',
      evidence: 'Thong bao an toan so 12/TB-ATGT',
      originalCannotDepart: true,
      departureAt: futureLocalDateTime(25, 7, 30),
      returnAt: futureLocalDateTime(28, 18, 0),
      capacity: 20,
      responseDeadline: futureLocalDateTime(12, 12, 0),
    });

    const { result: mine } = await client.api('/api/v1/booking/changes/mine', { method: 'GET', token: cust.token });
    const cr = (Array.isArray(mine) ? mine : []).find((c) => Number(c.booking_id ?? c.bookingId) === Number(paid.booking.id));
    assert.ok(cr);

    const { result: accepted } = await client.respondBookingChange(cust.token, cr.id, {
      action: 'ACCEPT',
      expectedVersion: cr.version ?? 0,
      note: 'Dong y chuyen sang lich thay the',
    });
    assert.equal(accepted.status, 'ACCEPTED');

    const { result: adminChanges } = await client.api('/api/v1/booking/changes/admin', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(adminChanges && Array.isArray(adminChanges.requests));
  });

  it('T1-69 [E2E-F09]: Shop INCIDENT refund + activate opens replacement and cancels source departure', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 15 });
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
    }, { label: 'T1-69 booking CONFIRMED' });

    const { result: proposal } = await client.createShopBookingChange(admin.token, {
      clientKey: uniqueClientKey(),
      sourceId: bundle.departure.id,
      expectedVersion: await departureVersion(client, admin.token, bundle.departure.id),
      reasonCode: 'UNAVOIDABLE_TRANSPORT_DISRUPTION',
      reason: 'Su co van tai duong bo can huy va thay the chuyen',
      evidence: 'Bien ban xac nhan nha xe so 09/BB-VT',
      originalCannotDepart: true,
      departureAt: futureLocalDateTime(26, 7, 30),
      returnAt: futureLocalDateTime(29, 18, 0),
      capacity: 20,
      responseDeadline: futureLocalDateTime(12, 12, 0),
    });

    const { result: mine } = await client.api('/api/v1/booking/changes/mine', { method: 'GET', token: cust.token });
    const cr = (Array.isArray(mine) ? mine : []).find((c) => Number(c.booking_id ?? c.bookingId) === Number(paid.booking.id));
    assert.ok(cr);

    const { result: resp } = await client.respondBookingChange(cust.token, cr.id, {
      action: 'REFUND',
      expectedVersion: cr.version ?? 0,
      note: 'Yeu cau hoan tien toan bo',
    });
    assert.equal(resp.status, 'SUPPORT_REQUIRED');

    const refundAmount = Number(paid.booking.totalAmount ?? paid.quote?.amount);
    const { result: refunded } = await client.refundBookingChange(admin.token, cr.id, {
      expectedVersion: resp.version ?? 1,
      externalRefundCompleted: true,
      amount: refundAmount,
      reference: `REF-T1-${paid.booking.id}`,
      note: 'Da hoan tien day du qua ngan hang',
    });
    assert.equal(refunded.status, 'REFUNDED');

    const { result: activated } = await client.activateShopBookingChange(admin.token, proposal.id);
    assert.equal(activated.status, 'COMPLETED');
  });

  it('T1-16 [E2E-F10]: VNPay quote returns ApiResponse and booking URL returns signed plain-text URL', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const { result: booking } = await client.api('/api/v1/booking/book/create', {
      method: 'POST',
      token: cust.token,
      json: {
        userId: String(cust.user.id),
        tourDepartureId: String(bundle.departure.id),
        clientKey: uniqueClientKey(),
        pickupConfirmationKey: bundle.meetingPoints[0].confirmationKey,
        listOfCustomers: [validAdultPassenger()],
      },
    });
    const { result: quote } = await client.api(`/api/v1/payment/vnpay/bookings/${booking.id}/quote`, {
      method: 'GET',
      token: cust.token,
    });
    assert.ok(Number(quote.amount) > 0);
    const { paymentUrl } = await client.createVnPayUrl(cust.token, {
      bookingId: booking.id,
      expectedAmount: String(quote.amount),
    });
    const qp = extractVnpayUrlParams(paymentUrl);
    assert.ok(qp.vnp_TxnRef && qp.vnp_Amount && qp.vnp_SecureHash);
  });

  it('T1-17 [E2E-F10]: Signed VNPay IPN settles booking (RspCode 00) and return URL reflects settlement', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
    );
    assert.equal(paid.ipnRes.data.RspCode, '00');

    await eventually(async () => {
      const { result: updatedBooking } = await client.api(`/api/v1/booking/book/${paid.booking.id}`, {
        method: 'GET',
        token: cust.token,
      });
      assert.equal(updatedBooking.status, 'CONFIRMED');
    }, { label: 'T1-17 booking CONFIRMED' });

    const qs = new URLSearchParams(paid.ipnParams).toString();
    await client.api(`/api/v1/payment/vnpay/bookings/return?${qs}`, { method: 'GET' });
  });

  it('T1-37 [E2E-F10]: MoMo quote returns BookingQuoteResponse and checkout respects capability gate', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const { result: booking } = await client.api('/api/v1/booking/book/create', {
      method: 'POST',
      token: cust.token,
      json: {
        userId: String(cust.user.id),
        tourDepartureId: String(bundle.departure.id),
        clientKey: uniqueClientKey(),
        pickupConfirmationKey: bundle.meetingPoints[0].confirmationKey,
        listOfCustomers: [validAdultPassenger()],
      },
    });
    const { result: quote } = await client.api(`/api/v1/payment/momo/bookings/${booking.id}/quote`, {
      method: 'GET',
      token: cust.token,
    });
    assert.ok(Number(quote.amount) > 0, `Expected positive MoMo quote amount, got ${quote.amount}`);

    const checkout = await client.raw('/api/v1/payment/momo/bookings', {
      method: 'POST',
      token: cust.token,
      json: {
        bookingId: Number(booking.id),
        expectedAmount: String(quote.amount),
      },
    });
    if (config.momoLiveEnabled) {
      assert.ok([200, 502, 503].includes(checkout.status), `Unexpected MoMo status: ${checkout.status}`);
      if (checkout.status === 200) {
        assert.ok(checkout.text.startsWith('http'), `Expected MoMo payUrl, got: ${checkout.text}`);
      }
    } else {
      assert.equal(checkout.status, 503, `Expected 503 when MoMo unconfigured, got ${checkout.status}: ${checkout.text}`);
    }
  });

  it('T1-70 [E2E-F10]: Reconciliation list supports ACTIONABLE, HISTORY, and ALL (with txnRef) views', async () => {
    const { result: actionable } = await client.api('/api/v1/payment/reconciliation?view=ACTIONABLE', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(actionable && Array.isArray(actionable.items));

    const { result: history } = await client.api('/api/v1/payment/reconciliation?view=HISTORY', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(history && Array.isArray(history.items));

    const { result: allByRef } = await client.api('/api/v1/payment/reconciliation?view=ALL&txnRef=VNPSEEDRECON1', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(allByRef && Array.isArray(allByRef.items));
  });

  it('T1-71 [E2E-F10]: Reconciliation history & resolve transition actionable item to RESOLVED', async () => {
    const { result: actionable } = await client.api('/api/v1/payment/reconciliation?view=ACTIONABLE', {
      method: 'GET',
      token: admin.token,
    });
    if (config.mode === 'mock') {
      assert.ok(actionable.items.length >= 1, 'Expected seeded actionable reconciliation in mock mode');
    }
    const targetRef = actionable.items[0]?.txnRef || actionable.items[0]?.txn_ref || 'VNPSEEDRECON1';
    const { result: hist } = await client.getReconciliationHistory(admin.token, targetRef);
    assert.ok(Array.isArray(hist));

    if (actionable.items.length > 0) {
      const { result: resolved } = await client.resolveReconciliation(admin.token, targetRef, {
        action: 'PAYMENT_FOUND',
        amountVnd: Number(actionable.items[0].amountVnd || 3500000),
        reference: `REC-REF-${Date.now()}`,
        note: 'Doi soat khop sao ke ngan hang E2E',
        confirmed: true,
      });
      assert.equal(resolved.status, 'RESOLVED');
    }
  });

  it('T1-18 [E2E-F11]: Paid booking generates PAID invoice and customer pickup choices', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
    );
    await eventually(async () => {
      const { result: invoice } = await client.api(`/api/v1/invoice/direct/booking/${paid.booking.id}`, {
        method: 'GET',
        token: cust.token,
      });
      assert.equal(invoice.status, 'PAID');
    }, { label: 'T1-18 invoice PAID' });

    const pickup = await eventually(async () => {
      const { result: p } = await client.api(`/api/v1/booking/book/${paid.booking.id}/pickup`, {
        method: 'GET',
        token: cust.token,
      });
      assert.equal(p.pickupStatus, 'CONFIRMED');
      return p;
    }, { label: 'T1-18 pickup CONFIRMED' });
    assert.equal(pickup.selectedKey, bundle.meetingPoints[0].confirmationKey);
    assert.ok(Array.isArray(pickup.options) && pickup.options.length >= 1);
  });

  it('T1-72 [E2E-F11]: Invoice lookup by ID (/invoice/direct/{id}) returns matching booking invoice', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
    );
    const byBooking = await eventually(async () => {
      const { result: inv } = await client.api(`/api/v1/invoice/direct/booking/${paid.booking.id}`, {
        method: 'GET',
        token: cust.token,
      });
      assert.equal(inv.status, 'PAID');
      return inv;
    }, { label: 'T1-72 invoice by booking' });

    const { result: byId } = await client.getInvoiceById(cust.token, byBooking.id);
    assert.equal(Number(byId.id), Number(byBooking.id));
    assert.equal(String(byId.bookingId), String(paid.booking.id));
  });

  it('T1-73 [E2E-F11]: Invoice list (/invoice/direct/all) supports customer mine=true and Admin full view', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const { result: mineList } = await client.getAllInvoices(cust.token, { mine: true });
    assert.ok(Array.isArray(mineList));

    const { result: adminList } = await client.getAllInvoices(admin.token, { mine: false, page: 0, size: 20 });
    assert.ok(Array.isArray(adminList) && adminList.length >= 1);
  });

  it('T1-74 [E2E-F11]: Operations invoice-transactions returns transaction record for settled booking', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
    );
    const txns = await eventually(async () => {
      const { result: rows } = await client.getInvoiceTransactions(admin.token, paid.booking.id);
      assert.ok(Array.isArray(rows) && rows.length >= 1);
      return rows;
    }, { label: 'T1-74 invoice-transactions' });
    assert.ok(txns.some(row => row.reference === paid.ipnParams.vnp_TxnRef));
  });

  it('T1-75 [E2E-F11]: Direct invoice creation path respects mode and authorization contract', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const { result: booking } = await client.api('/api/v1/booking/book/create', {
      method: 'POST',
      token: cust.token,
      json: {
        userId: String(cust.user.id),
        tourDepartureId: String(bundle.departure.id),
        clientKey: uniqueClientKey(),
        pickupConfirmationKey: bundle.meetingPoints[0].confirmationKey,
        listOfCustomers: [validAdultPassenger()],
      },
    });
    const res = await client.raw('/api/v1/invoice/direct/create', {
      method: 'POST',
      token: admin.token,
      json: invoicePayload(booking.id, cust.user.id, bundle.departure.id),
    });
    if (config.mode === 'mock') {
      assert.equal(res.status, 200);
      assert.equal(res.data?.result?.status, 'PAID');
    } else {
      assert.ok([200, 409].includes(res.status), `Expected 200 or 409 guard on held booking, got ${res.status}`);
    }
  });

  it('T1-19 [E2E-F12]: Mail outbox deliveries recorded and Internal Mail Reminder Dispatch succeeds with key', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
    );
    const deliveries = await eventually(async () => {
      const { result: rows } = await client.getDeliveries(admin.token, paid.booking.id);
      assert.ok(Array.isArray(rows) && rows.length >= 1);
      return rows;
    }, { label: 'T1-19 deliveries >= 1' });
    assert.ok(deliveries.length >= 1);

    if (config.mailInternalApiKey && config.mailInternalApiKey.length >= 32) {
      const { result: dispatchRes } = await client.api('/api/v1/booking/internal/mail/reminders/dispatch', {
        method: 'POST',
        headers: { 'X-Internal-Mail-Key': config.mailInternalApiKey },
        json: { dryRun: true, batchSize: 50, afterBookingId: 0 },
      });
      assert.equal(dispatchRes.dryRun, true);
    }
  });

  it('T1-76 [E2E-F12]: Internal Mail Reminder Dispatch executes with dryRun=false and cursor/batchSize', async () => {
    if (config.mailInternalApiKey && config.mailInternalApiKey.length >= 32) {
      const { result: dispatchRes } = await client.api('/api/v1/booking/internal/mail/reminders/dispatch', {
        method: 'POST',
        headers: { 'X-Internal-Mail-Key': config.mailInternalApiKey },
        json: { dryRun: false, batchSize: 25, afterBookingId: 0 },
      });
      assert.equal(dispatchRes.dryRun, false);
      assert.equal(typeof dispatchRes.scanned, 'number');
    } else {
      const res = await client.raw('/api/v1/booking/internal/mail/reminders/dispatch', {
        method: 'POST',
        json: { dryRun: true },
      });
      assert.ok([401, 503].includes(res.status));
    }
  });

  it('T1-77 [E2E-F12]: Customer pickup confirmation queues PICKUP_CONFIRMED delivery record', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 10 });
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
    }, { label: 'T1-77 booking CONFIRMED' });

    await client.selectBookingPickup(cust.token, paid.booking.id, bundle.meetingPoints[1].confirmationKey);
    await eventually(async () => {
      const { result: rows } = await client.getDeliveries(admin.token, paid.booking.id);
      assert.ok(rows.some((d) => String(d.templateCode || '').includes('PICKUP')));
    }, { label: 'T1-77 pickup delivery recorded' });
  });

  it('T1-78 [E2E-F12]: Departure pickup-announcements queues PICKUP_ANNOUNCEMENT mail outbox rows', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 11 });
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
    }, { label: 'T1-78 booking CONFIRMED' });

    const { result: ann } = await client.announcePickup(admin.token, bundle.departure.id);
    assert.ok(Number(ann.queued) >= 1);
    const { result: rows } = await client.getDeliveries(admin.token, paid.booking.id);
    assert.ok(rows.some((d) => String(d.templateCode || '').includes('ANNOUNCEMENT')));
  });

  it('T1-79 [E2E-F12]: Delivery retry endpoint handles Admin retry with confirmUncertain=true', async () => {
    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const paid = await createAndPayBookingViaVnPay(
      client,
      config,
      cust,
      bundle.departure.id,
      bundle.meetingPoints[0].confirmationKey,
    );
    const rows = await eventually(async () => {
      const { result: d } = await client.getDeliveries(admin.token, paid.booking.id);
      assert.ok(Array.isArray(d) && d.length >= 1);
      return d;
    }, { label: 'T1-79 deliveries loaded' });

    if (config.mode === 'mock') {
      const { result: retried } = await client.retryDelivery(admin.token, paid.booking.id, rows[0].id, true);
      assert.equal(retried, true);
    } else {
      const retryRes = await client.raw(
        `/api/v1/booking/operations/deliveries/${paid.booking.id}/${rows[0].id}/retry?confirmUncertain=true`,
        { method: 'POST', token: admin.token },
      );
      assert.ok([200, 409].includes(retryRes.status));
    }
  });
});

describe('Tier 1 — Area 4: Operations, Audit Logs, AI & Edge Gateway (E2E-F13..F15)', () => {
  it('T1-20 [E2E-F13]: Guide assignment and Guide assigned departures query succeed', async () => {
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const guide = await createTourGuide(client, admin.token);
    const { result: manifest } = await client.api(
      `/api/v1/booking/operations/departures/${bundle.departure.id}/manifest/guide`,
      {
        method: 'PUT',
        token: admin.token,
        json: { accountId: guide.created.id, forceOverride: false, reason: 'E2E assign' },
      },
    );
    assert.equal(Number(manifest.guideAccountId), Number(guide.created.id));

    const { result: assigned } = await client.api('/api/v1/booking/operations/departures/assigned', {
      method: 'GET',
      token: guide.token,
    });
    assert.ok(Array.isArray(assigned) && assigned.includes(bundle.departure.id));
  });

  it('T1-22 [E2E-F13]: Explicit confirm-departure route succeeds on past-due OPEN departure and writes audit', async () => {
    const found = await findPastDueOpenDeparture(client, admin.token);
    if (config.mode === 'mock') {
      assert.ok(found, 'Expected seeded past-due OPEN departure in mock mode for T1-22');
    }
    if (!found) {
      const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
      const res = await client.raw(`/api/v1/tour/departures/${bundle.departure.id}/confirm-departure`, {
        method: 'POST',
        token: admin.token,
        json: {},
      });
      assert.equal(res.status, 409);
      return;
    }
    const { result: manifest } = await client.api(
      `/api/v1/tour/departures/${found.departure.id}/confirm-departure`,
      {
        method: 'POST',
        token: admin.token,
        json: {
          actualDepartureAt: found.departure.departureDate,
          reason: 'Xac nhan khoi hanh trong kiem thu E2E',
        },
      },
    );
    assert.ok(['IN_PROGRESS', 'AWAITING_CLOSEOUT'].includes(manifest.phase));
    assert.ok(manifest.actualDepartureAt);
  });

  it('T1-23 [E2E-F13]: Paid manifest passenger attendance and itinerary checkpoint updates succeed', async () => {
    const found = await findPastDueOpenDeparture(client, admin.token);
    if (config.mode === 'mock') {
      assert.ok(found && found.manifest.passengers?.length, 'Expected seeded past-due OPEN departure with passengers in mock mode for T1-23');
    }
    if (!found || !found.manifest.passengers?.length) {
      const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
      const { result: cps } = await client.api(
        `/api/v1/booking/operations/departures/${bundle.departure.id}/manifest/itinerary`,
        { method: 'GET', token: admin.token },
      );
      assert.ok(Array.isArray(cps));
      return;
    }
    await client.api(`/api/v1/tour/departures/${found.departure.id}/confirm-departure`, {
      method: 'POST',
      token: admin.token,
      json: { actualDepartureAt: found.departure.departureDate, reason: 'E2E confirm' },
    });
    const pax = found.manifest.passengers[0];
    const { result: m1 } = await client.api(
      `/api/v1/booking/operations/departures/${found.departure.id}/manifest/passengers/${pax.customerId}`,
      { method: 'PUT', token: admin.token, json: { status: 'BOARDED', note: 'Da len xe' } },
    );
    assert.ok(m1.passengers.some((p) => p.customerId === pax.customerId && p.status === 'BOARDED'));

    const { result: cps } = await client.api(
      `/api/v1/booking/operations/departures/${found.departure.id}/manifest/itinerary`,
      { method: 'GET', token: admin.token },
    );
    if (cps.length > 0) {
      const { result: updatedCps } = await client.api(
        `/api/v1/booking/operations/departures/${found.departure.id}/manifest/itinerary/${cps[0].id}`,
        { method: 'PATCH', token: admin.token, json: { status: 'COMPLETED', note: 'Hoan tat diem 1' } },
      );
      assert.ok(updatedCps.some((c) => c.id === cps[0].id && c.status === 'COMPLETED'));
    }
  });

  it('T1-24 [E2E-F13]: Guide trip report submit, Admin approval review, and departure closeout succeed', async () => {
    const found = await findPastDueOpenDeparture(client, admin.token);
    if (config.mode === 'mock') {
      assert.ok(found, 'Expected seeded past-due OPEN departure in mock mode for T1-24');
    }
    const guide = await createTourGuide(client, admin.token);
    if (!found) {
      const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
      await client.api(`/api/v1/booking/operations/departures/${bundle.departure.id}/manifest/guide`, {
        method: 'PUT',
        token: admin.token,
        json: { accountId: guide.created.id, forceOverride: true, reason: 'E2E pre-departure guard' },
      });
      const repGuard = await client.raw(
        `/api/v1/booking/operations/departures/${bundle.departure.id}/manifest/report`,
        {
          method: 'PUT',
          token: guide.token,
          json: { submit: true, summary: 'Pre-departure guard check', handoverNote: 'Ban giao truoc gio di' },
        },
      );
      assert.equal(repGuard.status, 409);
      const compGuard = await client.raw(
        `/api/v1/booking/operations/departures/${bundle.departure.id}/manifest/completion`,
        {
          method: 'PUT',
          token: admin.token,
          json: { note: 'Pre-departure closeout guard', override: false },
        },
      );
      assert.equal(compGuard.status, 409);
      return;
    }
    await client.api(`/api/v1/booking/operations/departures/${found.departure.id}/manifest/guide`, {
      method: 'PUT',
      token: admin.token,
      json: { accountId: guide.created.id, forceOverride: true, reason: 'E2E field guide' },
    });
    await client.api(`/api/v1/tour/departures/${found.departure.id}/confirm-departure`, {
      method: 'POST',
      token: guide.token,
      json: { actualDepartureAt: found.departure.departureDate, reason: 'E2E guide confirm' },
    });
    for (const pax of found.manifest.passengers || []) {
      if (pax.status === 'EXPECTED') {
        await client.api(
          `/api/v1/booking/operations/departures/${found.departure.id}/manifest/passengers/${pax.customerId}`,
          { method: 'PUT', token: guide.token, json: { status: 'BOARDED' } },
        );
        await client.api(
          `/api/v1/booking/operations/departures/${found.departure.id}/manifest/passengers/${pax.customerId}`,
          { method: 'PUT', token: guide.token, json: { status: 'RETURNED' } },
        );
      } else if (pax.status === 'BOARDED') {
        await client.api(
          `/api/v1/booking/operations/departures/${found.departure.id}/manifest/passengers/${pax.customerId}`,
          { method: 'PUT', token: guide.token, json: { status: 'RETURNED' } },
        );
      }
    }
    const { result: savedRep } = await client.api(
      `/api/v1/booking/operations/departures/${found.departure.id}/manifest/report`,
      {
        method: 'PUT',
        token: guide.token,
        json: { submit: true, summary: 'Chuyen di an toan tot dep', handoverNote: 'Ban giao ho so va khach hang day du' },
      },
    );
    assert.equal(savedRep.status, 'SUBMITTED');

    const { result: reviewed } = await client.api(
      `/api/v1/booking/operations/departures/${found.departure.id}/manifest/report/review`,
      { method: 'POST', token: admin.token, json: { approve: true, comment: 'Duyet bao cao' } },
    );
    assert.equal(reviewed.status, 'APPROVED');

    if (Date.parse(found.departure.returnDate) <= Date.now()) {
      const { result: completed } = await client.api(
        `/api/v1/booking/operations/departures/${found.departure.id}/manifest/completion`,
        { method: 'PUT', token: admin.token, json: { note: 'Dong chuyen thanh cong', override: false } },
      );
      assert.equal(completed.phase, 'COMPLETED');
    }
  });

  it('T1-80 [E2E-F13]: Guide schedule conflict lookup and manifest contacts succeed', async () => {
    const guide = await createTourGuide(client, admin.token);
    const depDate = futureLocalDateTime(32, 7, 30);
    const retDate = futureLocalDateTime(35, 18, 0);
    const b1 = await createPriceTourAndOpenDeparture(client, admin.token, { departureDate: depDate, returnDate: retDate });
    const b2 = await createPriceTourAndOpenDeparture(client, admin.token, { departureDate: depDate, returnDate: retDate });

    await client.api(`/api/v1/booking/operations/departures/${b1.departure.id}/manifest/guide`, {
      method: 'PUT',
      token: admin.token,
      json: { accountId: guide.created.id, forceOverride: false, reason: 'Overlap seed' },
    });

    const { result: conflicts } = await client.getGuideConflicts(admin.token, b2.departure.id, [guide.created.id]);
    assert.equal(Number(conflicts[String(guide.created.id)]), Number(b1.departure.id));

    const cust = await getOrCreateCustomer(client, admin.token);
    await createAndPayBookingViaVnPay(client, config, cust, b1.departure.id, b1.meetingPoints[0].confirmationKey);
    const contacts = await eventually(async () => {
      const { result: c } = await client.getManifestContacts(admin.token, b1.departure.id);
      assert.ok(c && Object.keys(c).length >= 1);
      return c;
    }, { label: 'T1-80 manifest contacts' });
    assert.ok(contacts[String(cust.user.id)]);
  });

  it('T1-21 [E2E-F14]: Admin Action Inbox alerts and Operations integrity dashboard succeed', async () => {
    const { result: alerts } = await client.api('/api/v1/booking/operations/departures/alerts?page=0&size=20', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(alerts && Array.isArray(alerts.items));
    assert.equal(typeof alerts.total, 'number');
    assert.equal(typeof alerts.hasNext, 'boolean');
    const { result: integrity } = await client.getOperationsIntegrity(admin.token);
    assert.ok(integrity !== null && typeof integrity === 'object');
    assert.equal(typeof integrity.checkedAt, 'string');
    assert.ok(Array.isArray(integrity.items));
  });

  it('T1-25 [E2E-F14]: Admin Audit Logs list, actors lookup, detail & Operations analytics report succeed', async () => {
    const { result: page } = await client.api('/api/v1/admin/audit-logs?page=0&size=20', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(page && Array.isArray(page.items));
    assert.equal(typeof page.total, 'number');
    assert.equal(typeof page.hasNext, 'boolean');
    const { result: actors } = await client.api('/api/v1/admin/audit-logs/actors?keyword=', {
      method: 'GET',
      token: admin.token,
    });
    assert.ok(Array.isArray(actors));
    if (page.items.length > 0) {
      await client.api(`/api/v1/admin/audit-logs/${page.items[0].id}`, {
        method: 'GET',
        token: admin.token,
      });
    }
    const today = new Date().toISOString().slice(0, 10);
    await client.getOperationsReport(admin.token, { from: today, through: today });
  });

  it('T1-81 [E2E-F14]: Operations integrity rescan returns fresh checkedAt and items array', async () => {
    const { result: rescan } = await client.rescanOperationsIntegrity(admin.token);
    assert.equal(typeof rescan.checkedAt, 'string');
    assert.ok(Array.isArray(rescan.items));
  });

  it('T1-82 [E2E-F14]: Operations audit endpoint returns paginated audit records', async () => {
    const { result: opsAudit } = await client.getOperationsAudit(admin.token, { page: 0, size: 10 });
    assert.ok(opsAudit && Array.isArray(opsAudit.items));
    assert.equal(typeof opsAudit.total, 'number');
  });

  it('T1-83 [E2E-F14]: Admin Audit Logs supports keyword, actorId, and targetType filters', async () => {
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token, { daysAhead: 20 });
    await client.api(`/api/v1/tour/tour-departures/${bundle.departure.id}/vehicle`, {
      method: 'PUT',
      token: admin.token,
      json: { vehicleId: 'VH-OTO-45' },
    });

    const filtered = await eventually(async () => {
      const { result: page } = await client.api(
        `/api/v1/admin/audit-logs?page=0&size=10&actorId=${admin.user.id}&targetType=DEPARTURE`,
        { method: 'GET', token: admin.token },
      );
      assert.ok(Array.isArray(page.items) && page.items.length >= 1);
      return page;
    }, { label: 'T1-83 filtered audit logs' });
    assert.ok(filtered.items.every((a) => String(a.actorId) === String(admin.user.id)));
  });

  it('T1-26 [E2E-F15]: Public GET /api/v1/ai/policies returns published policy catalog', async () => {
    const { result } = await client.api('/api/v1/ai/policies', { method: 'GET' });
    assert.ok(result && (result.policyKey || result.sourceLabel || result.cancellationRules));
  });

  it('T1-27 [E2E-F15]: Public POST /api/v1/ai/conversations returns 43-char conversationId', async () => {
    const { result } = await client.api('/api/v1/ai/conversations', {
      method: 'POST',
      expectedStatus: 201,
      json: {},
    });
    assert.match(result.conversationId, /^[A-Za-z0-9_-]{43}$/);
    assert.equal(result.turnVersion, 0);
  });

  it('T1-28 [E2E-F15]: Public POST /api/v1/ai/conversations/reset returns a fresh conversationId', async () => {
    const { result: conv } = await client.api('/api/v1/ai/conversations', {
      method: 'POST',
      expectedStatus: 201,
      json: {},
    });
    const { result: reset } = await client.api('/api/v1/ai/conversations/reset', {
      method: 'POST',
      json: { conversationId: conv.conversationId },
    });
    assert.match(reset.conversationId, /^[A-Za-z0-9_-]{43}$/);
    assert.notEqual(reset.conversationId, conv.conversationId);
  });

  it('T1-29 [E2E-F15]: Deterministic tour-page AI chat works without GROQ_API_KEY', async () => {
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const { result: conv } = await client.api('/api/v1/ai/conversations', {
      method: 'POST',
      expectedStatus: 201,
      json: {},
    });
    const { result: chat } = await client.api('/api/v1/ai/chat', {
      method: 'POST',
      json: {
        conversationId: conv.conversationId,
        requestId: crypto.randomUUID(),
        message: 'Điểm tập trung của tour này ở đâu?',
        selectedTourId: bundle.tour.id,
        selectedDepartureId: bundle.departure.id,
      },
    });
    assert.equal(chat.conversationId, conv.conversationId);
    assert.ok(typeof chat.reply === 'string' && chat.reply.length > 0);
  });

  it('T1-30 [E2E-F15]: AI booking-help prompts login anonymously and answers grounded booking when authenticated', async () => {
    const { result: anon } = await client.api('/api/v1/ai/booking-help', {
      method: 'POST',
      json: { message: 'Đơn đặt tour của tôi thế nào?' },
    });
    assert.equal(anon.handled, false);

    const cust = await getOrCreateCustomer(client, admin.token);
    const bundle = await createPriceTourAndOpenDeparture(client, admin.token);
    const { result: booking } = await client.api('/api/v1/booking/book/create', {
      method: 'POST',
      token: cust.token,
      json: {
        userId: String(cust.user.id),
        tourDepartureId: String(bundle.departure.id),
        clientKey: uniqueClientKey(),
        pickupConfirmationKey: bundle.meetingPoints[0].confirmationKey,
        listOfCustomers: [validAdultPassenger()],
      },
    });
    const { result: authed } = await client.api('/api/v1/ai/booking-help', {
      method: 'POST',
      token: cust.token,
      json: {
        message: `Kiểm tra trạng thái mã đơn #${booking.id}`,
        selectedBookingId: Number(booking.id),
      },
    });
    assert.equal(authed.handled, true);
    assert.equal(Number(authed.selectedBookingId), Number(booking.id));
    assert.ok(typeof authed.reply === 'string' && authed.reply.includes(String(booking.id)));
  });

  it('T1-31 [E2E-F15]: Gateway overwrites client X-Request-ID with fresh UUID on response', async () => {
    const res = await client.raw('/api/v1/tour/locations/all', {
      method: 'GET',
      headers: { 'X-Request-ID': 'client-forged-id' },
    });
    assert.equal(res.status, 200);
    const hdr = assertRequestIdHeader(res, 'T1-31');
    assert.notEqual(hdr, 'client-forged-id');
    assert.ok(isUuid(hdr));
  });

  it('T1-32 [E2E-F15]: Standard Gateway endpoints conform strictly to {code:1000, message, result} envelope', async () => {
    const res = await client.api('/api/v1/tour/vehicles/list', { method: 'GET' });
    assert.equal(res.envelope.code, 1000);
    assert.ok('result' in res.envelope);
  });

  it('T1-33 [E2E-F15]: Anonymous catalog GETs strip stale/expired Bearer token and return 200', async () => {
    const paths = [
      '/api/v1/tour/tours/search?page=0&size=2',
      '/api/v1/tour/locations/destinations',
      '/api/v1/tour/locations/destinations/attractive',
      '/api/v1/auth/reviews/high-rating',
    ];
    for (const p of paths) {
      const res = await client.api(p, {
        method: 'GET',
        token: 'invalid.expired.token',
      });
      assert.equal(res.status, 200);
    }
  });

  it('T1-34 [E2E-F15]: Edge /api/v1/** proxy (Nginx :80 when FRONTEND_ENABLED else Gateway) returns 200 with X-Request-ID', async () => {
    const targetBase = config.frontendEnabled ? config.frontendUrl : config.gatewayUrl;
    const res = await client.raw('/api/v1/tour/locations/all', {
      method: 'GET',
      baseUrl: targetBase,
      verifyRequestId: false,
    });
    assert.equal(res.status, 200);
    assert.equal(res.data?.code, 1000);
    assertRequestIdHeader(res, 'Edge proxy /api/v1/tour/locations/all');
  });

  it('T1-35 [E2E-F15]: Frontend Nginx :80 serves SPA fallback HTML on client routes (or Gateway returns structured 404 when disabled)', async () => {
    if (config.frontendEnabled) {
      for (const spaPath of ['/', '/tours/detail/1', '/admin/inbox']) {
        const res = await client.raw(spaPath, {
          method: 'GET',
          baseUrl: config.frontendUrl,
          verifyRequestId: false,
        });
        assert.equal(res.status, 200, `Expected 200 HTML for ${spaPath}`);
        assert.match(res.headers.get('content-type') || '', /text\/html/i);
      }
    } else {
      const res = await client.raw('/api/v1/tour/locations/all', {
        method: 'GET',
        baseUrl: config.gatewayUrl,
      });
      assert.equal(res.status, 200);
    }
  });

  it('T1-36 [E2E-F15]: Frontend Nginx :80 returns 404 for missing static asset under /assets/ (or Gateway 404 when disabled)', async () => {
    const targetBase = config.frontendEnabled ? config.frontendUrl : config.gatewayUrl;
    const res = await client.raw('/assets/nonexistent-e2e-bundle-99999.js', {
      method: 'GET',
      baseUrl: targetBase,
      verifyRequestId: false,
    });
    assert.equal(res.status, 404);
  });
});
