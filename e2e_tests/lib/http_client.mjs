import assert from 'node:assert/strict';
import { randomInt } from 'node:crypto';

const UUID_REGEX = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export function isUuid(value) {
  return typeof value === 'string' && UUID_REGEX.test(value.trim());
}

/**
 * Decodes an HS256 JWT without verifying signature (opaque-box client-side claim inspector).
 */
export function decodeJwt(token) {
  if (typeof token !== 'string') {
    throw new Error('JWT must be a string');
  }
  const parts = token.split('.');
  if (parts.length !== 3) {
    throw new Error(`Invalid JWT segment count: expected 3, got ${parts.length}`);
  }
  const decodePart = (b64u) => {
    const padLen = (4 - (b64u.length % 4)) % 4;
    const b64 = b64u.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat(padLen);
    return JSON.parse(Buffer.from(b64, 'base64').toString('utf8'));
  };
  return {
    header: decodePart(parts[0]),
    payload: decodePart(parts[1]),
    signature: parts[2],
  };
}

export function assertJwtClaims(token, expectedTokenType = null) {
  const { header, payload } = decodeJwt(token);
  assert.equal(header.alg, 'HS256', `Expected HS256 JWT header, got ${header.alg}`);
  assert.ok(payload.sub !== undefined && payload.sub !== null && String(payload.sub).length > 0, 'JWT missing sub');
  assert.ok(typeof payload.iss === 'string' && payload.iss.length > 0, 'JWT missing iss');
  assert.ok(typeof payload.exp === 'number', 'JWT missing numeric exp');
  assert.ok(typeof payload.jti === 'string' && payload.jti.length > 0, 'JWT missing jti');
  assert.ok(typeof payload.tokenType === 'string' && payload.tokenType.length > 0, 'JWT missing tokenType');
  assert.ok(payload.sessionEpoch !== undefined, 'JWT missing sessionEpoch');
  assert.ok(payload.credentialVersion !== undefined, 'JWT missing credentialVersion');
  if (expectedTokenType) {
    assert.equal(
      String(payload.tokenType).toLowerCase(),
      expectedTokenType.toLowerCase(),
      `Expected tokenType=${expectedTokenType}, got ${payload.tokenType}`,
    );
  }
  if (String(payload.tokenType).toLowerCase() === 'access') {
    assert.ok(typeof payload.scope === 'string', 'Access JWT missing scope claim');
  }
  return payload;
}

export function assertRequestIdHeader(response, context = '') {
  const reqId = response.headers.get('x-request-id');
  assert.ok(isUuid(reqId), `Expected UUID X-Request-ID header${context ? ` (${context})` : ''}, got "${reqId}"`);
  return reqId;
}

export function assertApiEnvelope(body, { expectedCode = 1000, context = '' } = {}) {
  assert.ok(body && typeof body === 'object' && !Array.isArray(body), `Expected ApiResponse object ${context}`);
  assert.equal(typeof body.code, 'number', `ApiResponse.code must be number (${context})`);
  assert.ok('message' in body || 'result' in body, `ApiResponse must contain message/result (${context})`);
  if (expectedCode !== null) {
    assert.equal(
      body.code,
      expectedCode,
      `Expected ApiResponse.code=${expectedCode} ${context}, got code=${body.code}, message=${body.message}`,
    );
  }
  return body;
}

// Process-wide single-session Admin token cache (Admin login revokes prior admin sessions!).
let cachedAdminSession = null;
let adminLoginInFlight = null;

export function clearAdminSessionCache() {
  cachedAdminSession = null;
}

export class ApiClient {
  constructor(config) {
    this.config = config;
  }

  useIsolatedFixturePeer() {
    if (this.config.mode !== 'mock' && !this.config.isolatedFixture) return;
    this.fixturePeer = `198.${randomInt(18, 20)}.${randomInt(0, 256)}.${randomInt(1, 255)}`;
  }

