import {
  alphaToken,
  buildTourFormData,
  futureLocalDateTime,
  uniqueClientKey,
  uniqueEmail,
  uniquePersonName,
  uniquePhone,
  validAdultPassenger,
  validCustomerRegisterPayload,
} from '../lib/fixtures.mjs';
import { buildSignedVnpayCallback } from '../lib/vnpay_signer.mjs';

export async function eventually(fn, { timeoutMs = 8000, intervalMs = 250, label = 'condition' } = {}) {
  const deadline = Date.now() + timeoutMs;
  let lastError;
  while (true) {
    try {
      return await fn();
    } catch (err) {
      lastError = err;
      if (Date.now() >= deadline) {
        if (lastError instanceof Error && !lastError.message.includes(`[eventually:${label}]`)) {
          lastError.message = `[eventually:${label} after ${timeoutMs}ms] ${lastError.message}`;
        }
        throw lastError;
      }
      await new Promise((resolve) => setTimeout(resolve, intervalMs));
    }
  }
}

export async function registerAndLoginCustomer(client, overrides = {}) {
  const payload = validCustomerRegisterPayload(overrides);
  const reg = await client.api('/api/v1/auth/users/register', {
    method: 'POST',
    json: payload,
  });
  const login = await client.login(payload.email, payload.password);
  return { payload, registered: reg.result, ...login };
}

let sharedCustomerCache = null;

export function clearScenarioCustomer() {
  sharedCustomerCache = null;
}

export async function departureVersion(client, adminToken, id) {
  const { result } = await client.api(`/api/v1/tour/tour-departures/${id}/capacity`, { token: adminToken });
  return result.version;
}

export function invoicePayload(bookingId, accountId, departureId) {
  return {
    bookingRequest: {
      bookingId: String(bookingId), userId: String(accountId), tourDepartureId: String(departureId),
      listOfCustomers: [validAdultPassenger()],
    },
  };
}

/**
 * Creates a customer via Admin API (`POST /api/v1/auth/users`, exempt from LoginRateLimitFilter's
 * 5/min public `/register` bucket) and logs in once per baseUrl unless `fresh: true` is passed.
 */
export async function getOrCreateCustomer(client, adminToken, { fresh = false } = {}) {
  if (!fresh && sharedCustomerCache && sharedCustomerCache.baseUrl === client.config.baseUrl) {
    return sharedCustomerCache;
  }
  const { result: roles } = await client.api('/api/v1/auth/roles', {
    method: 'GET',
    token: adminToken,
  });
  const customerRole = (Array.isArray(roles) ? roles : []).find(
    (r) => String(r.name || '').toLowerCase().includes('khách'),
  ) || roles.find((r) => Number(r.id) === 2) || roles[0];

  const payload = validCustomerRegisterPayload();
  const { result: created } = await client.api('/api/v1/auth/users', {
    method: 'POST',
    token: adminToken,
    json: {
      username: payload.username,
      email: payload.email,
      password: payload.password,
      phone: payload.phone,
      address: payload.address,
      roleId: customerRole.id,
    },
  });
  const session = await client.login(payload.email, payload.password);
  const bundle = { payload, registered: created, ...session, baseUrl: client.config.baseUrl };
  if (!fresh) {
    sharedCustomerCache = bundle;
  }
  return bundle;
}

export async function createTourGuide(client, adminToken) {
  const { result: roles } = await client.api('/api/v1/auth/roles', {
    method: 'GET',
    token: adminToken,
  });
  const guideRole = (Array.isArray(roles) ? roles : []).find(
    (r) => String(r.name || '').toLowerCase() === 'hướng dẫn viên' ||
      (Array.isArray(r.permissions) && r.permissions.some((p) => p.code === 'TOUR_GUIDE_OPERATE')),
  );
  if (!guideRole) {
    throw new Error('Could not locate Tour Guide role ("Hướng dẫn viên")');
  }
  const email = uniqueEmail('guide');
  const password = 'TestPass@2026!';
  const username = uniquePersonName('HuongDanVien');
  const { result: created } = await client.api('/api/v1/auth/users', {
    method: 'POST',
    token: adminToken,
    json: {
      username,
      email,
      password,
      phone: uniquePhone(),
      address: '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
      roleId: guideRole.id,
    },
  });
  const session = await client.login(email, password);
  return { email, password, username, roleId: guideRole.id, created, ...session };
}