  async raw(path, options = {}) {
    const base = (options.baseUrl || this.config.baseUrl).replace(/\/+$/, '');
    const fullUrl = path.startsWith('http://') || path.startsWith('https://')
      ? path
      : `${base}${path.startsWith('/') ? '' : '/'}${path}`;

    const headers = new Headers(options.headers || {});
    if (this.fixturePeer && base === this.config.gatewayUrl && !headers.has('X-Forwarded-For')) {
      headers.set('X-Forwarded-For', this.fixturePeer);
    }
    if (options.token) {
      headers.set('Authorization', `Bearer ${options.token}`);
    }

    let body = options.body;
    if (options.json !== undefined) {
      if (!headers.has('Content-Type')) {
        headers.set('Content-Type', 'application/json');
      }
      body = JSON.stringify(options.json);
    }

    const controller = new AbortController();
    const timeoutMs = options.timeoutMs || this.config.requestTimeoutMs || 30000;
    const timer = setTimeout(() => controller.abort(), timeoutMs);

    try {
      const response = await fetch(fullUrl, {
        method: options.method || (options.json !== undefined ? 'POST' : 'GET'),
        headers,
        body,
        signal: controller.signal,
      });

      const contentType = response.headers.get('content-type') || '';
      const text = await response.text();
      let parsed = null;
      if (text && (contentType.includes('application/json') || text.trim().startsWith('{') || text.trim().startsWith('['))) {
        try {
          parsed = JSON.parse(text);
        } catch {
          parsed = null;
        }
      }

      if (options.verifyRequestId !== false && base === this.config.baseUrl) {
        assertRequestIdHeader(response, `${options.method || 'GET'} ${path}`);
      }

      return {
        status: response.status,
        ok: response.ok,
        headers: response.headers,
        text,
        data: parsed,
        url: fullUrl,
      };
    } finally {
      clearTimeout(timer);
    }
  }

  async api(path, options = {}) {
    const res = await this.raw(path, options);
    const expectedStatus = options.expectedStatus;
    if (expectedStatus !== undefined) {
      if (Array.isArray(expectedStatus)) {
        assert.ok(
          expectedStatus.includes(res.status),
          `Expected HTTP ${expectedStatus.join('|')} for ${options.method || 'GET'} ${path}, got ${res.status}: ${res.text}`,
        );
      } else {
        assert.equal(
          res.status,
          expectedStatus,
          `Expected HTTP ${expectedStatus} for ${options.method || 'GET'} ${path}, got ${res.status}: ${res.text}`,
        );
      }
    } else {
      assert.ok(
        res.ok,
        `Expected 2xx for ${options.method || 'GET'} ${path}, got ${res.status}: ${res.text}`,
      );
    }
    const envelope = assertApiEnvelope(res.data, {
      expectedCode: options.expectedCode === undefined ? 1000 : options.expectedCode,
      context: `${options.method || 'GET'} ${path}`,
    });
    return { ...res, envelope, result: envelope.result };
  }

  async rawJson(path, options = {}) {
    const res = await this.raw(path, options);
    const expectedStatus = options.expectedStatus;
    if (expectedStatus !== undefined) {
      if (Array.isArray(expectedStatus)) {
        assert.ok(
          expectedStatus.includes(res.status),
          `Expected HTTP ${expectedStatus.join('|')} for ${options.method || 'GET'} ${path}, got ${res.status}: ${res.text}`,
        );
      } else {
        assert.equal(
          res.status,
          expectedStatus,
          `Expected HTTP ${expectedStatus} for ${options.method || 'GET'} ${path}, got ${res.status}: ${res.text}`,
        );
      }
    } else {
      assert.ok(
        res.ok,
        `Expected 2xx for ${options.method || 'GET'} ${path}, got ${res.status}: ${res.text}`,
      );
    }
    return res;
  }

  async postMultipart(path, formData, options = {}) {
    const reqOpts = {
      ...options,
      method: options.method || 'POST',
      body: formData,
    };
    if (options.unwrapped) {
      return this.rawJson(path, reqOpts);
    }
    return this.api(path, reqOpts);
  }