export async function createPriceTourAndOpenDeparture(client, adminToken, opts = {}) {
  const { result: departuresLocs } = await client.api('/api/v1/tour/locations/departures', { method: 'GET' });
  const { result: destLocs } = await client.api('/api/v1/tour/locations/destinations', { method: 'GET' });
  const depLocId = opts.departureLocationId || departuresLocs[0]?.id || 1;
  const destLocId = opts.destinationLocationId || destLocs[0]?.id || 2;

  const { result: price } = await client.api('/api/v1/pricing/prices', {
    method: 'POST',
    token: adminToken,
    json: {
      adultPrice: opts.adultPrice ?? 3200000,
      childPrice: opts.childPrice ?? 2100000,
      toddlerPrice: opts.toddlerPrice ?? 1100000,
      infantPrice: opts.infantPrice ?? 300000,
      singleSupplementPrice: opts.singleSupplementPrice ?? 700000,
    },
  });

  const fd = buildTourFormData({
    tourProgram: `E2E${alphaToken(5).toUpperCase()}`,
    tourTitle: opts.tourTitle || `Tour E2E ${alphaToken(6)}`,
    departureLocationId: depLocId,
    destinationLocationId: destLocId,
    basePrice: opts.adultPrice ?? 3200000,
    vehicleId: opts.vehicleId || 'VH-OTO-29',
    tourPriceId: price.id,
    includeImage: opts.includeImage ?? false,
  });
  const { result: tour } = await client.api('/api/v1/tour/tours', {
    method: 'POST',
    token: adminToken,
    body: fd,
  });

  const depDate = opts.departureDate || futureLocalDateTime(opts.daysAhead ?? 15, 7, 30);
  const retDate = opts.returnDate || futureLocalDateTime((opts.daysAhead ?? 15) + 3, 18, 0);
  const { result: draftDep } = await client.api('/api/v1/tour/tour-departures', {
    method: 'POST',
    token: adminToken,
    json: {
      tourId: tour.id,
      departureDate: depDate,
      returnDate: retDate,
      capacity: opts.capacity ?? 20,
    },
  });

  await client.api(`/api/v1/tour/tour-departures/${draftDep.id}/vehicle`, {
    method: 'PUT',
    token: adminToken,
    json: { vehicleId: opts.vehicleId || 'VH-OTO-29' },
  });

  const { result: meetingPoints } = await client.api(
    `/api/v1/tour/tour-departures/${draftDep.id}/meeting-point/options`,
    {
      method: 'PUT',
      token: adminToken,
      json: opts.meetingPoints || [
        {
          address: 'Số 1 Tràng Tiền, Hoàn Kiếm, Hà Nội',
          landmark: 'Nhà hát Lớn Hà Nội',
          arrivalTime: '06:30:00',
          directionsUrl: 'https://maps.example.com/nhahatlon',
        },
        {
          address: 'Cổng Công viên Thống Nhất, Hai Bà Trưng',
          landmark: 'Đường Trần Nhân Tông',
          arrivalTime: '07:00:00',
          directionsUrl: 'https://maps.example.com/thongnhat',
        },
      ],
    },
  );

  const { result: openDep } = await client.api(`/api/v1/tour/tour-departures/${draftDep.id}/open`, {
    method: 'POST',
    token: adminToken,
  });

  return { price, tour, departure: openDep, meetingPoints };
}

export async function createAndPayBookingViaVnPay(client, config, customerSession, departureId, meetingPointConfirmationKey, passengers = null) {
  const paxList = passengers || [validAdultPassenger()];
  const clientKey = uniqueClientKey();
  const { result: booking } = await client.api('/api/v1/booking/book/create', {
    method: 'POST',
    token: customerSession.token,
    json: {
      userId: String(customerSession.user.id),
      tourDepartureId: String(departureId),
      clientKey,
      pickupConfirmationKey: meetingPointConfirmationKey || undefined,
      listOfCustomers: paxList,
    },
  });

  const { result: quote } = await client.api(`/api/v1/payment/vnpay/bookings/${booking.id}/quote`, {
    method: 'GET',
    token: customerSession.token,
  });

  const { paymentUrl } = await client.createVnPayUrl(customerSession.token, {
    bookingId: booking.id,
    expectedAmount: String(quote.amount),
  });

  const ipnParams = buildSignedVnpayCallback(
    paymentUrl,
    {
      vnp_TmnCode: config.vnpayTmnCode || undefined,
      vnp_ResponseCode: '00',
      vnp_TransactionStatus: '00',
    },
    config.vnpayHashSecret,
  );
  const ipnRes = await client.callVnPayIpn(ipnParams);
  return { booking, quote, paymentUrl, ipnParams, ipnRes, clientKey };
}

export async function findPastDueOpenDeparture(client, adminToken) {
  const { result: list } = await client.api('/api/v1/tour/tour-departures/list', {
    method: 'GET',
    token: adminToken,
  });
  const nowMs = Date.now();
  const candidates = (Array.isArray(list) ? list : []).filter(
    (d) => d.operationalStatus === 'OPEN' && Date.parse(d.departureDate) <= nowMs - 60_000,
  );
  for (const dep of candidates) {
    const manifestRes = await client.raw(`/api/v1/booking/operations/departures/${dep.id}/manifest`, {
      method: 'GET',
      token: adminToken,
    });
    if (manifestRes.status === 200 && manifestRes.data?.code === 1000) {
      const m = manifestRes.data.result;
      if (!m.actualDepartureAt && m.phase === 'OVERDUE_UNCONFIRMED') {
        return { departure: dep, manifest: m };
      }
    }
  }
  return null;
}