  async downloadBinary(path, options = {}) {
    const base = (options.baseUrl || this.config.baseUrl).replace(/\/+$/, '');
    const fullUrl = path.startsWith('http://') || path.startsWith('https://')
      ? path
      : `${base}${path.startsWith('/') ? '' : '/'}${path}`;
    const headers = new Headers(options.headers || {});
    if (this.fixturePeer && base === this.config.gatewayUrl && !headers.has('X-Forwarded-For')) {
      headers.set('X-Forwarded-For', this.fixturePeer);
    }
    if (options.token) {
      headers.set('Authorization', `Bearer ${options.token}`);
    }
    const controller = new AbortController();
    const timeoutMs = options.timeoutMs || this.config.requestTimeoutMs || 30000;
    const timer = setTimeout(() => controller.abort(), timeoutMs);
    try {
      const response = await fetch(fullUrl, {
        method: options.method || 'GET',
        headers,
        signal: controller.signal,
      });
      if (options.verifyRequestId !== false && base === this.config.baseUrl) {
        assertRequestIdHeader(response, `${options.method || 'GET'} ${path}`);
      }
      const buffer = Buffer.from(await response.arrayBuffer());
      return {
        status: response.status,
        ok: response.ok,
        headers: response.headers,
        contentType: response.headers.get('content-type') || '',
        buffer,
        url: fullUrl,
      };
    } finally {
      clearTimeout(timer);
    }
  }

  // Explicit helper 1: POST /api/v1/payment/vnpay/bookings returns plain text URL (NOT ApiResponse).
  async createVnPayUrl(token, payload) {
    const res = await this.raw('/api/v1/payment/vnpay/bookings', {
      method: 'POST',
      token,
      json: payload,
    });
    assert.equal(res.status, 200, `Expected 200 plain-text VNPay URL, got ${res.status}: ${res.text}`);
    assert.ok(
      typeof res.text === 'string' && res.text.startsWith('http'),
      `Expected plain-text URL from POST /payment/vnpay/bookings, got: ${res.text}`,
    );
    return { ...res, paymentUrl: res.text.trim() };
  }

  // Explicit helper 2: GET /api/v1/payment/vnpay/ipn returns { RspCode, Message } (NOT ApiResponse).
  async callVnPayIpn(params) {
    const qs = new URLSearchParams(params).toString();
    const res = await this.raw(`/api/v1/payment/vnpay/ipn?${qs}`, { method: 'GET' });
    assert.equal(res.status, 200, `Expected 200 on VNPay IPN, got ${res.status}: ${res.text}`);
    assert.ok(res.data && typeof res.data.RspCode === 'string', `Expected {RspCode, Message}, got: ${res.text}`);
    return res;
  }

  // Explicit helper 3a: GET /api/v1/file/media/tour-orphans returns raw Spring Page (NOT ApiResponse).
  async getTourOrphans(token, page = 0) {
    const res = await this.raw(`/api/v1/file/media/tour-orphans?page=${page}`, {
      method: 'GET',
      token,
    });
    assert.equal(res.status, 200, `Expected 200 Spring Page, got ${res.status}: ${res.text}`);
    assert.ok(res.data && Array.isArray(res.data.content), `Expected Spring Page {content:[]}, got: ${res.text}`);
    return res;
  }

  // Explicit helper 3b: DELETE /api/v1/file/media/tour-orphans/{id} returns 204 No Content.
  async deleteTourOrphan(token, id) {
    const res = await this.raw(`/api/v1/file/media/tour-orphans/${encodeURIComponent(id)}`, {
      method: 'DELETE',
      token,
    });
    assert.equal(res.status, 204, `Expected 204 No Content, got ${res.status}: ${res.text}`);
    return res;
  }

  async login(email, password) {
    const { result } = await this.api('/api/v1/auth/users/login', {
      method: 'POST',
      json: { email, password },
    });
    assert.ok(result?.token, 'Login result missing access token');
    assert.ok(result?.refreshToken, 'Login result missing refreshToken');
    const claims = assertJwtClaims(result.token, 'access');
    assertJwtClaims(result.refreshToken, 'refresh');
    return {
      token: result.token,
      refreshToken: result.refreshToken,
      user: result.user,
      claims,
      expiryTime: result.expiryTime,
    };
  }

  /**
   * Single-session Admin token cache: logs in once per process and reuses the token
   * because Admin login revokes all prior Admin sessions.
   */
  async getAdminSession(forceRefresh = false) {
    if (cachedAdminSession && !forceRefresh) {
      if (cachedAdminSession.baseUrl === this.config.baseUrl) {
        return cachedAdminSession;
      }
    }
    if (adminLoginInFlight && !forceRefresh) {
      return adminLoginInFlight;
    }
    adminLoginInFlight = (async () => {
      const session = await this.login(this.config.adminEmail, this.config.adminPassword);
      cachedAdminSession = { ...session, baseUrl: this.config.baseUrl };
      return cachedAdminSession;
    })();
    try {
      return await adminLoginInFlight;
    } finally {
      adminLoginInFlight = null;
    }
  }

  // ==================== AUTH / USER / RBAC HELPERS ====================
  async createManagedUser(token, payload) {
    return this.api('/api/v1/auth/users', { method: 'POST', token, json: payload });
  }

  async updateUserStatus(token, userId, payload) {
    return this.api(`/api/v1/auth/users/${encodeURIComponent(userId)}/status`, {
      method: 'PUT',
      token,
      json: payload,
    });
  }

  async archiveUser(token, userId, payload) {
    return this.api(`/api/v1/auth/users/${encodeURIComponent(userId)}/archive`, {
      method: 'POST',
      token,
      json: payload,
    });
  }

  async getUserEvents(token, userId) {
    return this.api(`/api/v1/auth/users/${encodeURIComponent(userId)}/events`, {
      method: 'GET',
      token,
    });
  }

  async deleteUser(token, userId, reason) {
    const qs = reason ? `?reason=${encodeURIComponent(reason)}` : '';
    return this.api(`/api/v1/auth/users/${encodeURIComponent(userId)}${qs}`, {
      method: 'DELETE',
      token,
    });
  }

  async getUserDisplayNames(token, ids) {
    const params = new URLSearchParams();
    for (const id of ids) params.append('ids', String(id));
    return this.api(`/api/v1/auth/users/display-names?${params.toString()}`, {
      method: 'GET',
      token,
    });
  }

  async createRole(token, payload) {
    return this.api('/api/v1/auth/roles', { method: 'POST', token, json: payload });
  }

  async updateRole(token, payload) {
    return this.api('/api/v1/auth/roles', { method: 'PUT', token, json: payload });
  }

  async deleteRole(token, id) {
    return this.api(`/api/v1/auth/roles/${encodeURIComponent(id)}`, { method: 'DELETE', token });
  }

  async createPermission(token, payload) {
    return this.api('/api/v1/auth/permissions', { method: 'POST', token, json: payload });
  }

  async updatePermission(token, payload) {
    return this.api('/api/v1/auth/permissions', { method: 'PUT', token, json: payload });
  }

  async deletePermission(token, id) {
    return this.api(`/api/v1/auth/permissions/${encodeURIComponent(id)}`, { method: 'DELETE', token });
  }

  // ==================== FILE & TOUR ADVICE HELPERS ====================
  async uploadAvatar(token, ownerId, fileBuffer, filename = 'avatar.jpg', mimeType = 'image/jpeg') {
    const fd = new FormData();
    fd.append('file', new Blob([fileBuffer], { type: mimeType }), filename);
    return this.postMultipart(`/api/v1/file/media/uploadAvt/${encodeURIComponent(ownerId)}`, fd, {
      token,
      unwrapped: true,
    });
  }