export async function findCompletedDepartureWithPassenger(client, adminToken, { tourId = null } = {}) {
  const { result: list } = await client.api('/api/v1/tour/tour-departures/list', {
    method: 'GET',
    token: adminToken,
  });
  const candidates = (Array.isArray(list) ? list : []).filter(
    (d) => tourId === null || Number(d.tourId) === Number(tourId),
  );
  for (const dep of candidates) {
    const manifestRes = await client.raw(`/api/v1/booking/operations/departures/${dep.id}/manifest`, {
      method: 'GET',
      token: adminToken,
    });
    if (manifestRes.status === 200 && manifestRes.data?.code === 1000) {
      const m = manifestRes.data.result;
      if (m.phase === 'COMPLETED' && m.completedAt && Array.isArray(m.passengers) && m.passengers.length > 0) {
        return { departure: dep, manifest: m };
      }
    }
  }
  return null;
}

/**
 * Attempts to complete a past-due OPEN departure end-to-end (assign guide -> confirm-departure ->
 * mark passengers RETURNED -> submit & approve trip report -> closeout if returnDate <= now).
 * Cleanly distinguishes when no past-due OPEN departure is seeded by verifying the 409 pre-departure guard.
 */
export async function completePastDueDepartureEndToEnd(client, adminToken, opts = {}) {
  const found = opts.departure && opts.manifest
    ? { departure: opts.departure, manifest: opts.manifest }
    : await findPastDueOpenDeparture(client, adminToken);

  if (!found) {
    const bundle = await createPriceTourAndOpenDeparture(client, adminToken, { daysAhead: opts.daysAhead ?? 15 });
    const guardRes = await client.raw(`/api/v1/tour/departures/${bundle.departure.id}/confirm-departure`, {
      method: 'POST',
      token: adminToken,
      json: {},
    });
    return {
      completed: false,
      mode: 'PRE_DEPARTURE_GUARD',
      guardStatus: guardRes.status,
      futureBundle: bundle,
    };
  }

  const guide = opts.guide || (await createTourGuide(client, adminToken));
  await client.api(`/api/v1/booking/operations/departures/${found.departure.id}/manifest/guide`, {
    method: 'PUT',
    token: adminToken,
    json: { accountId: guide.created.id, forceOverride: true, reason: opts.reason || 'E2E complete departure' },
  });

  const { result: confirmed } = await client.api(
    `/api/v1/tour/departures/${found.departure.id}/confirm-departure`,
    {
      method: 'POST',
      token: guide.token,
      json: { actualDepartureAt: found.departure.departureDate, reason: opts.reason || 'E2E confirm departure' },
    },
  );

  for (const pax of found.manifest.passengers || []) {
    if (pax.status === 'EXPECTED') {
      await client.api(
        `/api/v1/booking/operations/departures/${found.departure.id}/manifest/passengers/${pax.customerId}`,
        { method: 'PUT', token: guide.token, json: { status: 'BOARDED', note: 'E2E boarded' } },
      );
      await client.api(
        `/api/v1/booking/operations/departures/${found.departure.id}/manifest/passengers/${pax.customerId}`,
        { method: 'PUT', token: guide.token, json: { status: 'RETURNED', note: 'E2E returned' } },
      );
    } else if (pax.status === 'BOARDED') {
      await client.api(
        `/api/v1/booking/operations/departures/${found.departure.id}/manifest/passengers/${pax.customerId}`,
        { method: 'PUT', token: guide.token, json: { status: 'RETURNED', note: 'E2E returned' } },
      );
    }
  }

  const returnElapsed = Date.parse(found.departure.returnDate) <= Date.now();
  if (!returnElapsed) {
    return {
      completed: false,
      mode: 'IN_PROGRESS',
      departure: found.departure,
      manifest: confirmed,
      guide,
    };
  }

  await client.api(`/api/v1/booking/operations/departures/${found.departure.id}/manifest/report`, {
    method: 'PUT',
    token: guide.token,
    json: {
      submit: true,
      summary: opts.reportSummary || 'Chuyen di da hoan tat an toan',
      handoverNote: opts.handoverNote || 'Ban giao ho so va khach hang day du',
    },
  });
  await client.api(`/api/v1/booking/operations/departures/${found.departure.id}/manifest/report/review`, {
    method: 'POST',
    token: adminToken,
    json: { approve: true, comment: opts.reviewComment || 'Phe duyet bao cao' },
  });
  const { result: finalManifest } = await client.api(
    `/api/v1/booking/operations/departures/${found.departure.id}/manifest/completion`,
    {
      method: 'PUT',
      token: adminToken,
      json: { note: opts.closeoutNote || 'Dong chuyen hoan tat E2E', override: false },
    },
  );

  return {
    completed: true,
    mode: 'COMPLETED',
    departure: found.departure,
    manifest: finalManifest,
    guide,
  };
}