  async uploadLocationImage(token, fileBuffer, { locationId, filename = 'location.jpg', mimeType = 'image/jpeg' } = {}) {
    const fd = new FormData();
    fd.append('file', new Blob([fileBuffer], { type: mimeType }), filename);
    const qs = locationId !== undefined && locationId !== null ? `?locationId=${encodeURIComponent(locationId)}` : '';
    return this.postMultipart(`/api/v1/file/media/upload/location${qs}`, fd, {
      token,
      unwrapped: true,
    });
  }

  async getFileByOwner(ownerId) {
    return this.rawJson(`/api/v1/file/owner/${encodeURIComponent(ownerId)}`, { method: 'GET' });
  }

  async getTourMedia(tourIds) {
    const params = new URLSearchParams();
    for (const id of tourIds) params.append('tourIds', String(id));
    return this.rawJson(`/api/v1/file/media/tours?${params.toString()}`, { method: 'GET' });
  }

  async uploadTourImages(token, tourId, formData) {
    return this.postMultipart(`/api/v1/tour/tours/${encodeURIComponent(tourId)}/images`, formData, {
      token,
    });
  }

  async adviceSearch(payload) {
    return this.api('/api/v1/tour/advice/search', { method: 'POST', json: payload });
  }

  async adviceLocations() {
    return this.api('/api/v1/tour/advice/locations', { method: 'GET' });
  }

  // ==================== BOOKING CHANGE & PICKUP HELPERS ====================
  async getEligibleBookingChanges(token, { page, size } = {}) {
    const params = new URLSearchParams();
    if (page !== undefined) params.set('page', String(page));
    if (size !== undefined) params.set('size', String(size));
    const qs = params.toString();
    return this.api(`/api/v1/booking/changes/eligible${qs ? `?${qs}` : ''}`, { method: 'GET', token });
  }

  async getBookingChangeOptions(token, bookingId) {
    return this.api(`/api/v1/booking/changes/options?bookingId=${encodeURIComponent(bookingId)}`, {
      method: 'GET',
      token,
    });
  }

  async createCustomerBookingChange(token, payload) {
    return this.api('/api/v1/booking/changes/customer', { method: 'POST', token, json: payload });
  }

  async reviewBookingChange(token, changeId, payload) {
    return this.api(`/api/v1/booking/changes/${encodeURIComponent(changeId)}/review`, {
      method: 'POST',
      token,
      json: payload,
    });
  }

  async previewShopBookingChange(token, payload) {
    return this.api('/api/v1/booking/changes/shop/preview', { method: 'POST', token, json: payload });
  }

  async createShopBookingChange(token, payload) {
    return this.api('/api/v1/booking/changes/shop', { method: 'POST', token, json: payload });
  }

  async respondBookingChange(token, changeId, payload) {
    return this.api(`/api/v1/booking/changes/${encodeURIComponent(changeId)}/respond`, {
      method: 'POST',
      token,
      json: payload,
    });
  }

  async refundBookingChange(token, changeId, payload) {
    return this.api(`/api/v1/booking/changes/${encodeURIComponent(changeId)}/refund`, {
      method: 'POST',
      token,
      json: payload,
    });
  }

  async activateShopBookingChange(token, proposalId) {
    return this.api(`/api/v1/booking/changes/shop/${encodeURIComponent(proposalId)}/activate`, {
      method: 'POST',
      token,
    });
  }

  async getBookingPickup(token, bookingId) {
    return this.api(`/api/v1/booking/book/${encodeURIComponent(bookingId)}/pickup`, { method: 'GET', token });
  }

  async selectBookingPickup(token, bookingId, confirmationKey) {
    return this.api(`/api/v1/booking/book/${encodeURIComponent(bookingId)}/pickup`, {
      method: 'PUT',
      token,
      json: { confirmationKey },
    });
  }

  async getAdminBookingPickup(token, bookingId) {
    return this.api(`/api/v1/booking/book/${encodeURIComponent(bookingId)}/pickup/admin`, { method: 'GET', token });
  }

  async assignAdminBookingPickup(token, bookingId, payload) {
    return this.api(`/api/v1/booking/book/${encodeURIComponent(bookingId)}/pickup/admin`, {
      method: 'PUT',
      token,
      json: payload,
    });
  }

  async announcePickup(token, departureId) {
    return this.api(`/api/v1/booking/book/departures/${encodeURIComponent(departureId)}/pickup-announcements`, {
      method: 'POST',
      token,
    });
  }

  // ==================== RECONCILIATION, INVOICE, DELIVERY & OPS HELPERS ====================
  async getReconciliationHistory(token, txnRef) {
    return this.api(`/api/v1/payment/reconciliation/${encodeURIComponent(txnRef)}/history`, {
      method: 'GET',
      token,
    });
  }

  async resolveReconciliation(token, txnRef, payload) {
    return this.api(`/api/v1/payment/reconciliation/${encodeURIComponent(txnRef)}/resolve`, {
      method: 'POST',
      token,
      json: payload,
    });
  }

  async getAllInvoices(token, { page, size, mine } = {}) {
    const params = new URLSearchParams();
    if (page !== undefined) params.set('page', String(page));
    if (size !== undefined) params.set('size', String(size));
    if (mine !== undefined) params.set('mine', String(mine));
    const qs = params.toString();
    return this.api(`/api/v1/invoice/direct/all${qs ? `?${qs}` : ''}`, { method: 'GET', token });
  }

  async getInvoiceById(token, invoiceId) {
    return this.api(`/api/v1/invoice/direct/${encodeURIComponent(invoiceId)}`, { method: 'GET', token });
  }

  async createDirectInvoice(token, payload) {
    return this.api('/api/v1/invoice/direct/create', { method: 'POST', token, json: payload });
  }

  async getInvoiceTransactions(token, bookingId) {
    return this.api(`/api/v1/booking/operations/invoice-transactions/${encodeURIComponent(bookingId)}`, {
      method: 'GET',
      token,
    });
  }

  async getDeliveries(token, bookingId) {
    return this.api(`/api/v1/booking/operations/deliveries/${encodeURIComponent(bookingId)}`, {
      method: 'GET',
      token,
    });
  }

  async retryDelivery(token, bookingId, deliveryId, confirmUncertain = false) {
    return this.api(
      `/api/v1/booking/operations/deliveries/${encodeURIComponent(bookingId)}/${encodeURIComponent(deliveryId)}/retry?confirmUncertain=${Boolean(confirmUncertain)}`,
      { method: 'POST', token },
    );
  }

  async getOperationsReport(token, { from, through, tourId, region }) {
    const params = new URLSearchParams({ from, through });
    if (tourId !== undefined) params.set('tourId', String(tourId));
    if (region !== undefined) params.set('region', String(region));
    return this.api(`/api/v1/booking/operations/report?${params.toString()}`, { method: 'GET', token });
  }

  async getOperationsIntegrity(token) {
    return this.api('/api/v1/booking/operations/integrity', { method: 'GET', token });
  }

  async rescanOperationsIntegrity(token) {
    return this.api('/api/v1/booking/operations/integrity/rescan', { method: 'POST', token });
  }

  async getOperationsAudit(token, { page, size } = {}) {
    const params = new URLSearchParams();
    if (page !== undefined) params.set('page', String(page));
    if (size !== undefined) params.set('size', String(size));
    const qs = params.toString();
    return this.api(`/api/v1/booking/operations/audit${qs ? `?${qs}` : ''}`, { method: 'GET', token });
  }

  async getManifestContacts(token, departureId) {
    return this.api(`/api/v1/booking/operations/departures/${encodeURIComponent(departureId)}/manifest/contacts`, {
      method: 'GET',
      token,
    });
  }

  async getGuideConflicts(token, departureId, guideIds) {
    const params = new URLSearchParams();
    for (const id of guideIds) params.append('guideIds', String(id));
    return this.api(
      `/api/v1/booking/operations/departures/${encodeURIComponent(departureId)}/manifest/guide-conflicts?${params.toString()}`,
      { method: 'GET', token },
    );
  }
}
