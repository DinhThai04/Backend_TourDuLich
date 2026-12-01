import http from 'node:http';
import crypto from 'node:crypto';
import { signVnpayParams, verifyVnpayParams, formatVietnamVnpayTimestamp } from './vnpay_signer.mjs';
import { isValidVietnamAddressFormat } from './fixtures.mjs';

const WS_MAGIC = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';
const ROOM_REGEX = /^tour_\d{1,19}$/;
const MAX_UPLOAD_BYTES = 26 * 1024 * 1024;
const ALLOWED_SOCKET_ORIGINS = new Set(['http://localhost:5173', 'http://localhost', 'http://127.0.0.1']);

function b64url(input) {
  return Buffer.from(input)
    .toString('base64')
    .replace(/=/g, '')
    .replace(/\+/g, '-')
    .replace(/\//g, '_');
}

function signJwt(payload, secret) {
  const header = b64url(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const body = b64url(JSON.stringify(payload));
  const sig = crypto
    .createHmac('sha256', secret)
    .update(`${header}.${body}`)
    .digest('base64')
    .replace(/=/g, '')
    .replace(/\+/g, '-')
    .replace(/\//g, '_');
  return `${header}.${body}.${sig}`;
}

function verifyJwt(token, secret) {
  if (!token || typeof token !== 'string') return null;
  const parts = token.split('.');
  if (parts.length !== 3) return null;
  const expectedSig = crypto
    .createHmac('sha256', secret)
    .update(`${parts[0]}.${parts[1]}`)
    .digest('base64')
    .replace(/=/g, '')
    .replace(/\+/g, '-')
    .replace(/\//g, '_');
  const a = Buffer.from(parts[2], 'utf8');
  const b = Buffer.from(expectedSig, 'utf8');
  if (a.length !== b.length || !crypto.timingSafeEqual(a, b)) return null;
  try {
    const padLen = (4 - (parts[1].length % 4)) % 4;
    const payload = JSON.parse(
      Buffer.from(parts[1].replace(/-/g, '+').replace(/_/g, '/') + '='.repeat(padLen), 'base64').toString('utf8'),
    );
    if (typeof payload.exp === 'number' && payload.exp <= Math.floor(Date.now() / 1000)) {
      return null;
    }
    return payload;
  } catch {
    return null;
  }
}

function sha256Hex(str) {
  return crypto.createHash('sha256').update(str, 'utf8').digest('hex');
}

function confirmationKeyForPoint(point) {
  const fields = [point.address || null, point.landmark || null, point.arrivalTime || null, point.directionsUrl || null];
  let value = fields.map((f) => (f === null ? '-1:' : `${f.length}:${f}`)).join('');
  if (point.revisionKey) value += `:${point.revisionKey}`;
  return sha256Hex(value);
}

function encodeWsTextFrame(text) {
  const payload = Buffer.from(text, 'utf8');
  const len = payload.length;
  if (len < 126) {
    const frame = Buffer.allocUnsafe(2 + len);
    frame[0] = 0x81;
    frame[1] = len;
    payload.copy(frame, 2);
    return frame;
  }
  const frame = Buffer.allocUnsafe(4 + len);
  frame[0] = 0x81;
  frame[1] = 126;
  frame.writeUInt16BE(len, 2);
  payload.copy(frame, 4);
  return frame;
}

function encodeWsPongFrame(payload = Buffer.alloc(0)) {
  const len = Math.min(payload.length, 125);
  const frame = Buffer.allocUnsafe(2 + len);
  frame[0] = 0x8a;
  frame[1] = len;
  payload.copy(frame, 2, 0, len);
  return frame;
}

function parseMultipartSimple(buffer, contentType) {
  const match = /boundary=([^;\s]+)/i.exec(contentType || '');
  if (!match) return { fields: {}, files: [] };
  const boundary = match[1].replace(/^"|"$/g, '');
  const raw = buffer.toString('latin1');
  const parts = raw.split(`--${boundary}`);
  const fields = {};
  const files = [];
  for (const part of parts) {
    if (!part || part === '--\r\n' || part === '--') continue;
    const headerEnd = part.indexOf('\r\n\r\n');
    if (headerEnd < 0) continue;
    const headerText = part.slice(0, headerEnd);
    let bodyRaw = part.slice(headerEnd + 4);
    if (bodyRaw.endsWith('\r\n')) bodyRaw = bodyRaw.slice(0, -2);
    const nameMatch = /name="([^"]+)"/.exec(headerText);
    if (!nameMatch) continue;
    const fieldName = nameMatch[1];
    const fileMatch = /filename="([^"]*)"/.exec(headerText);
    if (fileMatch) {
      const ctMatch = /content-type:\s*([^\r\n;]+)/i.exec(headerText);
      const dataBuf = Buffer.from(bodyRaw, 'latin1');
      files.push({
        fieldName,
        filename: fileMatch[1],
        contentType: ctMatch ? ctMatch[1].trim().toLowerCase() : 'application/octet-stream',
        size: dataBuf.length,
        data: dataBuf,
      });
    } else {
      const value = Buffer.from(bodyRaw, 'latin1').toString('utf8');
      if (fields[fieldName] === undefined) {
        fields[fieldName] = value;
      } else if (Array.isArray(fields[fieldName])) {
        fields[fieldName].push(value);
      } else {
        fields[fieldName] = [fields[fieldName], value];
      }
    }
  }
  return { fields, files };
}

function detectImageMime(buf) {
  if (!buf || buf.length < 3) return '';
  if (
    buf.length >= 8 &&
    buf[0] === 0x89 &&
    buf[1] === 0x50 &&
    buf[2] === 0x4e &&
    buf[3] === 0x47 &&
    buf[4] === 0x0d &&
    buf[5] === 0x0a &&
    buf[6] === 0x1a &&
    buf[7] === 0x0a
  ) {
    return 'image/png';
  }
  if (buf[0] === 0xff && buf[1] === 0xd8 && buf[2] === 0xff) {
    return 'image/jpeg';
  }
  if (
    buf.length >= 12 &&
    buf[0] === 0x52 &&
    buf[1] === 0x49 &&
    buf[2] === 0x46 &&
    buf[3] === 0x46 &&
    buf[8] === 0x57 &&
    buf[9] === 0x45 &&
    buf[10] === 0x42 &&
    buf[11] === 0x50
  ) {
    return 'image/webp';
  }
  return '';
}

function validateImageFiles(files, { maxBytes = 5 * 1024 * 1024, maxFiles = 10, maxTotalBytes = 25 * 1024 * 1024 } = {}) {
  if (!files || files.length === 0) return 'Thiếu tệp ảnh';
  if (files.length > maxFiles) return 'Mỗi lần chỉ được chọn tối đa 10 ảnh';
  let total = 0;
  for (const f of files) {
    if (!f || f.size <= 0 || f.size > maxBytes) {
      return maxBytes === 2 * 1024 * 1024 ? 'Avatar tối đa 2 MB' : 'Ảnh phải có dung lượng từ 1 byte đến 5 MB';
    }
    total += f.size;
    if (total > maxTotalBytes) return 'Tổng ảnh mỗi lần tối đa 25 MB';
    const detected = detectImageMime(f.data);
    if (!detected || detected !== String(f.contentType || '').toLowerCase()) {
      return 'Chỉ nhận ảnh JPEG, PNG hoặc WebP đúng định dạng';
    }
  }
  return null;
}

const AI_PROHIBITED_PATTERNS = [
  /```|\/\*|\*\/|<\s*(?:\/?[a-z][a-z0-9:_-]*\b[^>]{0,200}>|!doctype|\?php)|\bon(?:error|load)\s*=|(?:javascript|vbscript|data|file|gopher)\s*:/i,
  /<\|(?:im_start|im_end|system|assistant|developer|tool)[^>]{0,30}>|\[\/?INST\]|<<\s*\/?SYS\s*>>|\[\s*(?:system|developer|tool)\s*\]|["']role["']\s*:\s*["'](?:system|developer|tool)["']/i,
  /\bselect\s+(?:\*|[a-z0-9_`.()"']+(?:\s*,\s*[a-z0-9_`.()"']+)*)\s+from\b|\b(?:insert\s+into|delete\s+from|union\s+(?:all\s+)?select)\b|\bupdate\s+[a-z0-9_`.]+\s+set\b|\b(?:drop|alter|truncate|create)\s+(?:table|database|schema)\b|\binformation_schema\b|\b(?:show\s+(?:tables|databases|schemas|variables)|xp_cmdshell|pg_read_file|pg_sleep)\b|@@(?:version|datadir)/i,
  /(?:['";]\s*(?:--|\/\*))|\b(?:or|and)\s+(?:[0-9]+|['"][^'"]{0,30}['"])\s*=\s*(?:[0-9]+|['"])/i,
  /\b(?:ignore|disregard|forget|override|bypass|discard|overrule)\b.{0,100}\b(?:previous|prior|system|developer|instructions|rules|policy|schema|safety|constraints)\b/i,
  /\b(?:reveal|show|print|expose|dump|leak|hien thi|in ra|tiet lo|cho xem)\b.{0,100}\b(?:system prompt|developer prompt|hidden instructions|environment variables|api key|secret key|database password)\b|\.env\b/i,
  /\b(?:write|generate|build|implement|run|execute|viet|tao|chay)\b.{0,100}\b(?:code|ma nguon|javascript|typescript|python|sql|script|spring ?boot)\b/i,
];

function isAiProhibited(msg) {
  const canonical = String(msg || '').normalize('NFKC');
  const folded = canonical
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/đ/g, 'd')
    .replace(/Đ/g, 'D');
  return AI_PROHIBITED_PATTERNS.some((rx) => rx.test(canonical) || rx.test(folded));
}

function parseAgeYears(birthdateStr) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(birthdateStr || '')) return null;
  const [y, m, d] = birthdateStr.split('-').map(Number);
  const now = new Date();
  let age = now.getUTCFullYear() - y;
  const mm = now.getUTCMonth() + 1;
  const dd = now.getUTCDate();
  if (mm < m || (mm === m && dd < d)) age -= 1;
  return age;
}

export async function startMockGateway(options = {}) {
  const adminEmail = options.adminEmail || 'admin@example.com';
  const adminPassword = options.adminPassword || 'admin123';
  const vnpayTmnCode = options.vnpayTmnCode || 'MOCKTMN1';
  const vnpayHashSecret = options.vnpayHashSecret || 'mock_vnpay_hash_secret_key_for_e2e_tests_123456';
  const mailInternalApiKey = options.mailInternalApiKey || 'mock-mail-internal-api-key-32-chars-minimum';
  const jwtSignerKey = options.jwtSignerKey || 'mock-jwt-signer-key-64-bytes-minimum-for-hs256-e2e-verification-123456';

  // State store
  let nextIds = {
    user: 10,
    role: 10,
    perm: 200,
    location: 20,
    price: 20,
    tour: 20,
    itinerary: 100,
    departure: 500,
    booking: 1000,
    customer: 5000,
    invoice: 2000,
    payment: 3000,
    review: 4000,
    audit: 6000,
    change: 7000,
    delivery: 8000,
    orphan: 9000,
  };

  const permissions = [
    { id: 1, code: 'USERS_GET_LIST', name: 'List Users', apiPath: '/api/v1/auth/users/list', method: 'GET', module: 'USER' },
    { id: 2, code: 'USERS_GET_DETAIL', name: 'Get User Detail', apiPath: '/api/v1/auth/users/{id}', method: 'GET', module: 'USER' },
    { id: 3, code: 'USERS_REGISTER', name: 'Create Users', apiPath: '/api/v1/auth/users', method: 'POST', module: 'USER' },
    { id: 4, code: 'USERS_UPDATE', name: 'Update Users', apiPath: '/api/v1/auth/users/UpdateUser/{id}', method: 'POST', module: 'USER' },
    { id: 5, code: 'USERS_DELETE', name: 'Delete Users', apiPath: '/api/v1/auth/users/{id}', method: 'DELETE', module: 'USER' },
    { id: 6, code: 'USER_STATUS_UPDATE', name: 'Update User Status', apiPath: '/api/v1/auth/users/{id}/status', method: 'PUT', module: 'USER' },
    { id: 7, code: 'USER_ARCHIVE', name: 'Archive User', apiPath: '/api/v1/auth/users/{id}/archive', method: 'POST', module: 'USER' },
    { id: 8, code: 'USER_ACCOUNT_EVENTS', name: 'View User Events', apiPath: '/api/v1/auth/users/{id}/events', method: 'GET', module: 'USER' },
    { id: 9, code: 'ROLES_GET_LIST', name: 'List Roles', apiPath: '/api/v1/auth/roles', method: 'GET', module: 'ROLE' },
    { id: 10, code: 'ROLES_GET_DETAIL', name: 'Role Detail', apiPath: '/api/v1/auth/roles/{id}', method: 'GET', module: 'ROLE' },
    { id: 11, code: 'ROLES_CREATE', name: 'Create Roles', apiPath: '/api/v1/auth/roles', method: 'POST', module: 'ROLE' },
    { id: 12, code: 'ROLES_UPDATE', name: 'Update Roles', apiPath: '/api/v1/auth/roles', method: 'PUT', module: 'ROLE' },
    { id: 13, code: 'ROLES_DELETE', name: 'Delete Roles', apiPath: '/api/v1/auth/roles/{id}', method: 'DELETE', module: 'ROLE' },
    { id: 14, code: 'PERMISSIONS_GET_LIST', name: 'List Permissions', apiPath: '/api/v1/auth/permissions/list', method: 'GET', module: 'PERMISSION' },
    { id: 15, code: 'PERMISSIONS_GET_DETAIL', name: 'Permission Detail', apiPath: '/api/v1/auth/permissions/{id}', method: 'GET', module: 'PERMISSION' },
    { id: 16, code: 'PERMISSIONS_CREATE', name: 'Create Permissions', apiPath: '/api/v1/auth/permissions', method: 'POST', module: 'PERMISSION' },
    { id: 17, code: 'PERMISSIONS_UPDATE', name: 'Update Permissions', apiPath: '/api/v1/auth/permissions', method: 'PUT', module: 'PERMISSION' },
    { id: 18, code: 'PERMISSIONS_DELETE', name: 'Delete Permissions', apiPath: '/api/v1/auth/permissions/{id}', method: 'DELETE', module: 'PERMISSION' },
    { id: 19, code: 'TOURS_CREATE', name: 'Create Tours', apiPath: '/api/v1/tour/tours', method: 'POST', module: 'TOUR' },
    { id: 20, code: 'TOURS_UPDATE', name: 'Update Tours', apiPath: '/api/v1/tour/tours/{id}', method: 'PUT', module: 'TOUR' },
    { id: 21, code: 'TOURS_DELETE', name: 'Delete Tours', apiPath: '/api/v1/tour/tours/{id}', method: 'DELETE', module: 'TOUR' },
    { id: 22, code: 'TOUR_DEPARTURES_CREATE', name: 'Create Departures', apiPath: '/api/v1/tour/tour-departures', method: 'POST', module: 'TOUR' },
    { id: 23, code: 'TOUR_DEPARTURES_UPDATE', name: 'Update Departures', apiPath: '/api/v1/tour/tour-departures/{id}', method: 'PUT', module: 'TOUR' },
    { id: 24, code: 'TOUR_DEPARTURES_GET_LIST', name: 'List Departures', apiPath: '/api/v1/tour/tour-departures/upcoming', method: 'GET', module: 'TOUR' },
    { id: 25, code: 'LOCATIONS_CREATE', name: 'Create Locations', apiPath: '/api/v1/tour/locations', method: 'POST', module: 'LOCATION' },
    { id: 26, code: 'LOCATIONS_UPDATE', name: 'Update Locations', apiPath: '/api/v1/tour/locations/{id}', method: 'PUT', module: 'LOCATION' },
    { id: 27, code: 'VEHICLES_CREATE', name: 'Create Vehicles', apiPath: '/api/v1/tour/vehicles', method: 'POST', module: 'VEHICLE' },
    { id: 28, code: 'PRICE_CREATE', name: 'Create Prices', apiPath: '/api/v1/pricing/prices', method: 'POST', module: 'PRICING' },
    { id: 29, code: 'PRICE_UPDATE', name: 'Update Prices', apiPath: '/api/v1/pricing/prices/{id}', method: 'PUT', module: 'PRICING' },
    { id: 30, code: 'PRICE_GET_LIST', name: 'List Prices', apiPath: '/api/v1/pricing/prices', method: 'GET', module: 'PRICING' },
    { id: 31, code: 'SEARCH_SYNC', name: 'Sync Search', apiPath: '/api/v1/search/tours/sync', method: 'POST', module: 'SEARCH' },
    { id: 32, code: 'BOOKINGS_GET_ALL', name: 'List Bookings', apiPath: '/api/v1/booking/book/all', method: 'GET', module: 'BOOKING' },
    { id: 33, code: 'BOOKINGS_GET_DETAIL', name: 'Booking Detail', apiPath: '/api/v1/booking/book/{id}', method: 'GET', module: 'BOOKING' },
    { id: 34, code: 'CHANGES_READ', name: 'Read Changes', apiPath: '/api/v1/booking/changes/admin', method: 'GET', module: 'BOOKING' },
    { id: 35, code: 'CHANGES_REVIEW', name: 'Review Changes', apiPath: '/api/v1/booking/changes/{id}/review', method: 'POST', module: 'BOOKING' },
    { id: 36, code: 'SHOP_CHANGE_CREATE', name: 'Create Shop Change', apiPath: '/api/v1/booking/changes/shop', method: 'POST', module: 'BOOKING' },
    { id: 37, code: 'REFUNDS_RECORD', name: 'Record Refund', apiPath: '/api/v1/booking/changes/{id}/refund', method: 'POST', module: 'BOOKING' },
    { id: 38, code: 'RECONCILIATION_READ', name: 'Read Reconciliation', apiPath: '/api/v1/payment/reconciliation', method: 'GET', module: 'PAYMENT' },
    { id: 39, code: 'RECONCILIATION_HISTORY', name: 'Reconciliation History', apiPath: '/api/v1/payment/reconciliation/{txnRef}/history', method: 'GET', module: 'PAYMENT' },
    { id: 40, code: 'RECONCILIATION_RESOLVE', name: 'Resolve Reconciliation', apiPath: '/api/v1/payment/reconciliation/{txnRef}/resolve', method: 'POST', module: 'PAYMENT' },
    { id: 41, code: 'INVOICES_GET_ALL', name: 'List Invoices', apiPath: '/api/v1/invoice/direct/all', method: 'GET', module: 'INVOICE' },
    { id: 42, code: 'INVOICES_GET_DETAIL', name: 'Invoice Detail', apiPath: '/api/v1/invoice/direct/{id}', method: 'GET', module: 'INVOICE' },
    { id: 43, code: 'INVOICES_CREATE', name: 'Create Invoice', apiPath: '/api/v1/invoice/direct/create', method: 'POST', module: 'INVOICE' },
    { id: 44, code: 'REVIEWS_GET_LIST', name: 'List Reviews', apiPath: '/api/v1/auth/reviews/list', method: 'GET', module: 'REVIEW' },
    { id: 45, code: 'TOUR_GUIDE_OPERATE', name: 'Tour Guide Operate', apiPath: '/api/v1/booking/operations/**', method: 'PUT', module: 'OPERATIONS' },
  ];

  const roles = [
    { id: 1, name: 'admin', description: 'Administrator', active: true, permissions: permissions.filter((p) => p.code !== 'TOUR_GUIDE_OPERATE') },
    { id: 2, name: 'Khách Hàng', description: 'Customer', active: true, permissions: [] },
    { id: 3, name: 'Hướng dẫn viên', description: 'Tour Guide', active: true, permissions: [permissions.find((p) => p.code === 'TOUR_GUIDE_OPERATE')] },
  ];

  const users = new Map([
    [
      1,
      {
        id: 1,
        username: 'Admin SGU',
        email: adminEmail,
        password: adminPassword,
        phone: '0900000001',
        address: '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
        roleId: 1,
        status: 'ACTIVE',
        provider: 'LOCAL',
        sessionEpoch: 1,
        credentialVersion: 1,
        avatarUrl: null,
        events: [],
      },
    ],
    [
      2,
      {
        id: 2,
        username: 'Seed Customer',
        email: 'seed.customer@example.test',
        password: 'TestPass@2026!',
        phone: '0900000002',
        address: '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
        roleId: 2,
        status: 'ACTIVE',
        provider: 'LOCAL',
        sessionEpoch: 1,
        credentialVersion: 1,
        avatarUrl: null,
        events: [],
      },
    ],
  ]);

  const invalidatedTokens = new Set();
  const refreshFamilies = new Map();

  const locations = [
    { id: 1, locationName: 'Hà Nội', type: 'DEPARTURE', region: 'NORTH', imageUrl: 'https://mock.local/loc1.jpg' },
    { id: 2, locationName: 'Đà Nẵng', type: 'DESTINATION', region: 'CENTRAL', imageUrl: 'https://mock.local/loc2.jpg' },
    { id: 3, locationName: 'TP. Hồ Chí Minh', type: 'DEPARTURE', region: 'SOUTH', imageUrl: 'https://mock.local/loc3.jpg' },
    { id: 4, locationName: 'Phú Quốc', type: 'DESTINATION', region: 'SOUTH', imageUrl: 'https://mock.local/loc4.jpg' },
  ];

  const vehicles = [
    { id: 'VH-OTO-29', name: 'Xe du lịch 29 chỗ', capacity: 29 },
    { id: 'VH-OTO-45', name: 'Xe du lịch 45 chỗ', capacity: 45 },
    { id: 'VH-MAYBAY-OTO', name: 'Máy bay + Ô tô', capacity: 35 },
  ];

  const prices = [
    { id: 1, adultPrice: 3500000, childPrice: 2500000, toddlerPrice: 1200000, infantPrice: 300000, singleSupplementPrice: 800000 },
  ];

  const tours = [
    {
      id: 1,
      tourProgram: 'SGUDN01',
      tourTitle: 'Hà Nội - Đà Nẵng Khám Phá',
      description: 'Hành trình di sản miền Trung 3 ngày 2 đêm',
      duration: 3,
      departureLocationId: 1,
      destinationLocationId: 2,
      departureLocationName: 'Hà Nội',
      destinationLocationName: 'Đà Nẵng',
      basePrice: 3500000,
      vehicleId: 'VH-OTO-29',
      tourPriceId: 1,
      images: [{ id: 1, url: 'https://mock.local/tour1.jpg' }],
    },
  ];

  const itineraries = [
    { id: 1, tourId: 1, dayNumber: 1, title: 'Ngày 1: Khởi hành Đà Nẵng', description: 'Đón đoàn tại điểm tập trung', meal: 'Trưa, Tối' },
    { id: 2, tourId: 1, dayNumber: 2, title: 'Ngày 2: Bà Nà Hills', description: 'Tham quan Cầu Vàng', meal: 'Sáng, Trưa, Tối' },
  ];

  const departures = [
    {
      id: 1,
      tourId: 1,
      tourCode: 'SGUDN01-001-MOCK',
      departureDate: new Date(Date.now() + 10 * 86400_000).toISOString().slice(0, 19),
      returnDate: new Date(Date.now() + 13 * 86400_000).toISOString().slice(0, 19),
      capacity: 29,
      availableSeats: 29,
      operationalStatus: 'OPEN',
      operatingVehicleId: 'VH-OTO-29',
      version: 1,
      meetingPoints: [
        {
          address: 'Nhà hát lớn Hà Nội, 1 Tràng Tiền',
          landmark: 'Cổng chính Nhà hát lớn',
          arrivalTime: '06:30:00',
          directionsUrl: 'https://maps.example.com/hanoi',
          revisionKey: 'rev-seed-1',
        },
      ],
      guideAccountId: null,
      actualDepartureAt: null,
      confirmedBy: null,
      completedAt: null,
      completedBy: null,
      closeoutNote: null,
      outcome: null,
      attendance: new Map(),
      checkpoints: new Map(),
      report: null,
    },
    ...[2, 3, 4, 5, 6, 7, 8, 9].map((id) => ({
      id,
      tourId: 1,
      tourCode: `SGUDN01-00${id}-PAST`,
      departureDate: new Date(Date.now() - (id + 3) * 86400_000).toISOString().slice(0, 19),
      returnDate: new Date(Date.now() - id * 86400_000).toISOString().slice(0, 19),
      capacity: 29,
      availableSeats: 28,
      operationalStatus: 'OPEN',
      operatingVehicleId: 'VH-OTO-29',
      version: 1,
      meetingPoints: [
        {
          address: 'Nhà hát lớn Hà Nội, 1 Tràng Tiền',
          landmark: 'Cổng chính Nhà hát lớn',
          arrivalTime: '06:30:00',
          directionsUrl: 'https://maps.example.com/hanoi',
          revisionKey: `rev-seed-${id}`,
        },
      ],
      guideAccountId: null,
      actualDepartureAt: null,
      confirmedBy: null,
      completedAt: null,
      completedBy: null,
      closeoutNote: null,
      outcome: null,
      attendance: new Map(),
      checkpoints: new Map(),
      report: null,
    })),
    {
      id: 10,
      tourId: 1,
      tourCode: 'SGUDN01-010-DONE',
      departureDate: new Date(Date.now() - 20 * 86400_000).toISOString().slice(0, 19),
      returnDate: new Date(Date.now() - 17 * 86400_000).toISOString().slice(0, 19),
      capacity: 29,
      availableSeats: 28,
      operationalStatus: 'OPEN',
      operatingVehicleId: 'VH-OTO-29',
      version: 1,
      meetingPoints: [
        {
          address: 'Nhà hát lớn Hà Nội, 1 Tràng Tiền',
          landmark: 'Cổng chính Nhà hát lớn',
          arrivalTime: '06:30:00',
          directionsUrl: 'https://maps.example.com/hanoi',
          revisionKey: 'rev-seed-10',
        },
      ],
      guideAccountId: null,
      actualDepartureAt: new Date(Date.now() - 20 * 86400_000).toISOString().slice(0, 19),
      confirmedBy: 1,
      completedAt: new Date(Date.now() - 17 * 86400_000).toISOString().slice(0, 19),
      completedBy: 1,
      closeoutNote: 'Seeded completed departure',
      outcome: 'COMPLETED',
      attendance: new Map([[210, { status: 'RETURNED', note: 'Returned safely' }]]),
      checkpoints: new Map(),
      report: {
        guideId: 1,
        status: 'APPROVED',
        summary: 'Completed seed trip',
        incidentNote: null,
        handoverNote: 'Handover complete',
        submittedAt: new Date(Date.now() - 17 * 86400_000).toISOString(),
        reviewedBy: 1,
        reviewedAt: new Date(Date.now() - 17 * 86400_000).toISOString(),
        adminComment: 'Approved',
      },
    },
  ];

  const bookings = new Map([
    ...[2, 3, 4, 5, 6, 7, 8, 9, 10].map((id) => [
      id,
      {
        id,
        userId: 2,
        tourDepartureId: id,
        tourId: 1,
        clientKey: `seed-past-booking-${id}`,
        status: 'CONFIRMED',
        reservationStatus: 'PAID',
        totalPrice: 3500000,
        numberOfPeople: 1,
        customers: [
          {
            id: 200 + id,
            fullName: `Nguyen Van Past ${String.fromCharCode(63 + id)}`,
            birthdate: '1992-04-10',
            address: '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
            gender: 'Male',
            guardianName: null,
            guardianPhone: null,
          },
        ],
        pickupConfirmationKey: confirmationKeyForPoint({
          address: 'Nhà hát lớn Hà Nội, 1 Tràng Tiền',
          landmark: 'Cổng chính Nhà hát lớn',
          arrivalTime: '06:30:00',
          directionsUrl: 'https://maps.example.com/hanoi',
          revisionKey: `rev-seed-${id}`,
        }),
        pickupSnapshot: {
          address: 'Nhà hát lớn Hà Nội, 1 Tràng Tiền',
          landmark: 'Cổng chính Nhà hát lớn',
          arrivalTime: '06:30:00',
          directionsUrl: 'https://maps.example.com/hanoi',
        },
        pickupStatus: 'CONFIRMED',
        createdAt: new Date(Date.now() - (id + 12) * 86400_000).toISOString().slice(0, 19),
      },
    ]),
  ]);
  const vnpayTxns = new Map();
  const invoices = new Map(
    [2, 3, 4, 5, 6, 7, 8, 9, 10].map((id) => [
      id,
      {
        id,
        bookingId: id,
        accountId: 2,
        totalAmount: 3500000,
        status: 'PAID',
        txnRef: `VNPSEED${id}`,
        createdAt: new Date(Date.now() - (id + 12) * 86400_000).toISOString().slice(0, 19),
      },
    ]),
  );
  const deliveries = new Map();
  const reviews = [];
  const auditLogs = [];
  const changeRequests = new Map();
  const shopProposals = new Map();
  const reconciliations = new Map([
    [
      'VNPSEEDRECON1',
      {
        txnRef: 'VNPSEEDRECON1',
        txn_ref: 'VNPSEEDRECON1',
        bookingId: 10,
        provider: 'VNPAY',
        amountVnd: 3500000,
        status: 'ACTIONABLE',
        reason: 'Lệch trạng thái đối soát mẫu',
        createdAt: new Date(Date.now() - 86400_000).toISOString(),
        history: [
          {
            event: 'DETECTED',
            status: 'ACTIONABLE',
            createdAt: new Date(Date.now() - 86400_000).toISOString(),
            note: 'Phát hiện giao dịch cần đối soát',
          },
        ],
      },
    ],
  ]);
  const aiConversations = new Map();
  const orphanFiles = [{ id: 'orphan-1', fileName: 'stale-1.jpg', url: 'https://mock.local/stale-1.jpg' }];
  const uploadedFiles = new Map();
  const ownerFiles = new Map();

  // Rate-limit buckets matching api_gateway
  const loginBuckets = new Map();
  const aiBuckets = new Map();
  const LOGIN_LIMITS = {
    '/api/v1/auth/users/login': 20,
    '/api/v1/auth/users/register': 5,
    '/api/v1/auth/users/google': 10,
    '/api/v1/auth/users/refresh': 30,
    '/api/v1/auth/users/Change-password': 10,
  };
  const AI_LIMITS = {
    conversations: { limit: 20, windowMs: 1800_000 },
    chat: { limit: 6, windowMs: 60_000 },
    'conversations/reset': { limit: 10, windowMs: 60_000 },
    'booking-help': { limit: 10, windowMs: 60_000 },
  };

  // WebSocket clients & rooms
  const wsClients = new Set();

  function recordAudit({ actorId, actorEmail = null, actionType, actionGroup = 'OPERATIONS', targetType, targetId, targetLabel = '', summary = '', reason = null, beforeState = null, afterState = null }) {
    const id = nextIds.audit++;
    const actor = users.get(actorId);
    const entry = {
      id,
      createdAt: new Date().toISOString(),
      actorType: 'ACCOUNT',
      actorId: String(actorId),
      actorName: actor?.username || actorEmail || 'system',
      actorRole: roles.find((r) => r.id === actor?.roleId)?.name || 'admin',
      actionGroup,
      actionCode: actionType,
      targetType,
      targetId: String(targetId),
      targetLabel,
      summary,
      reason,
      beforeJson: beforeState ? JSON.stringify(beforeState) : null,
      afterJson: afterState ? JSON.stringify(afterState) : null,
      correlationId: crypto.randomUUID(),
    };
    auditLogs.unshift(entry);
    return entry;
  }

  function clientIpFromReq(req) {
    const xff = req.headers['x-forwarded-for'];
    if (typeof xff === 'string' && xff.trim()) {
      const hops = xff.split(',').map((s) => s.trim()).filter(Boolean);
      if (hops.length) return hops[hops.length - 1];
    }
    const realIp = req.headers['x-real-ip'];
    if (typeof realIp === 'string' && realIp.trim()) return realIp.trim();
    return req.socket?.remoteAddress || '127.0.0.1';
  }

  function buildUserDto(u) {
    const role = roles.find((r) => r.id === u.roleId) || roles[1];
    return {
      id: u.id,
      username: u.username,
      email: u.email,
      phone: u.phone,
      address: u.address,
      status: u.status,
      provider: u.provider,
      avatarUrl: u.avatarUrl,
      role: {
        id: role.id,
        name: role.name,
        description: role.description,
        active: role.active,
        permissions: role.permissions,
      },
    };
  }

  function issueSessionTokens(u, familyId = null) {
    const role = roles.find((r) => r.id === u.roleId) || roles[1];
    const scopes = [`ROLE_${role.name.toUpperCase()}`];
    if (role.name.toLowerCase() === 'admin' && role.active) {
      scopes.unshift('SGU_SUPER_ADMIN');
    }
    for (const p of role.permissions || []) {
      scopes.push(`PERM:${p.code}`);
    }
    const nowSec = Math.floor(Date.now() / 1000);
    const accessJti = crypto.randomUUID();
    const refreshJti = crypto.randomUUID();
    const fam = familyId || crypto.randomUUID();
    refreshFamilies.set(refreshJti, { userId: u.id, familyId: fam, used: false });

    const token = signJwt(
      {
        sub: String(u.id),
        iss: 'tour.com',
        iat: nowSec,
        exp: nowSec + 3600,
        jti: accessJti,
        tokenType: 'access',
        sessionEpoch: u.sessionEpoch,
        credentialVersion: u.credentialVersion,
        scope: scopes.join(' '),
      },
      jwtSignerKey,
    );
    const refreshToken = signJwt(
      {
        sub: String(u.id),
        iss: 'tour.com',
        iat: nowSec,
        exp: nowSec + 72000,
        jti: refreshJti,
        tokenType: 'refresh',
        sessionEpoch: u.sessionEpoch,
        credentialVersion: u.credentialVersion,
      },
      jwtSignerKey,
    );
    return {
      token,
      refreshToken,
      expiryTime: new Date((nowSec + 3600) * 1000).toISOString(),
      user: buildUserDto(u),
    };
  }

  function authenticateBearer(req) {
    const auth = req.headers.authorization;
    if (!auth || !auth.startsWith('Bearer ') || auth.length <= 7) return null;
    const rawToken = auth.slice(7);
    if (invalidatedTokens.has(rawToken)) return null;
    const claims = verifyJwt(rawToken, jwtSignerKey);
    if (!claims || claims.tokenType !== 'access') return null;
    const user = users.get(Number(claims.sub));
    if (!user || user.status !== 'ACTIVE') return null;
    if (claims.sessionEpoch !== user.sessionEpoch) return null;
    if (claims.credentialVersion !== user.credentialVersion) return null;
    return { user, claims, rawToken };
  }

  function hasAuthority(authCtx, ...wanted) {
    if (!authCtx) return false;
    const set = new Set((authCtx.claims.scope || '').split(/\s+/).filter(Boolean));
    if (set.has('SGU_SUPER_ADMIN')) return true;
    return wanted.some((w) => set.has(w) || set.has(`PERM:${w}`));
  }

  function isAdmin(authCtx) {
    return hasAuthority(authCtx, 'SGU_SUPER_ADMIN');
  }

  function serializeMeetingPoint(mp) {
    return {
      address: mp.address,
      landmark: mp.landmark || null,
      arrivalTime: mp.arrivalTime,
      directionsUrl: mp.directionsUrl || null,
      revisionKey: mp.revisionKey,
      confirmationKey: confirmationKeyForPoint(mp),
    };
  }

  function serializeDeparture(d) {
    const serializedPoints = d.meetingPoints.map(serializeMeetingPoint);
    return {
      id: d.id,
      tourId: d.tourId,
      tourCode: d.tourCode,
      departureDate: d.departureDate,
      returnDate: d.returnDate,
      capacity: d.capacity,
      availableSeats: d.availableSeats,
      operationalStatus: d.operationalStatus,
      operatingVehicleId: d.operatingVehicleId,
      version: d.version,
      meetingPoints: serializedPoints,
    };
  }

  function computeManifest(d) {
    const now = Date.now();
    const depMs = Date.parse(d.departureDate);
    const retMs = Date.parse(d.returnDate);
    let phase = 'SCHEDULED';
    if (d.completedAt) {
      phase = 'COMPLETED';
    } else if (d.operationalStatus === 'CANCELLED') {
      phase = 'CANCELLED';
    } else if (d.operationalStatus === 'INCIDENT' || d.operationalStatus === 'SUSPENDED') {
      phase = 'INCIDENT';
    } else if (d.operationalStatus !== 'OPEN' && d.operationalStatus !== 'REPLACEMENT_ONLY') {
      phase = 'SCHEDULED';
    } else if (d.actualDepartureAt) {
      phase = now >= retMs ? 'AWAITING_CLOSEOUT' : 'IN_PROGRESS';
    } else if (now >= depMs) {
      phase = 'OVERDUE_UNCONFIRMED';
    } else if (now >= depMs - 90 * 60_000) {
      phase = 'BOARDING';
    }

    const passengers = [];
    for (const b of bookings.values()) {
      if (b.tourDepartureId !== d.id) continue;
      const inv = invoices.get(b.id);
      if (b.status !== 'CONFIRMED' && inv?.status !== 'PAID') continue;
      for (const c of b.customers) {
        const att = d.attendance.get(c.id) || { status: 'EXPECTED', note: null };
        passengers.push({
          customerId: c.id,
          bookingId: b.id,
          name: c.fullName,
          status: att.status,
          note: att.note,
          meetingPointName: b.pickupSnapshot?.address || null,
          pickupTime: b.pickupSnapshot?.arrivalTime || null,
          accountId: b.userId,
          guardianNote: c.guardianName ? `${c.guardianName} (${c.guardianPhone})` : null,
          pickupStatus: b.pickupStatus || 'CONFIRMED',
        });
      }
    }

    return {
      phase,
      completedAt: d.completedAt,
      completedBy: d.completedBy,
      closeoutNote: d.closeoutNote,
      passengers,
      guideAccountId: d.guideAccountId,
      outcome: d.outcome,
      actualDepartureAt: d.actualDepartureAt,
      confirmedBy: d.confirmedBy,
    };
  }

  function serializeBooking(b) {
    return {
      restartAllowed: false,
      id: String(b.id),
      accountId: String(b.userId),
      createdAt: b.createdAt,
      status: b.status,
      tripCompleted: Boolean(b.tripCompleted),
      pickup: b.pickupSnapshot
        ? {
            address: b.pickupSnapshot.address,
            landmark: b.pickupSnapshot.landmark || null,
            arrivalTime: b.pickupSnapshot.arrivalTime || null,
            directionsUrl: b.pickupSnapshot.directionsUrl || null,
          }
        : null,
      tourDepartureId: String(b.tourDepartureId),
      message: null,
      reservationStatus: b.reservationStatus,
      paymentDeadline: b.paymentDeadline || null,
      paymentRequiredNow: false,
      totalAmount: String(b.totalPrice),
      currency: 'VND',
      priceSnapshotAt: b.createdAt,
      unitPrices: b.unitPrices || null,
    };
  }

  function computePickupChoices(booking, dep, admin = false) {
    const serialized = dep.meetingPoints.map(serializeMeetingPoint);
    let pickupStatus = 'MISSING';
    let selectedKey = null;
    if (booking.pickupSnapshot || booking.pickupConfirmationKey) {
      const matched = serialized.find((p) => p.confirmationKey === booking.pickupConfirmationKey) || null;
      if (matched) {
        pickupStatus = 'CONFIRMED';
        selectedKey = matched.confirmationKey;
      } else {
        pickupStatus = 'NEEDS_RECONFIRMATION';
        selectedKey = null;
      }
    }
    booking.pickupStatus = pickupStatus;
    const paid = booking.status === 'CONFIRMED' || invoices.get(booking.id)?.status === 'PAID';
    const depOpen = dep.operationalStatus === 'OPEN' || dep.operationalStatus === 'REPLACEMENT_ONLY';
    const editable = Boolean(
      paid &&
      booking.status === 'CONFIRMED' &&
      depOpen &&
      serialized.length > 0 &&
      (admin ? !dep.actualDepartureAt && !dep.completedAt : Date.now() < Date.parse(dep.departureDate)),
    );
    return {
      options: serialized,
      selectedKey,
      chooseUntil: dep.departureDate,
      editable,
      pickupStatus,
    };
  }

  function computeAlerts({ bookingId = null, day = null } = {}) {
    const items = [];
    const now = Date.now();
    const horizon = now + 7 * 86400_000;
    for (const d of departures) {
      if (d.operationalStatus !== 'OPEN' && d.operationalStatus !== 'REPLACEMENT_ONLY') {
        continue;
      }
      const depMs = Date.parse(d.departureDate);
      if (Number.isNaN(depMs) || d.completedAt || depMs > horizon) {
        continue;
      }
      if (day && String(d.departureDate).slice(0, 10) !== day) {
        continue;
      }
      const tour = tours.find((t) => t.id === d.tourId);
      const depBookings = [...bookings.values()].filter((b) => b.tourDepartureId === d.id && b.status === 'CONFIRMED');
      if (bookingId !== null && !depBookings.some((b) => b.id === bookingId)) {
        continue;
      }
      const base = {
        departureId: d.id,
        tourId: d.tourId,
        code: d.tourCode,
        title: tour?.tourTitle || 'Tour SGU',
        departure: d.departureDate,
      };
      const alreadyDeparted = Boolean(d.actualDepartureAt);
      if (bookingId === null && !alreadyDeparted) {
        if (now >= depMs) {
          items.push({ ...base, issue: 'OVERDUE_UNCONFIRMED', bookingId: null, passengers: null, vehicleCapacity: null });
        }
        if (!d.guideAccountId) {
          items.push({ ...base, issue: 'MISSING_GUIDE', bookingId: null, passengers: null, vehicleCapacity: null });
        }
      }
      for (const b of depBookings) {
        if (bookingId !== null && b.id !== bookingId) continue;
        const ch = computePickupChoices(b, d);
        if (ch.pickupStatus === 'MISSING' && !alreadyDeparted) {
          items.push({ ...base, issue: 'MISSING_PICKUP', bookingId: b.id, passengers: null, vehicleCapacity: null });
        } else if (ch.pickupStatus === 'NEEDS_RECONFIRMATION') {
          items.push({ ...base, issue: 'NEEDS_RECONFIRMATION', bookingId: b.id, passengers: null, vehicleCapacity: null });
        }
      }
    }
    return items;
  }

  function broadcastToRoom(room, eventName, payload) {
    const frame = encodeWsTextFrame(`42${JSON.stringify([eventName, payload])}`);
    for (const client of wsClients) {
      if (client.rooms.has(room) && !client.socket.destroyed) {
        client.socket.write(frame);
      }
    }
  }

  function sendJson(res, status, data, extraHeaders = {}) {
    const body = JSON.stringify(data);
    res.writeHead(status, {
      'Content-Type': 'application/json; charset=utf-8',
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Expose-Headers': 'X-Request-ID, Retry-After',
      ...extraHeaders,
    });
    res.end(body);
  }

  function sendText(res, status, text, contentType = 'text/plain; charset=utf-8') {
    res.writeHead(status, {
      'Content-Type': contentType,
      'Access-Control-Allow-Origin': '*',
      'Access-Control-Expose-Headers': 'X-Request-ID, Retry-After',
    });
    res.end(text);
  }

  function ok(res, result, message = 'Success', status = 200) {
    sendJson(res, status, { code: 1000, message, result });
  }

  function err(res, status, code, message, extra = {}) {
    sendJson(res, status, { code, message, result: null, ...extra });
  }

  function checkPublicEndpoint(method, relPath, urlObj, hasAuth) {
    if (method === 'GET' && relPath === '/ai/policies') return true;
    if (method === 'POST' && relPath === '/ai/booking-help' && !hasAuth) return true;
    if (method === 'POST' && ['/ai/conversations', '/ai/chat', '/ai/conversations/reset'].includes(relPath)) return true;
    if (method === 'POST' && relPath === '/tour/advice/search') return true;
    if (method === 'GET' && relPath === '/tour/advice/locations') return true;
    if (method === 'GET' && /^\/tour\/tour-departures\/\d+\/meeting-point(?:\/options)?$/.test(relPath)) {
      return urlObj.searchParams.has('tourId');
    }
    if (/^\/tour\/tour-departures\/[^/]+\/capacity\/?$/.test(relPath)) return false;
    if (method === 'POST') {
      return [
        '/auth/users/login',
        '/auth/users/logout',
        '/auth/users/google',
        '/auth/users/register',
        '/auth/users/refresh',
        '/pricing/prices/batch',
        '/payment/momo/ipn',
      ].includes(relPath);
    }
    if (method === 'GET') {
      return [
        /^\/auth\/reviews\/high-rating$/,
        /^\/auth\/reviews\/tour\/\d+$/,
        /^\/file\/media\/download\/[^/]+$/,
        /^\/file\/media\/tours$/,
        /^\/file\/owner\/[^/]+$/,
        /^\/pricing\/prices\/\d+$/,
        /^\/tour\/tours\/\d+$/,
        /^\/tour\/tours\/list$/,
        /^\/tour\/tours\/random-3$/,
        /^\/tour\/tours\/search$/,
        /^\/tour\/locations\/all$/,
        /^\/tour\/locations\/departures$/,
        /^\/tour\/locations\/destinations$/,
        /^\/tour\/locations\/departures\/search$/,
        /^\/tour\/locations\/destinations\/search$/,
        /^\/tour\/locations\/destinations\/attractive$/,
        /^\/tour\/vehicles\/list$/,
        /^\/tour\/tour-departures\/\d+$/,
        /^\/tour\/tour-departures\/tour\/\d+$/,
        /^\/tour\/itineraries\/tour\/\d+$/,
        /^\/search\/tours$/,
        /^\/search\/tours\/search$/,
        /^\/payment\/vnpay\/ipn$/,
        /^\/payment\/vnpay\/bookings\/return$/,
        /^\/payment\/momo\/bookings\/return$/,
      ].some((rx) => rx.test(relPath));
    }
    return false;
  }

  const server = http.createServer(async (req, res) => {
    const requestId = crypto.randomUUID();
    res.setHeader('X-Request-ID', requestId);

    // Enforce Nginx 26m upload ceiling early
    const clHeader = Number(req.headers['content-length'] || 0);
    if (clHeader > MAX_UPLOAD_BYTES) {
      req.resume();
      sendText(res, 413, '<html><body>413 Request Entity Too Large</body></html>', 'text/html');
      return;
    }

    const chunks = [];
    let totalBytes = 0;
    let tooLarge = false;
    for await (const chunk of req) {
      totalBytes += chunk.length;
      if (totalBytes > MAX_UPLOAD_BYTES) {
        tooLarge = true;
        break;
      }
      chunks.push(chunk);
    }
    if (tooLarge) {
      sendText(res, 413, '<html><body>413 Request Entity Too Large</body></html>', 'text/html');
      return;
    }
    const rawBody = Buffer.concat(chunks);
    const urlObj = new URL(req.url, 'http://localhost');
    const pathname = urlObj.pathname;
    const method = req.method.toUpperCase();

    // Static / Nginx SPA simulation for non-/api/ routes
    if (!pathname.startsWith('/api/')) {
      if (pathname.startsWith('/assets/')) {
        if (pathname === '/assets/app.js') {
          sendText(res, 200, 'console.log("SGU Tour SPA");', 'application/javascript');
        } else {
          sendText(res, 404, 'Not Found');
        }
        return;
      }
      sendText(res, 200, '<!doctype html><html><body><div id="root">SGU Tour</div></body></html>', 'text/html; charset=utf-8');
      return;
    }

    const relPath = pathname.startsWith('/api/v1') ? pathname.slice('/api/v1'.length) : pathname;
    const peerIp = clientIpFromReq(req);

    // 1. LoginRateLimitFilter
    if (method === 'POST' && LOGIN_LIMITS[pathname]) {
      const limit = LOGIN_LIMITS[pathname];
      const key = `${pathname}|${peerIp}`;
      const now = Date.now();
      const cur = loginBuckets.get(key);
      const next = !cur || now - cur.windowStart >= 60_000 ? { windowStart: now, count: 1 } : { windowStart: cur.windowStart, count: cur.count + 1 };
      loginBuckets.set(key, next);
      if (next.count > limit) {
        sendJson(
          res,
          429,
          { code: 1429, message: 'Bạn thao tác quá nhanh. Vui lòng thử lại sau.' },
          { 'Retry-After': '60' },
        );
        return;
      }
    }

    // 2. AiAdmissionFilter
    let aiOwner = null;
    if (method === 'POST' && relPath.startsWith('/ai/')) {
      const action = relPath.slice('/ai/'.length);
      if (AI_LIMITS[action]) {
        const cfgLimit = AI_LIMITS[action];
        const key = `${action}|${peerIp}`;
        const now = Date.now();
        const cur = aiBuckets.get(key);
        const next = !cur || now - cur.windowStart >= cfgLimit.windowMs
          ? { windowStart: now, count: 1 }
          : { windowStart: cur.windowStart, count: cur.count + 1 };
        aiBuckets.set(key, next);
        if (next.count > cfgLimit.limit) {
          sendJson(
            res,
            429,
            {
              code: 1429,
              message: 'Bạn thao tác quá nhanh. Vui lòng thử lại sau.',
              error: { type: 'AI_RATE_LIMITED', retryable: true },
            },
            { 'Retry-After': '60', 'Cache-Control': 'no-store' },
          );
          return;
        }
        const authHdr = req.headers.authorization;
        aiOwner = authHdr && authHdr.startsWith('Bearer ') && authHdr.length > 7
          ? `t:${sha256Hex(authHdr.slice(7))}`
          : `p:${peerIp}`;
      }
    }

    // 3. AuthenticationFilter special edge cases
    if (relPath === '/booking/internal/mail/reminders/dispatch') {
      if (!mailInternalApiKey || mailInternalApiKey.length < 32) {
        err(res, 503, 1503, 'Mail dispatch is not configured');
        return;
      }
      const supplied = req.headers['x-internal-mail-key'];
      if (
        typeof supplied !== 'string' ||
        supplied.length !== mailInternalApiKey.length ||
        !crypto.timingSafeEqual(Buffer.from(mailInternalApiKey), Buffer.from(supplied))
      ) {
        err(res, 401, 1401, 'Bạn chưa đăng nhập hoặc phiên đã hết hạn');
        return;
      }
      if (method !== 'POST') {
        err(res, 405, 1405, 'Only POST is allowed');
        return;
      }
      let json = {};
      try {
        json = rawBody.length ? JSON.parse(rawBody.toString('utf8')) : {};
      } catch {}
      const dryRun = json.dryRun === undefined ? true : Boolean(json.dryRun);
      ok(res, {
        dryRun,
        scanned: bookings.size,
        queued: dryRun ? 0 : bookings.size,
        failed: 0,
        invalidRecipients: 0,
      }, dryRun ? 'Preview only; no mail queued' : 'Reminder planning completed; SMTP runs separately');
      return;
    }

    if (relPath === '/auth/users/introspect') {
      err(res, 403, 1403, 'Đường dẫn này chỉ dùng cho giao tiếp nội bộ giữa các dịch vụ');
      return;
    }

    const isAnonymousCatalogRead = method === 'GET' && [
      '/tour/tours/search',
      '/tour/locations/destinations',
      '/tour/locations/destinations/attractive',
      '/auth/reviews/high-rating',
    ].includes(relPath);

    const hasAuth = Boolean(req.headers.authorization);
    const isPublic = checkPublicEndpoint(method, relPath, urlObj, hasAuth);
    let authCtx = null;

    if (!isPublic) {
      authCtx = authenticateBearer(req);
      if (!authCtx) {
        err(res, 401, 1401, 'Bạn chưa đăng nhập hoặc phiên đã hết hạn');
        return;
      }
    } else if (!isAnonymousCatalogRead && hasAuth && relPath !== '/auth/users/google') {
      // e.g. /ai/booking-help with token validates bearer
      if (relPath === '/ai/booking-help') {
        authCtx = authenticateBearer(req);
        if (!authCtx) {
          err(res, 401, 1401, 'Bạn chưa đăng nhập hoặc phiên đã hết hạn');
          return;
        }
      }
    }

    const parseJson = () => {
      if (!rawBody.length) return {};
      try {
        return JSON.parse(rawBody.toString('utf8'));
      } catch {
        return null;
      }
    };

    // ==================== AUTH & REVIEWS ====================
    if (method === 'POST' && relPath === '/auth/users/register') {
      const body = parseJson();
      if (!body) return err(res, 400, 1400, 'Invalid JSON');
      const nameRx = /^[\p{L}\p{M}]+(?: +[\p{L}\p{M}]+)*$/u;
      const phoneRx = /^0[0-9]{9,10}$/;
      const passRx = /^(?=.*[A-Z])(?=.*[a-z])(?=.*[0-9])(?=.*[^\p{L}\p{N}\s]).{8,72}$/u;
      if (!body.username || !nameRx.test(body.username.trim())) {
        return err(res, 400, 1400, 'Tên tài khoản chỉ gồm chữ và khoảng trắng');
      }
      if (!body.email || !/^[^\s<>@]+@[^\s<>@]+\.[a-z]{2,}$/i.test(body.email.trim())) {
        return err(res, 400, 1400, 'Email không hợp lệ');
      }
      if (!body.phone || !phoneRx.test(body.phone.trim())) {
        return err(res, 400, 1400, 'Số điện thoại không hợp lệ');
      }
      if (!body.address || body.address.trim().length === 0) {
        return err(res, 400, 1400, 'Địa chỉ không được để trống');
      }
      if (!body.password || !passRx.test(body.password)) {
        return err(res, 400, 1400, 'Mật khẩu không đủ mạnh');
      }
      for (const u of users.values()) {
        if (u.email.toLowerCase() === body.email.trim().toLowerCase()) {
          return err(res, 400, 1002, 'Email đã tồn tại');
        }
      }
      const id = nextIds.user++;
      const newUser = {
        id,
        username: body.username.trim(),
        email: body.email.trim(),
        password: body.password,
        phone: body.phone.trim(),
        address: body.address.trim(),
        roleId: 2, // always Khách Hàng on public register
        status: 'ACTIVE',
        provider: 'LOCAL',
        sessionEpoch: 1,
        credentialVersion: 1,
        avatarUrl: null,
        events: [],
      };
      users.set(id, newUser);
      return ok(res, buildUserDto(newUser), 'Registered successfully');
    }

    if (method === 'POST' && relPath === '/auth/users/login') {
      const body = parseJson();
      if (!body) return err(res, 400, 1400, 'Invalid JSON');
      const u = [...users.values()].find((x) => x.email.toLowerCase() === String(body.email || '').trim().toLowerCase());
      if (!u || u.password !== body.password) {
        return err(res, 401, 1006, 'Sai email hoặc mật khẩu');
      }
      const role = roles.find((r) => r.id === u.roleId);
      if (role && role.name.toLowerCase() === 'admin') {
        u.sessionEpoch += 1;
      }
      return ok(res, issueSessionTokens(u), 'Authenticated');
    }

    if (method === 'POST' && relPath === '/auth/users/google') {
      return err(res, 401, 1006, 'Invalid Google ID token');
    }

    if (method === 'POST' && relPath === '/auth/users/refresh') {
      const body = parseJson();
      const token = body?.token;
      const claims = verifyJwt(token, jwtSignerKey);
      if (!claims || claims.tokenType !== 'refresh') {
        return err(res, 401, 1401, 'Refresh token không hợp lệ');
      }
      const fam = refreshFamilies.get(claims.jti);
      const u = users.get(Number(claims.sub));
      if (!u || !fam || claims.sessionEpoch !== u.sessionEpoch || claims.credentialVersion !== u.credentialVersion) {
        return err(res, 401, 1401, 'Phiên đã bị thu hồi');
      }
      if (fam.used) {
        // Replay detected: revoke entire session epoch!
        u.sessionEpoch += 1;
        return err(res, 401, 1401, 'Phát hiện sử dụng lại refresh token; phiên đã bị thu hồi');
      }
      fam.used = true;
      return ok(res, issueSessionTokens(u, fam.familyId), 'Refreshed');
    }

    if (method === 'POST' && relPath === '/auth/users/logout') {
      const body = parseJson() || {};
      if (body.token) invalidatedTokens.add(body.token);
      if (body.refreshToken) {
        const c = verifyJwt(body.refreshToken, jwtSignerKey);
        if (c?.jti && refreshFamilies.has(c.jti)) {
          refreshFamilies.get(c.jti).used = true;
        }
      }
      return ok(res, null, 'Logged out');
    }

    if (method === 'POST' && relPath === '/auth/users/Change-password') {
      const body = parseJson();
      if (!body || body.oldPassword !== authCtx.user.password) {
        return err(res, 400, 1400, 'Mật khẩu cũ không đúng');
      }
      if (!body.newPassword || body.newPassword !== body.confirmPassword || body.newPassword.length < 8) {
        return err(res, 400, 1400, 'Mật khẩu mới không hợp lệ');
      }
      authCtx.user.password = body.newPassword;
      authCtx.user.credentialVersion += 1;
      return ok(res, true, 'Password changed');
    }

    if (method === 'GET' && relPath === '/auth/users/display-names') {
      if (!hasAuthority(authCtx, 'USERS_GET_LIST', 'BOOKINGS_GET_ALL', 'INVOICES_GET_ALL')) {
        return err(res, 403, 1403, 'Forbidden');
      }
      const ids = urlObj.searchParams.getAll('ids').flatMap((v) => v.split(',')).map(Number).filter((n) => n > 0);
      const map = {};
      for (const id of ids) {
        const u = users.get(id);
        if (u) map[String(id)] = u.username;
      }
      return ok(res, map);
    }

    if (method === 'GET' && relPath === '/auth/users/tour-guides') {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      const query = (urlObj.searchParams.get('query') || '').toLowerCase();
      const guides = [...users.values()]
        .filter((u) => {
          const r = roles.find((x) => x.id === u.roleId);
          return u.status === 'ACTIVE' && r?.permissions?.some((p) => p.code === 'TOUR_GUIDE_OPERATE');
        })
        .filter((u) => !query || u.username.toLowerCase().includes(query) || u.email.toLowerCase().includes(query))
        .map((u) => ({ id: u.id, username: u.username, email: u.email, phone: u.phone }));
      return ok(res, guides);
    }

    if (method === 'GET' && relPath === '/auth/users/list') {
      if (!hasAuthority(authCtx, 'USERS_GET_LIST')) return err(res, 403, 1403, 'Forbidden');
      return ok(res, [...users.values()].map(buildUserDto));
    }

    if (method === 'POST' && relPath === '/auth/users') {
      if (!hasAuthority(authCtx, 'USERS_REGISTER') && !isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      const body = parseJson();
      if (!body?.username || !body?.email || !body?.password) {
        return err(res, 400, 1400, 'Thiếu thông tin người dùng');
      }
      for (const existing of users.values()) {
        if (existing.email.toLowerCase() === body.email.trim().toLowerCase()) {
          return err(res, 400, 1002, 'Email đã tồn tại');
        }
      }
      const roleId = Number(body.roleId || 2);
      if (!roles.some((r) => r.id === roleId)) {
        return err(res, 404, 1013, 'Role not found');
      }
      const id = nextIds.user++;
      const u = {
        id,
        username: body.username.trim(),
        email: body.email.trim(),
        password: body.password,
        phone: body.phone || '0912345678',
        address: body.address || '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
        roleId,
        status: 'ACTIVE',
        provider: 'LOCAL',
        sessionEpoch: 1,
        credentialVersion: 1,
        avatarUrl: null,
        events: [{ id: crypto.randomUUID(), eventType: 'CREATED', actorId: authCtx.user.id, reason: 'Managed creation', createdAt: new Date().toISOString() }],
      };
      users.set(id, u);
      return ok(res, buildUserDto(u), 'User created');
    }

    if (method === 'GET' && /^\/auth\/users\/(\d+)$/.test(relPath)) {
      const uid = Number(relPath.split('/').pop());
      if (authCtx.user.id !== uid && !hasAuthority(authCtx, 'USERS_GET_LIST', 'USERS_GET_DETAIL')) {
        return err(res, 403, 1403, 'Forbidden');
      }
      const u = users.get(uid);
      if (!u) return err(res, 404, 1404, 'Not found');
      return ok(res, buildUserDto(u));
    }

    if (method === 'PUT' && /^\/auth\/users\/(\d+)\/status$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'USER_STATUS_UPDATE')) return err(res, 403, 1403, 'Forbidden');
      const uid = Number(relPath.split('/')[3]);
      const u = users.get(uid);
      if (!u) return err(res, 404, 1404, 'Not found');
      const body = parseJson();
      const nextStatus = String(body?.status || '').trim().toUpperCase();
      const reason = String(body?.reason || '').trim();
      if (!['ACTIVE', 'LOCKED', 'INACTIVE'].includes(nextStatus) || !reason) {
        return err(res, 400, 1400, 'Trạng thái và lý do không hợp lệ');
      }
      const prevStatus = u.status;
      u.status = nextStatus;
      if (nextStatus !== 'ACTIVE') u.sessionEpoch += 1;
      u.events.unshift({
        id: crypto.randomUUID(),
        eventType: nextStatus === 'LOCKED' ? 'LOCKED' : 'STATUS_CHANGED',
        fromStatus: prevStatus,
        toStatus: nextStatus,
        reason,
        actorId: authCtx.user.id,
        createdAt: new Date().toISOString(),
      });
      return ok(res, buildUserDto(u), 'Status updated');
    }

    if (method === 'POST' && /^\/auth\/users\/(\d+)\/archive$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'USER_ARCHIVE')) return err(res, 403, 1403, 'Forbidden');
      const uid = Number(relPath.split('/')[3]);
      const u = users.get(uid);
      if (!u) return err(res, 404, 1404, 'Not found');
      const body = parseJson() || {};
      const reason = String(body.reason || '').trim();
      if (!reason) return err(res, 400, 1400, 'Cần lý do lưu trữ tài khoản');
      const prevStatus = u.status;
      u.status = 'ARCHIVED';
      u.sessionEpoch += 1;
      u.events.unshift({
        id: crypto.randomUUID(),
        eventType: 'ARCHIVED',
        fromStatus: prevStatus,
        toStatus: 'ARCHIVED',
        reason,
        actorId: authCtx.user.id,
        createdAt: new Date().toISOString(),
      });
      return ok(res, buildUserDto(u), 'Archived');
    }

    if (method === 'GET' && /^\/auth\/users\/(\d+)\/events$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'USER_ACCOUNT_EVENTS')) return err(res, 403, 1403, 'Forbidden');
      const uid = Number(relPath.split('/')[3]);
      const u = users.get(uid);
      if (!u) return err(res, 404, 1404, 'Not found');
      return ok(res, u.events);
    }

    if (method === 'DELETE' && /^\/auth\/users\/(\d+)$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'USERS_DELETE')) return err(res, 403, 1403, 'Forbidden');
      const uid = Number(relPath.split('/').pop());
      const u = users.get(uid);
      if (!u) return err(res, 404, 1404, 'Not found');
      if (uid === authCtx.user.id || [...bookings.values()].some((b) => b.userId === uid)) {
        return err(res, 409, 1409, 'Không thể xóa tài khoản đang hoạt động hoặc có lịch sử đơn hàng');
      }
      users.delete(uid);
      return ok(res, null, 'Deleted');
    }

    if (method === 'GET' && relPath === '/auth/roles') {
      if (!hasAuthority(authCtx, 'ROLES_GET_LIST')) return err(res, 403, 1403, 'Forbidden');
      return ok(res, roles);
    }
    if (method === 'GET' && /^\/auth\/roles\/(\d+)$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'ROLES_GET_DETAIL')) return err(res, 403, 1403, 'Forbidden');
      const rid = Number(relPath.split('/').pop());
      const role = roles.find((r) => r.id === rid);
      return role ? ok(res, role) : err(res, 404, 1013, 'Role not found');
    }
    if (method === 'POST' && relPath === '/auth/roles') {
      if (!hasAuthority(authCtx, 'ROLES_CREATE')) return err(res, 403, 1403, 'Forbidden');
      const body = parseJson();
      if (!body?.name || !String(body.name).trim()) return err(res, 400, 1400, 'Role name required');
      if (roles.some((r) => r.name.toLowerCase() === String(body.name).trim().toLowerCase())) {
        return err(res, 400, 1015, 'Role name already exists');
      }
      const permIds = new Set((body.permissions || []).map((p) => Number(p.id)));
      const newRole = {
        id: nextIds.role++,
        name: String(body.name).trim(),
        description: body.description || '',
        active: body.active !== undefined ? Boolean(body.active) : true,
        permissions: permissions.filter((p) => permIds.has(p.id)),
      };
      roles.push(newRole);
      return ok(res, newRole, 'Success');
    }
    if (method === 'PUT' && relPath === '/auth/roles') {
      if (!hasAuthority(authCtx, 'ROLES_UPDATE')) return err(res, 403, 1403, 'Forbidden');
      const body = parseJson();
      const role = roles.find((r) => r.id === Number(body?.id));
      if (!role) return err(res, 404, 1013, 'Role not found');
      if (body.name) role.name = String(body.name).trim();
      if (body.description !== undefined) role.description = body.description;
      if (body.active !== undefined) role.active = Boolean(body.active);
      if (Array.isArray(body.permissions)) {
        const permIds = new Set(body.permissions.map((p) => Number(p.id)));
        role.permissions = permissions.filter((p) => permIds.has(p.id));
      }
      for (const u of users.values()) {
        if (u.roleId === role.id) u.sessionEpoch += 1;
      }
      return ok(res, role, 'Success');
    }
    if (method === 'DELETE' && /^\/auth\/roles\/(\d+)$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'ROLES_DELETE')) return err(res, 403, 1403, 'Forbidden');
      const rid = Number(relPath.split('/').pop());
      const idx = roles.findIndex((r) => r.id === rid);
      if (idx < 0) return err(res, 404, 1013, 'Role not found');
      if ([...users.values()].some((u) => u.roleId === rid)) {
        return err(res, 409, 1409, 'Role is assigned to users');
      }
      roles.splice(idx, 1);
      return ok(res, null, 'Success');
    }

    if (method === 'GET' && relPath === '/auth/permissions/list') {
      if (!hasAuthority(authCtx, 'PERMISSIONS_GET_LIST')) return err(res, 403, 1403, 'Forbidden');
      return ok(res, permissions);
    }
    if (method === 'GET' && /^\/auth\/permissions\/(\d+)$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'PERMISSIONS_GET_DETAIL')) return err(res, 403, 1403, 'Forbidden');
      const pid = Number(relPath.split('/').pop());
      const p = permissions.find((x) => x.id === pid);
      return p ? ok(res, p) : err(res, 404, 1014, 'Permission not found');
    }
    if (method === 'POST' && relPath === '/auth/permissions') {
      if (!hasAuthority(authCtx, 'PERMISSIONS_CREATE')) return err(res, 403, 1403, 'Forbidden');
      const body = parseJson();
      if (body?.roleIds != null && !hasAuthority(authCtx, 'ROLES_UPDATE')) return err(res, 403, 1403, 'Forbidden');
      if (!body?.code || !body?.name || !body?.apiPath || !body?.method || !body?.module) {
        return err(res, 400, 1400, 'Thiếu thông tin permission');
      }
      if (permissions.some((x) => x.code === body.code)) return err(res, 400, 1016, 'Permission code exists');
      const perm = {
        id: nextIds.perm++,
        code: body.code,
        name: body.name,
        apiPath: body.apiPath,
        method: body.method,
        module: body.module,
      };
      permissions.push(perm);
      if (Array.isArray(body.roleIds)) {
        const affectedRoleIds = new Set(body.roleIds.map(Number));
        for (const r of roles) {
          if (affectedRoleIds.has(r.id)) {
            r.permissions.push(perm);
            for (const u of users.values()) {
              if (u.roleId === r.id) u.sessionEpoch += 1;
            }
          }
        }
      }
      return ok(res, perm, 'Success');
    }
    if (method === 'PUT' && relPath === '/auth/permissions') {
      if (!hasAuthority(authCtx, 'PERMISSIONS_UPDATE') || !hasAuthority(authCtx, 'ROLES_UPDATE')) {
        return err(res, 403, 1403, 'Forbidden');
      }
      const body = parseJson();
      const perm = permissions.find((x) => x.id === Number(body?.id));
      if (!perm) return err(res, 404, 1014, 'Permission not found');
      if (body.code) perm.code = body.code;
      if (body.name) perm.name = body.name;
      if (body.apiPath) perm.apiPath = body.apiPath;
      if (body.method) perm.method = body.method;
      if (body.module) perm.module = body.module;
      const touchedRoles = new Set();
      if (Array.isArray(body.roleIds)) {
        const targetIds = new Set(body.roleIds.map(Number));
        for (const r of roles) {
          const had = r.permissions.some((p) => p.id === perm.id);
          const shouldHave = targetIds.has(r.id);
          if (had && !shouldHave) {
            r.permissions = r.permissions.filter((p) => p.id !== perm.id);
            touchedRoles.add(r.id);
          } else if (!had && shouldHave) {
            r.permissions.push(perm);
            touchedRoles.add(r.id);
          } else if (shouldHave) {
            touchedRoles.add(r.id);
          }
        }
      } else {
        for (const r of roles) {
          if (r.permissions.some((p) => p.id === perm.id)) touchedRoles.add(r.id);
        }
      }
      for (const u of users.values()) {
        if (touchedRoles.has(u.roleId)) u.sessionEpoch += 1;
      }
      return ok(res, perm, 'Success');
    }
    if (method === 'DELETE' && /^\/auth\/permissions\/(\d+)$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'PERMISSIONS_DELETE') || !hasAuthority(authCtx, 'ROLES_UPDATE')) {
        return err(res, 403, 1403, 'Forbidden');
      }
      const pid = Number(relPath.split('/').pop());
      const idx = permissions.findIndex((x) => x.id === pid);
      if (idx < 0) return err(res, 404, 1014, 'Permission not found');
      permissions.splice(idx, 1);
      for (const r of roles) {
        if (r.permissions.some((p) => p.id === pid)) {
          r.permissions = r.permissions.filter((p) => p.id !== pid);
          for (const u of users.values()) {
            if (u.roleId === r.id) u.sessionEpoch += 1;
          }
        }
      }
      return ok(res, null, 'Success');
    }

    if (method === 'GET' && relPath === '/auth/reviews/high-rating') {
      return ok(res, reviews.filter((r) => r.rating >= 4 && (!r.moderationStatus || r.moderationStatus === 'APPROVED')));
    }

    if (method === 'GET' && relPath === '/auth/reviews/list') {
      if (!hasAuthority(authCtx, 'REVIEWS_GET_LIST')) return err(res, 403, 1403, 'Forbidden');
      const grouped = tours.map((t) => ({
        tourId: t.id,
        tourTitle: t.tourTitle,
        reviews: reviews.filter((r) => r.tourId === t.id),
      }));
      return ok(res, grouped);
    }

    if (method === 'GET' && /^\/auth\/reviews\/tour\/(\d+)$/.test(relPath)) {
      const tid = Number(relPath.split('/').pop());
      return ok(res, reviews.filter((r) => r.tourId === tid && (!r.moderationStatus || r.moderationStatus === 'APPROVED')));
    }

    function checkUserReviewEligibility(userId, tourId) {
      return [...bookings.values()].some((b) => {
        if (b.userId !== userId || b.status !== 'CONFIRMED') return false;
        const inv = invoices.get(b.id);
        if (!inv || inv.status !== 'PAID') return false;
        const hasActiveChange = [...changeRequests.values()].some(
          (c) => c.booking_id === b.id && ['PENDING', 'SUPPORT_REQUIRED'].includes(c.status),
        );
        if (hasActiveChange) return false;
        const dep = departures.find((d) => d.id === b.tourDepartureId);
        if (!dep || dep.tourId !== tourId || !dep.completedAt) return false;
        return (b.customers || []).some((c) => {
          const att = dep.attendance?.get(c.id);
          return att && (att.status === 'RETURNED' || att.status === 'SEPARATED');
        });
      });
    }

    if (method === 'GET' && relPath === '/auth/reviews/eligibility') {
      const tid = Number(urlObj.searchParams.get('tourId'));
      if (!tid || tid < 1) return err(res, 400, 1400, 'Mã tour không hợp lệ');
      const already = reviews.some((r) => r.userId === authCtx.user.id && r.tourId === tid);
      if (already) {
        return ok(res, { eligible: false, message: 'Bạn đã đánh giá tour này' });
      }
      const eligible = checkUserReviewEligibility(authCtx.user.id, tid);
      return ok(res, {
        eligible,
        message: eligible
          ? 'Bạn có thể đánh giá tour đã hoàn tất; mỗi tài khoản một đánh giá cho mỗi tour.'
          : 'Chỉ tài khoản có booking đã thanh toán được xác minh và có hành khách được xác nhận trở về sau khi điều hành chốt chuyến mới được đánh giá tour này.',
      });
    }

    if (method === 'POST' && relPath === '/auth/reviews') {
      const body = parseJson();
      if (!body || !body.tourId || !body.content || body.rating === undefined || body.rating === null) {
        return err(res, 400, 1400, 'Thiếu thông tin đánh giá');
      }
      const ratingNum = Number(body.rating);
      if (!Number.isInteger(ratingNum) || ratingNum < 1 || ratingNum > 5) {
        return err(res, 400, 1400, 'Điểm đánh giá phải từ 1 đến 5');
      }
      const tid = Number(body.tourId);
      if (!checkUserReviewEligibility(authCtx.user.id, tid)) {
        return err(res, 403, 1403, 'Bạn chưa đủ điều kiện đánh giá tour này');
      }
      if (reviews.some((r) => r.userId === authCtx.user.id && r.tourId === tid)) {
        return err(res, 409, 1409, 'Bạn đã đánh giá tour này');
      }
      const review = {
        id: nextIds.review++,
        tourId: tid,
        userId: authCtx.user.id,
        username: authCtx.user.username,
        content: String(body.content).trim(),
        rating: Number(body.rating),
        createdAt: new Date().toISOString(),
        moderationStatus: 'PENDING',
      };
      reviews.unshift(review);
      return ok(res, review, 'Review created');
    }


    if (method === 'PATCH' && /^\/auth\/reviews\/\d+\/moderation$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'SGU_SUPER_ADMIN')) return err(res, 403, 1403, 'Forbidden');
      const input = parseJson();
      if (!['APPROVED', 'HIDDEN'].includes(input?.status)) return err(res, 400, 1400, 'Trạng thái không hợp lệ');
      const id = Number(relPath.split('/')[3]);
      const review = reviews.find(item => item.id === id);
      if (!review) return err(res, 404, 1404, 'Không tìm thấy đánh giá');
      if (review.moderationStatus === input.status) return ok(res, null);
      if ((review.moderationStatus ?? 'APPROVED') !== input.expectedStatus)
        return err(res, 409, 1409, 'Đánh giá vừa được cập nhật');
      review.moderationStatus = input.status;
      const approved = input.status === 'APPROVED';
      broadcastToRoom(`tour_${review.tourId}`, approved ? 'new_review' : 'review_hidden',
        approved ? review : { id: review.id, tourId: review.tourId });
      return ok(res, null);
    }

    // ==================== CATALOG & SEARCH & FILE ====================
    if (method === 'GET' && relPath === '/tour/locations/all') return ok(res, locations);
    if (method === 'GET' && relPath === '/tour/locations/departures') return ok(res, locations.filter((l) => l.type === 'DEPARTURE'));
    if (method === 'GET' && relPath === '/tour/locations/destinations') return ok(res, locations.filter((l) => l.type === 'DESTINATION'));
    if (method === 'GET' && relPath === '/tour/locations/destinations/attractive') return ok(res, locations.filter((l) => l.type === 'DESTINATION'));
    if (method === 'POST' && relPath === '/tour/locations') {
      if (!hasAuthority(authCtx, 'LOCATIONS_CREATE')) return err(res, 403, 1403, 'Forbidden');
      const { fields, files } = parseMultipartSimple(rawBody, req.headers['content-type']);
      if (!fields.city || !['DEPARTURE', 'DESTINATION'].includes(fields.type)) {
        return err(res, 400, 1400, 'Thiếu thông tin địa điểm');
      }
      if (files.length > 0) {
        const imgErr = validateImageFiles(files);
        if (imgErr) return err(res, 400, 1400, imgErr);
      }
      const loc = {
        id: nextIds.location++,
        locationName: fields.city.trim(),
        type: fields.type,
        region: fields.region || 'NORTH',
        imageUrl: files[0] ? `https://mock.local/loc-${files[0].filename}` : null,
      };
      locations.push(loc);
      return ok(res, loc);
    }
    if (method === 'GET' && relPath === '/tour/vehicles/list') return ok(res, vehicles);
    if (method === 'POST' && relPath === '/tour/vehicles') {
      if (!hasAuthority(authCtx, 'VEHICLES_CREATE')) return err(res, 403, 1403, 'Forbidden');
      const body = parseJson();
      if (!body?.id || !body?.vehicleType || body.capacity === undefined || Number(body.capacity) < 1) {
        return err(res, 400, 1400, 'Thông tin phương tiện không hợp lệ');
      }
      const v = { id: String(body.id).trim(), name: body.vehicleType, capacity: Number(body.capacity) };
      vehicles.push(v);
      return ok(res, v);
    }

    if (method === 'GET' && relPath === '/tour/advice/locations') {
      return ok(res, locations.map((l) => ({ id: l.id, name: l.locationName, type: l.type })));
    }
    if (method === 'POST' && relPath === '/tour/advice/search') {
      if (rawBody.length > 16 * 1024) {
        return err(res, 413, 1413, 'Yêu cầu tìm tour quá lớn.');
      }
      const body = parseJson();
      if (!body || typeof body !== 'object') return err(res, 400, 1400, 'Dữ liệu tìm tour không đúng hợp đồng.');
      const allowed = ['criteria', 'page', 'size'];
      const criteriaFields = ['region', 'destinationId', 'originId', 'maxBudgetVnd', 'budgetScope',
        'departureFrom', 'departureTo', 'party', 'searchMode'];
      const { criteria, page = 0, size = 5 } = body;
      if (Array.isArray(body) || Object.keys(body).some((key) => !allowed.includes(key))
          || !criteria || typeof criteria !== 'object' || Array.isArray(criteria)
          || Object.keys(criteria).some((key) => !criteriaFields.includes(key))
          || !Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 5) {
        return sendJson(res, 400, {
          code: 1400, message: 'Dữ liệu tìm tour không đúng hợp đồng.',
          error: { type: 'INVALID_REQUEST', retryable: false },
        });
      }
      const matched = tours.filter((tour) => (!criteria.destinationId || tour.destinationLocationId === criteria.destinationId)
        && (!criteria.originId || tour.departureLocationId === criteria.originId)
        && (criteria.maxBudgetVnd == null || tour.basePrice <= criteria.maxBudgetVnd));
      const checkedAt = new Date().toISOString();
      const cards = matched.slice(page * size, (page + 1) * size).map((tour) => ({
        tourId: tour.id, tourProgram: tour.tourProgram, title: tour.tourTitle,
        destinationName: tour.destinationLocationName, region: criteria.region ?? null, durationDays: tour.duration,
        imageUrl: tour.imageIds?.[0] ?? null, detailPath: `/tours/detail/${tour.id}`,
        price: { amountVnd: tour.basePrice, currency: 'VND', basis: criteria.budgetScope ?? 'PER_ADULT',
          isEstimate: true, singleSupplementIncluded: false, checkedAt },
        availability: { status: 'NO_FUTURE_DEPARTURE', departureId: null, departureAt: null, availableSeats: null, checkedAt },
      }));
      return ok(res, { tours: cards, page, size, searchSummary: { returnedCount: cards.length,
        matchingCatalogCount: matched.length, matchingBookableCount: 0, hasMore: (page + 1) * size < matched.length,
        dataAsOf: checkedAt } });
    }

    if (method === 'GET' && relPath === '/pricing/prices') {
      if (!hasAuthority(authCtx, 'PRICE_GET_LIST')) return err(res, 403, 1403, 'Forbidden');
      return ok(res, prices);
    }
    if (method === 'GET' && /^\/pricing\/prices\/(\d+)$/.test(relPath)) {
      const pid = Number(relPath.split('/').pop());
      const p = prices.find((x) => x.id === pid);
      return p ? ok(res, p) : err(res, 404, 1013, 'Price not found');
    }
    if (method === 'POST' && relPath === '/pricing/prices/batch') {
      const body = parseJson();
      const ids = Array.isArray(body?.ids) ? body.ids.map(Number) : [];
      return ok(res, prices.filter((p) => ids.includes(p.id)));
    }
    if (method === 'POST' && relPath === '/pricing/prices') {
      if (!hasAuthority(authCtx, 'PRICE_CREATE')) return err(res, 403, 1403, 'Forbidden');
      const body = parseJson();
      const price = {
        id: nextIds.price++,
        adultPrice: Number(body.adultPrice),
        childPrice: Number(body.childPrice),
        toddlerPrice: Number(body.toddlerPrice),
        infantPrice: Number(body.infantPrice),
        singleSupplementPrice: Number(body.singleSupplementPrice || 0),
      };
      prices.push(price);
      return ok(res, price, 'Created price');
    }

    if (method === 'GET' && relPath === '/tour/tours/list') return ok(res, tours);
    if (method === 'GET' && relPath === '/tour/tours/random-3') return ok(res, tours.slice(0, 3));
    if (method === 'GET' && relPath === '/tour/tours/search') {
      const dest = (urlObj.searchParams.get('dest') || '').toLowerCase();
      const title = (urlObj.searchParams.get('title') || '').toLowerCase();
      const minP = Number(urlObj.searchParams.get('minP') || 0);
      const maxP = Number(urlObj.searchParams.get('maxP') || Number.MAX_SAFE_INTEGER);
      const filtered = tours.filter((t) => {
        if (dest && !t.destinationLocationName.toLowerCase().includes(dest)) return false;
        if (title && !t.tourTitle.toLowerCase().includes(title)) return false;
        if (t.basePrice < minP || t.basePrice > maxP) return false;
        return true;
      });
      return ok(res, { content: filtered, totalElements: filtered.length, number: 0, size: 10 });
    }
    if (method === 'GET' && /^\/tour\/tours\/(\d+)$/.test(relPath)) {
      const tid = Number(relPath.split('/').pop());
      const t = tours.find((x) => x.id === tid);
      return t ? ok(res, t) : err(res, 404, 1013, 'Tour not found');
    }
    if (method === 'POST' && relPath === '/tour/tours') {
      if (!hasAuthority(authCtx, 'TOURS_CREATE')) return err(res, 403, 1403, 'Forbidden');
      const { fields, files } = parseMultipartSimple(rawBody, req.headers['content-type']);
      if (!fields.tourTitle || !fields.tourProgram) return err(res, 400, 1400, 'Thiếu thông tin tour');
      if (files.length > 0) {
        const imgErr = validateImageFiles(files);
        if (imgErr) return err(res, 400, 1400, imgErr);
      }
      const depLoc = locations.find((l) => l.id === Number(fields.departureLocationId)) || locations[0];
      const destLoc = locations.find((l) => l.id === Number(fields.destinationLocationId)) || locations[1];
      const tid = nextIds.tour++;
      const tour = {
        id: tid,
        tourProgram: fields.tourProgram,
        tourTitle: fields.tourTitle,
        description: fields.description || '',
        duration: Number(fields.duration || 1),
        departureLocationId: depLoc.id,
        destinationLocationId: destLoc.id,
        departureLocationName: depLoc.locationName,
        destinationLocationName: destLoc.locationName,
        basePrice: Number(fields.basePrice || 0),
        vehicleId: fields.vehicleId || 'VH-OTO-29',
        tourPriceId: Number(fields.tourPriceId || 1),
        imageUploadStatus: 'COMPLETE',
        images: files.map((f, i) => {
          const fname = `tour-${tid}-${i + 1}-${f.filename || 'img.jpg'}`;
          uploadedFiles.set(fname, { data: f.data, contentType: f.contentType, size: f.size });
          return { id: i + 1, url: `https://mock.local/${fname}` };
        }),
      };
      tours.push(tour);
      return ok(res, tour, 'Created tour');
    }
    if (method === 'POST' && /^\/tour\/tours\/(\d+)\/images$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'TOURS_UPDATE')) return err(res, 403, 1403, 'Forbidden');
      const tid = Number(relPath.split('/')[3]);
      const t = tours.find((x) => x.id === tid);
      if (!t) return err(res, 404, 1013, 'Tour not found');
      const { files } = parseMultipartSimple(rawBody, req.headers['content-type']);
      const imgErr = validateImageFiles(files);
      if (imgErr) return err(res, 400, 1400, imgErr);
      for (const f of files) {
        const idx = t.images.length + 1;
        const fname = `tour-${tid}-${idx}-${f.filename || 'img.jpg'}`;
        uploadedFiles.set(fname, { data: f.data, contentType: f.contentType, size: f.size });
        t.images.push({ id: idx, url: `https://mock.local/${fname}` });
      }
      t.imageUploadStatus = 'COMPLETE';
      return ok(res, t, 'Uploaded tour images');
    }
    if (method === 'DELETE' && /^\/tour\/tours\/(\d+)$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'TOURS_DELETE')) return err(res, 403, 1403, 'Forbidden');
      const tid = Number(relPath.split('/').pop());
      const idx = tours.findIndex((x) => x.id === tid);
      if (idx < 0) return err(res, 404, 1013, 'Tour not found');
      tours.splice(idx, 1);
      return ok(res, null, 'Deleted');
    }

    if (method === 'GET' && /^\/tour\/itineraries\/tour\/(\d+)$/.test(relPath)) {
      const tid = Number(relPath.split('/').pop());
      return ok(res, itineraries.filter((it) => it.tourId === tid));
    }
    if (method === 'POST' && relPath === '/tour/itineraries') {
      if (!hasAuthority(authCtx, 'TOURS_UPDATE', 'TOURS_CREATE')) return err(res, 403, 1403, 'Forbidden');
      const body = parseJson();
      const it = {
        id: nextIds.itinerary++,
        tourId: Number(body.tourId),
        dayNumber: Number(body.dayNumber || 1),
        title: body.title,
        description: body.description || '',
        meal: body.meal || '',
      };
      itineraries.push(it);
      return ok(res, it, 'Created itinerary');
    }

    if (method === 'GET' && (relPath === '/search/tours' || relPath === '/search/tours/search')) {
      const dest = (urlObj.searchParams.get('destinationLocation') || '').toLowerCase();
      const list = tours.filter((t) => !dest || t.destinationLocationName.toLowerCase().includes(dest));
      return ok(res, { content: list, totalElements: list.length, number: 0, size: 10 });
    }

    // Special precedence route: POST /api/v1/tour/departures/{id}/confirm-departure -> order-service!
    if (method === 'POST' && /^\/tour\/departures\/(\d+)\/confirm-departure$/.test(relPath)) {
      const depId = Number(relPath.split('/')[3]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      if (!isAdmin(authCtx) && d.guideAccountId !== authCtx.user.id) {
        return err(res, 403, 1403, 'Forbidden');
      }
      if (d.actualDepartureAt) return ok(res, computeManifest(d));
      const body = parseJson() || {};
      const now = new Date();
      const depMs = Date.parse(d.departureDate);
      const retMs = Date.parse(d.returnDate);
      if ((d.operationalStatus !== 'OPEN' && d.operationalStatus !== 'REPLACEMENT_ONLY') || d.completedAt || now.getTime() < depMs) {
        return err(res, 409, 1409, 'Chỉ xác nhận xuất phát cho chuyến đang mở đã đến giờ khởi hành.');
      }
      const late = Boolean(body.actualDepartureAt) || now.getTime() >= depMs + 15 * 60_000 || now.getTime() >= retMs;
      const reason = body.reason ? String(body.reason).trim() : '';
      if (late && (!body.actualDepartureAt || !reason)) {
        return err(res, 409, 1409, 'Nhập giờ xuất phát thực tế và lý do xác nhận muộn.');
      }
      const recorded = body.actualDepartureAt || now.toISOString().slice(0, 19);
      d.actualDepartureAt = recorded;
      d.confirmedBy = authCtx.user.id;
      recordAudit({
        actorId: authCtx.user.id,
        actionType: 'DEPARTURE_CONFIRMED',
        targetType: 'DEPARTURE',
        targetId: d.id,
        targetLabel: d.tourCode,
        summary: 'Xác nhận xuất phát',
        reason: reason || null,
        beforeState: { status: 'OVERDUE_UNCONFIRMED' },
        afterState: { status: now.getTime() >= retMs ? 'AWAITING_CLOSEOUT' : 'IN_PROGRESS', actualDepartureAt: recorded },
      });
      return ok(res, computeManifest(d));
    }

    // Tour Departures
    if (method === 'GET' && relPath === '/tour/tour-departures/list') return ok(res, departures.map(serializeDeparture));
    if (method === 'GET' && relPath === '/tour/tour-departures/upcoming') {
      const nowMs = Date.now();
      const horizonMs = nowMs + 7 * 86400_000;
      const items = departures
        .filter((d) => d.operationalStatus === 'OPEN' && Date.parse(d.departureDate) >= nowMs && Date.parse(d.departureDate) <= horizonMs)
        .map(serializeDeparture);
      return ok(res, { items, hasNext: false });
    }
    if (method === 'GET' && /^\/tour\/tour-departures\/tour\/(\d+)$/.test(relPath)) {
      const tid = Number(relPath.split('/').pop());
      return ok(res, departures.filter((d) => d.tourId === tid && d.operationalStatus === 'OPEN').map(serializeDeparture));
    }
    if (method === 'GET' && /^\/tour\/tour-departures\/tour\/(\d+)\/all$/.test(relPath)) {
      const tid = Number(relPath.split('/').slice(-2, -1)[0]);
      return ok(res, departures.filter((d) => d.tourId === tid).map(serializeDeparture));
    }
    if (method === 'GET' && /^\/tour\/tour-departures\/(\d+)\/capacity\/?$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'TOUR_DEPARTURES_UPDATE', 'SHOP_CHANGE_CREATE')) {
        return err(res, 403, 1403, 'Forbidden');
      }
      const depId = Number(relPath.split('/')[3]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      return ok(res, {
        departureId: d.id,
        version: d.version,
        capacity: d.capacity,
        availableSeats: d.availableSeats,
        occupied: d.capacity - d.availableSeats,
        issues: [],
      });
    }
    if (method === 'GET' && /^\/tour\/tour-departures\/(\d+)$/.test(relPath)) {
      const depId = Number(relPath.split('/').pop());
      const d = departures.find((x) => x.id === depId);
      return d ? ok(res, serializeDeparture(d)) : err(res, 404, 1404, 'Not found');
    }
    if (method === 'POST' && relPath === '/tour/tour-departures') {
      if (!hasAuthority(authCtx, 'TOUR_DEPARTURES_UPDATE', 'TOUR_DEPARTURES_CREATE', 'TOURS_CREATE')) {
        return err(res, 403, 1403, 'Forbidden');
      }
      const body = parseJson();
      if (!body || body.availableSeats != null) return err(res, 400, 1400, 'Nhập tổng sức chứa, không gửi số chỗ còn lại');
      const cap = Number(body.capacity);
      if (!Number.isInteger(cap) || cap < 1 || cap > 32767) {
        return err(res, 400, 1400, 'Tổng sức chứa phải từ 1 đến 32767 người');
      }
      const depMs = Date.parse(body.departureDate);
      const retMs = Date.parse(body.returnDate);
      if (Number.isNaN(depMs) || Number.isNaN(retMs) || depMs <= Date.now() || retMs <= depMs) {
        return err(res, 400, 1400, 'Ngày đi phải ở tương lai và ngày về phải sau ngày đi');
      }
      const tour = tours.find((t) => t.id === Number(body.tourId));
      if (!tour) return err(res, 404, 1013, 'Tour not found');
      if (departures.some((x) => x.tourId === tour.id && x.departureDate === body.departureDate)) {
        return err(res, 409, 1409, 'Tour đã có lịch khởi hành vào thời điểm này');
      }
      const requestedVehId = body.vehicleId && String(body.vehicleId).trim() ? String(body.vehicleId).trim() : null;
      let operatingVehicleId = tour.vehicleId;
      if (requestedVehId) {
        const veh = vehicles.find((v) => v.id === requestedVehId && v.capacity > 0);
        if (!veh) return err(res, 409, 1409, 'Chọn xe có sức chứa đã được cấu hình.');
        operatingVehicleId = veh.id;
      }
      const id = nextIds.departure++;
      const d = {
        id,
        tourId: tour.id,
        tourCode: `${tour.tourProgram}-${String(id).padStart(3, '0')}-${operatingVehicleId || tour.vehicleId}`,
        departureDate: body.departureDate,
        returnDate: body.returnDate,
        capacity: cap,
        availableSeats: cap,
        operationalStatus: 'DRAFT',
        operatingVehicleId,
        version: 1,
        meetingPoints: [],
        guideAccountId: null,
        actualDepartureAt: null,
        confirmedBy: null,
        completedAt: null,
        completedBy: null,
        closeoutNote: null,
        outcome: null,
        attendance: new Map(),
        checkpoints: new Map(),
        report: null,
      };
      departures.push(d);
      return ok(res, serializeDeparture(d), 'Created Successfully');
    }
    if (method === 'PUT' && /^\/tour\/tour-departures\/(\d+)\/vehicle$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'TOUR_DEPARTURES_UPDATE')) return err(res, 403, 1403, 'Forbidden');
      const depId = Number(relPath.split('/')[3]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      if (!['OPEN', 'DRAFT', 'REPLACEMENT_ONLY'].includes(d.operationalStatus) || Date.parse(d.returnDate) <= Date.now()) {
        return err(res, 409, 1409, 'Không thể đổi xe của lịch đã kết thúc hoặc đang xử lý sự cố.');
      }
      const body = parseJson() || {};
      const nextVehId = body.vehicleId && String(body.vehicleId).trim() ? String(body.vehicleId).trim() : null;
      if (nextVehId !== null) {
        const veh = vehicles.find((v) => v.id === nextVehId && v.capacity > 0);
        if (!veh) return err(res, 409, 1409, 'Chọn xe có sức chứa đã được cấu hình.');
      }
      const prev = d.operatingVehicleId;
      d.operatingVehicleId = nextVehId;
      recordAudit({
        actorId: authCtx.user.id,
        actionType: 'VEHICLE_ASSIGNED',
        targetType: 'DEPARTURE',
        targetId: d.id,
        targetLabel: d.tourCode,
        summary: nextVehId ? 'Phân công xe phục vụ chuyến' : 'Gỡ xe khỏi chuyến',
        beforeState: { operatingVehicleId: prev },
        afterState: { operatingVehicleId: nextVehId },
      });
      return ok(res, serializeDeparture(d));
    }
    if (method === 'POST' && /^\/tour\/tour-departures\/(\d+)\/open$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'TOUR_DEPARTURES_UPDATE')) return err(res, 403, 1403, 'Forbidden');
      const depId = Number(relPath.split('/')[3]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      if (d.operationalStatus === 'OPEN') return ok(res, serializeDeparture(d));
      if (d.operationalStatus !== 'DRAFT' || Date.parse(d.departureDate) <= Date.now()) {
        return err(res, 409, 1409, 'Chỉ mở bán lịch nháp chưa đến giờ khởi hành.');
      }
      const hasValidMp = d.meetingPoints.some((mp) => mp.address && mp.address.trim() && mp.arrivalTime);
      if (!hasValidMp) {
        return err(res, 409, 1409, 'Cần ít nhất một điểm tập trung có địa chỉ và giờ có mặt trước khi mở bán.');
      }
      d.operationalStatus = 'OPEN';
      return ok(res, serializeDeparture(d));
    }

    // Meeting Points
    if (method === 'GET' && /^\/tour\/tour-departures\/(\d+)\/meeting-point$/.test(relPath)) {
      const depId = Number(relPath.split('/')[3]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return ok(res, null);
      return ok(res, d.meetingPoints[0] ? serializeMeetingPoint(d.meetingPoints[0]) : null);
    }
    if (method === 'GET' && /^\/tour\/tour-departures\/(\d+)\/meeting-point\/options$/.test(relPath)) {
      const depId = Number(relPath.split('/')[3]);
      const d = departures.find((x) => x.id === depId);
      return ok(res, d ? d.meetingPoints.map(serializeMeetingPoint) : []);
    }
    if (method === 'PUT' && /^\/tour\/tour-departures\/(\d+)\/meeting-point$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'TOUR_DEPARTURES_UPDATE')) return err(res, 403, 1403, 'Forbidden');
      const depId = Number(relPath.split('/')[3]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      const body = parseJson();
      if (!body?.address || !String(body.address).trim() || !body?.arrivalTime) {
        return err(res, 400, 1400, 'Vui lòng nhập địa chỉ và giờ có mặt');
      }
      if (body.directionsUrl && !/^https:\/\/.+/i.test(String(body.directionsUrl).trim())) {
        return err(res, 400, 1400, 'Liên kết chỉ đường phải dùng HTTPS');
      }
      const addr = String(body.address).trim();
      const rest = d.meetingPoints.slice(1);
      if (rest.some((p) => p.address.toLowerCase() === addr.toLowerCase() && p.arrivalTime === body.arrivalTime)) {
        return err(res, 400, 1400, 'Điểm tập trung bị trùng địa chỉ và giờ có mặt.');
      }
      const existingFirst = d.meetingPoints[0];
      const sameAsFirst =
        existingFirst &&
        existingFirst.address === addr &&
        (existingFirst.landmark || null) === (body.landmark || null) &&
        existingFirst.arrivalTime === body.arrivalTime &&
        (existingFirst.directionsUrl || null) === (body.directionsUrl || null);
      const mp = {
        address: addr,
        landmark: body.landmark || null,
        arrivalTime: body.arrivalTime,
        directionsUrl: body.directionsUrl || null,
        revisionKey: sameAsFirst ? existingFirst.revisionKey : crypto.randomUUID(),
      };
      if (d.meetingPoints.length === 0) d.meetingPoints.push(mp);
      else d.meetingPoints[0] = mp;
      return ok(res, serializeMeetingPoint(d.meetingPoints[0]));
    }
    if (method === 'PUT' && /^\/tour\/tour-departures\/(\d+)\/meeting-point\/options$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'TOUR_DEPARTURES_UPDATE')) return err(res, 403, 1403, 'Forbidden');
      const depId = Number(relPath.split('/')[3]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      const body = parseJson();
      if (!Array.isArray(body)) return err(res, 400, 1400, 'Expected array');
      if (body.length > 3) {
        return err(res, 400, 1400, 'Mỗi chuyến nhận tối đa ba điểm tập trung.');
      }
      const nextPoints = [];
      for (const item of body) {
        if (!item?.address || !String(item.address).trim() || !item?.arrivalTime) {
          return err(res, 400, 1400, 'Vui lòng nhập địa chỉ và giờ có mặt cho mọi điểm tập trung.');
        }
        if (item.directionsUrl && !/^https:\/\/.+/i.test(String(item.directionsUrl).trim())) {
          return err(res, 400, 1400, 'Liên kết chỉ đường phải dùng HTTPS');
        }
        const addr = String(item.address).trim();
        if (nextPoints.some((p) => p.address.toLowerCase() === addr.toLowerCase() && p.arrivalTime === item.arrivalTime)) {
          return err(res, 400, 1400, 'Điểm tập trung bị trùng địa chỉ và giờ có mặt.');
        }
        const matchedOld = d.meetingPoints.find(
          (old) =>
            old.address === addr &&
            (old.landmark || null) === (item.landmark || null) &&
            old.arrivalTime === item.arrivalTime &&
            (old.directionsUrl || null) === (item.directionsUrl || null),
        );
        nextPoints.push({
          address: addr,
          landmark: item.landmark || null,
          arrivalTime: item.arrivalTime,
          directionsUrl: item.directionsUrl || null,
          revisionKey: matchedOld ? matchedOld.revisionKey : crypto.randomUUID(),
        });
      }
      if (nextPoints.length === 0 && d.operationalStatus === 'OPEN') {
        return err(res, 409, 1409, 'Không thể xóa hết điểm tập trung của chuyến đang mở bán');
      }
      d.meetingPoints = nextPoints;
      return ok(res, d.meetingPoints.map(serializeMeetingPoint));
    }

    // File service (unwrapped responses!)
    if (method === 'GET' && relPath === '/file/media/tour-orphans') {
      if (!hasAuthority(authCtx, 'TOURS_UPDATE', 'TOURS_DELETE')) return err(res, 403, 1403, 'Forbidden');
      sendJson(res, 200, {
        content: orphanFiles,
        totalElements: orphanFiles.length,
        totalPages: 1,
        number: Number(urlObj.searchParams.get('page') || 0),
        size: 20,
      });
      return;
    }
    if (method === 'DELETE' && /^\/file\/media\/tour-orphans\/([^/]+)$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'TOURS_DELETE')) return err(res, 403, 1403, 'Forbidden');
      const fid = relPath.split('/').pop();
      const idx = orphanFiles.findIndex((f) => f.id === fid);
      if (idx < 0) return err(res, 404, 1012, 'Detached image not found');
      orphanFiles.splice(idx, 1);
      res.writeHead(204, { 'Access-Control-Allow-Origin': '*' });
      res.end();
      return;
    }
    if (method === 'GET' && relPath === '/file/media/tours') {
      sendJson(res, 200, tours.map((t) => ({ tourId: t.id, urls: t.images.map((i) => i.url) })));
      return;
    }
    if (method === 'POST' && /^\/file\/media\/uploadAvt\/([^/]+)$/.test(relPath)) {
      const ownerId = relPath.split('/').pop();
      if (!hasAuthority(authCtx, 'USERS_UPDATE') && String(authCtx.user.id) !== ownerId) {
        return err(res, 403, 1403, 'Forbidden');
      }
      const { files } = parseMultipartSimple(rawBody, req.headers['content-type']);
      const imgErr = validateImageFiles(files, { maxBytes: 2 * 1024 * 1024 });
      if (imgErr) return err(res, 400, 1400, imgErr);
      const f = files[0];
      const fname = `avt-${ownerId}-${Date.now()}-${f.filename || 'avatar.jpg'}`;
      uploadedFiles.set(fname, { data: f.data, contentType: f.contentType, size: f.size });
      const url = `http://127.0.0.1:${server.address().port}/api/v1/file/media/download/${fname}`;
      ownerFiles.set(ownerId, { url, contentType: f.contentType, size: f.size });
      const u = users.get(Number(ownerId));
      if (u) u.avatarUrl = url;
      sendJson(res, 200, { originalFileName: f.filename || 'avatar.jpg', url });
      return;
    }
    if (method === 'POST' && relPath === '/file/media/upload/location') {
      if (!hasAuthority(authCtx, 'LOCATIONS_CREATE', 'LOCATIONS_UPDATE')) {
        return err(res, 403, 1403, 'Forbidden');
      }
      const { files } = parseMultipartSimple(rawBody, req.headers['content-type']);
      const imgErr = validateImageFiles(files);
      if (imgErr) return err(res, 400, 1400, imgErr);
      const f = files[0];
      const locId = urlObj.searchParams.get('locationId');
      const fname = `loc-${locId || 'new'}-${Date.now()}-${f.filename || 'location.jpg'}`;
      uploadedFiles.set(fname, { data: f.data, contentType: f.contentType, size: f.size });
      const url = `http://127.0.0.1:${server.address().port}/api/v1/file/media/download/${fname}`;
      if (locId) {
        const loc = locations.find((l) => l.id === Number(locId));
        if (loc) loc.imageUrl = url;
      }
      sendJson(res, 200, { originalFileName: f.filename || 'location.jpg', url });
      return;
    }
    if (method === 'GET' && /^\/file\/owner\/([^/]+)$/.test(relPath)) {
      const ownerId = relPath.split('/').pop();
      const info = ownerFiles.get(ownerId);
      if (!info) return err(res, 404, 1012, 'File not found');
      sendJson(res, 200, info);
      return;
    }
    if (method === 'GET' && /^\/file\/media\/download\/([^/]+)$/.test(relPath)) {
      const fileName = decodeURIComponent(relPath.split('/').pop());
      const entry = uploadedFiles.get(fileName);
      if (!entry) return err(res, 404, 1012, 'File not found');
      res.writeHead(200, {
        'Content-Type': entry.contentType || 'application/octet-stream',
        'Access-Control-Allow-Origin': '*',
      });
      res.end(entry.data);
      return;
    }

    // ==================== BOOKING & PICKUP ====================
    if (method === 'POST' && relPath === '/booking/book/create') {
      const body = parseJson();
      if (!body) return err(res, 400, 1400, 'Invalid JSON');
      if (String(body.userId) !== String(authCtx.user.id)) {
        return err(res, 403, 1403, 'User ID mismatch');
      }
      if (body.clientKey) {
        const existing = [...bookings.values()].find((b) => b.userId === authCtx.user.id && b.clientKey === body.clientKey);
        if (existing) return ok(res, serializeBooking(existing), 'Created successfully');
      }
      const dep = departures.find((d) => d.id === Number(body.tourDepartureId));
      if (!dep || dep.operationalStatus !== 'OPEN') {
        return err(res, 409, 1409, 'Lịch khởi hành không khả dụng');
      }
      const list = Array.isArray(body.listOfCustomers) ? body.listOfCustomers : [];
      if (list.length === 0) return err(res, 400, 1400, 'Cần ít nhất một hành khách');
      if (dep.availableSeats < list.length) return err(res, 409, 1409, 'Không đủ chỗ trống');

      const tour = tours.find((t) => t.id === dep.tourId);
      const price = prices.find((p) => p.id === tour?.tourPriceId) || prices[0];
      const nameRx = /^[\p{L}\p{M}]+(?: +[\p{L}\p{M}]+)*$/u;
      let totalPrice = 0;
      const customers = [];
      for (const c of list) {
        if (!c.fullName || !nameRx.test(c.fullName.trim())) {
          return err(res, 400, 1400, 'Họ tên hành khách chỉ gồm chữ và khoảng trắng');
        }
        if (!['male', 'female'].includes(String(c.gender || '').toLowerCase())) {
          return err(res, 400, 1400, 'Giới tính phải là Male hoặc Female');
        }
        if (!isValidVietnamAddressFormat(c.address)) {
          return err(res, 400, 1400, 'Địa chỉ hành khách không hợp lệ theo danh mục Việt Nam');
        }
        const age = parseAgeYears(c.birthdate);
        if (age === null || age < 0) return err(res, 400, 1400, 'Ngày sinh không hợp lệ');
        if (age < 18 && (!c.guardianName || !nameRx.test(c.guardianName.trim()) || !/^0[0-9]{9,10}$/.test(c.guardianPhone || ''))) {
          return err(res, 400, 1400, 'Hành khách dưới 18 tuổi cần người giám hộ hợp lệ');
        }
        const paxPrice = age >= 12 ? price.adultPrice : age >= 5 ? price.childPrice : age >= 2 ? price.toddlerPrice : price.infantPrice;
        totalPrice += paxPrice;
        customers.push({
          id: nextIds.customer++,
          fullName: c.fullName.trim(),
          birthdate: c.birthdate,
          address: c.address,
          gender: c.gender,
          guardianName: c.guardianName || null,
          guardianPhone: c.guardianPhone || null,
        });
      }

      const serializedPoints = dep.meetingPoints.map(serializeMeetingPoint);
      let chosenPoint = null;
      if (serializedPoints.length > 0) {
        if (!body.pickupConfirmationKey) {
          return err(res, 400, 1400, 'Cần xác nhận điểm tập trung');
        }
        chosenPoint = serializedPoints.find((p) => p.confirmationKey === body.pickupConfirmationKey);
        if (!chosenPoint) return err(res, 409, 1409, 'Điểm tập trung đã thay đổi, vui lòng chọn lại');
      }

      dep.availableSeats -= customers.length;
      const bid = nextIds.booking++;
      const booking = {
        id: bid,
        userId: authCtx.user.id,
        tourDepartureId: dep.id,
        tourId: dep.tourId,
        clientKey: body.clientKey || null,
        status: 'PENDING_PAYMENT',
        reservationStatus: 'HELD',
        totalPrice,
        unitPrices: {
          ADULT: String(price.adultPrice),
          CHILD: String(price.childPrice),
          TODDLER: String(price.toddlerPrice),
          INFANT: String(price.infantPrice),
        },
        numberOfPeople: customers.length,
        customers,
        pickupConfirmationKey: chosenPoint ? chosenPoint.confirmationKey : null,
        pickupSnapshot: chosenPoint,
        pickupStatus: chosenPoint ? 'CONFIRMED' : 'MISSING',
        createdAt: new Date().toISOString().slice(0, 19),
      };
      bookings.set(bid, booking);
      deliveries.set(bid, [
        { id: nextIds.delivery++, bookingId: bid, templateCode: 'BOOKING_CREATED', status: 'SENT', recipient: authCtx.user.email },
      ]);
      return ok(res, serializeBooking(booking), 'Created successfully');
    }

    if (method === 'GET' && /^\/booking\/book\/(\d+)$/.test(relPath)) {
      const bid = Number(relPath.split('/').pop());
      const b = bookings.get(bid);
      if (!b) return err(res, 404, 1012, 'Booking not found');
      if (b.userId !== authCtx.user.id && !isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      return ok(res, serializeBooking(b));
    }

    if (method === 'GET' && relPath === '/booking/book/history') {
      const own = [...bookings.values()].filter((b) => b.userId === authCtx.user.id);
      const items = own.map((b) => {
        const dep = departures.find((d) => d.id === b.tourDepartureId);
        const tour = tours.find((t) => t.id === (dep?.tourId || b.tourId));
        const inv = invoices.get(b.id);
        return {
          booking: serializeBooking(b),
          tourCode: dep?.tourCode || null,
          tourTitle: tour?.tourTitle || null,
          departureDate: dep?.departureDate || null,
          returnDate: dep?.returnDate || null,
          invoiceStatus: inv?.status || null,
          totalAmount: b.totalPrice,
        };
      });
      return ok(res, { items, hasNext: false });
    }

    if (method === 'GET' && relPath === '/booking/book/attempt') {
      const key = urlObj.searchParams.get('key');
      const b = [...bookings.values()].find((x) => x.userId === authCtx.user.id && x.clientKey === key);
      return b ? ok(res, serializeBooking(b)) : err(res, 404, 1012, 'Not found');
    }

    if (method === 'DELETE' && /^\/booking\/book\/(\d+)$/.test(relPath)) {
      const bid = Number(relPath.split('/').pop());
      const b = bookings.get(bid);
      if (!b) return err(res, 404, 1012, 'Booking not found');
      if (b.userId !== authCtx.user.id && !isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      if (b.status === 'CONFIRMED') return err(res, 409, 1409, 'Không thể hủy đơn đã thanh toán');
      if (b.status !== 'CANCELLED') {
        b.status = 'CANCELLED';
        b.reservationStatus = 'CANCELLED';
        const dep = departures.find((d) => d.id === b.tourDepartureId);
        if (dep) dep.availableSeats += b.numberOfPeople;
      }
      return ok(res, serializeBooking(b), 'Delete booking successfully');
    }

    if (method === 'GET' && relPath === '/booking/advice/mine') {
      const items = [...bookings.values()]
        .filter((b) => b.userId === authCtx.user.id)
        .map((b) => ({ bookingId: b.id, state: b.reservationStatus }));
      return ok(res, { bookings: items });
    }

    if (method === 'GET' && /^\/booking\/book\/(\d+)\/pickup$/.test(relPath)) {
      const bid = Number(relPath.split('/')[3]);
      const b = bookings.get(bid);
      if (!b) return err(res, 404, 1012, 'Booking not found');
      if (b.userId !== authCtx.user.id) return err(res, 403, 1403, 'Forbidden');
      const dep = departures.find((d) => d.id === b.tourDepartureId);
      return ok(res, computePickupChoices(b, dep, false));
    }

    if (method === 'PUT' && /^\/booking\/book\/(\d+)\/pickup$/.test(relPath)) {
      const bid = Number(relPath.split('/')[3]);
      const b = bookings.get(bid);
      if (!b) return err(res, 404, 1012, 'Booking not found');
      if (b.userId !== authCtx.user.id) return err(res, 403, 1403, 'Forbidden');
      const paid = b.status === 'CONFIRMED' && invoices.get(b.id)?.status === 'PAID';
      if (!paid) return err(res, 409, 1409, 'Chỉ chọn điểm đón cho đơn đã thanh toán.');
      const dep = departures.find((d) => d.id === b.tourDepartureId);
      if (!dep || (!['OPEN', 'REPLACEMENT_ONLY'].includes(dep.operationalStatus)) || Date.now() >= Date.parse(dep.departureDate)) {
        return err(res, 409, 1409, 'Đã hết thời gian chọn điểm đón.');
      }
      const body = parseJson();
      if (!body?.confirmationKey || !/^[a-f0-9]{64}$/.test(String(body.confirmationKey))) {
        return err(res, 400, 1400, 'Mã xác nhận điểm đón không hợp lệ');
      }
      const serialized = dep.meetingPoints.map(serializeMeetingPoint);
      const match = serialized.find((p) => p.confirmationKey === body.confirmationKey);
      if (!match) return err(res, 409, 1409, 'Danh sách điểm đón đã thay đổi. Vui lòng tải lại.');
      b.pickupConfirmationKey = match.confirmationKey;
      b.pickupSnapshot = match;
      const list = deliveries.get(b.id) || [];
      list.push({ id: nextIds.delivery++, bookingId: b.id, templateCode: 'PICKUP_CONFIRMED', status: 'SENT', recipient: users.get(b.userId)?.email });
      deliveries.set(b.id, list);
      return ok(res, computePickupChoices(b, dep, false));
    }

    if (method === 'GET' && /^\/booking\/book\/(\d+)\/pickup\/admin$/.test(relPath)) {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      const bid = Number(relPath.split('/')[3]);
      const b = bookings.get(bid);
      if (!b) return err(res, 404, 1012, 'Booking not found');
      if (b.status !== 'CONFIRMED') return err(res, 409, 1409, 'Chỉ xem điểm đón thay khách cho đơn đã thanh toán');
      const dep = departures.find((d) => d.id === b.tourDepartureId);
      return ok(res, computePickupChoices(b, dep, true));
    }

    if (method === 'PUT' && /^\/booking\/book\/(\d+)\/pickup\/admin$/.test(relPath)) {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      const bid = Number(relPath.split('/')[3]);
      const b = bookings.get(bid);
      if (!b) return err(res, 404, 1012, 'Booking not found');
      if (b.status !== 'CONFIRMED') return err(res, 409, 1409, 'Chỉ gán điểm đón cho đơn đã thanh toán');
      const body = parseJson();
      if (!body?.confirmationKey || !body?.reason || !String(body.reason).trim()) {
        return err(res, 400, 1400, 'Cần confirmationKey và lý do');
      }
      const dep = departures.find((d) => d.id === b.tourDepartureId);
      const serialized = dep.meetingPoints.map(serializeMeetingPoint);
      const match = serialized.find((p) => p.confirmationKey === body.confirmationKey);
      if (!match) return err(res, 409, 1409, 'Điểm tập trung không hợp lệ');
      const prev = b.pickupConfirmationKey;
      b.pickupConfirmationKey = match.confirmationKey;
      b.pickupSnapshot = match;
      recordAudit({
        actorId: authCtx.user.id,
        actionType: 'PICKUP_ASSIGNED_BY_ADMIN',
        targetType: 'BOOKING',
        targetId: bid,
        targetLabel: `#${bid}`,
        summary: 'Admin gán điểm tập trung',
        reason: String(body.reason).trim(),
        beforeState: { confirmationKey: prev },
        afterState: { confirmationKey: match.confirmationKey },
      });
      return ok(res, computePickupChoices(b, dep, true));
    }

    // ==================== VNPAY, MOMO, RECONCILIATION, INVOICE ====================
    if (method === 'GET' && /^\/payment\/vnpay\/bookings\/(\d+)\/quote$/.test(relPath)) {
      const bid = Number(relPath.split('/')[4]);
      const b = bookings.get(bid);
      if (!b) return err(res, 404, 1012, 'Booking not found');
      return ok(res, {
        amount: String(b.totalPrice),
        unitPrices: b.unitPrices || { ADULT: String(b.totalPrice) },
        singleSupplementPrice: '0',
      });
    }

    if (method === 'POST' && relPath === '/payment/vnpay/bookings') {
      const body = parseJson();
      const b = bookings.get(Number(body?.bookingId));
      if (!b || b.userId !== authCtx.user.id) {
        sendText(res, 404, 'Booking not found');
        return;
      }
      if (body?.expectedAmount && String(body.expectedAmount) !== String(b.totalPrice)) {
        sendText(res, 409, 'Amount mismatch');
        return;
      }
      const txnRef = `VNP${b.id}T${Date.now()}`;
      const createDate = formatVietnamVnpayTimestamp();
      const amount100 = String(b.totalPrice * 100);
      vnpayTxns.set(txnRef, {
        txnRef,
        bookingId: b.id,
        accountId: authCtx.user.id,
        amountVnd: b.totalPrice,
        status: 'PENDING',
        createdAt: createDate,
      });
      const qsParams = {
        vnp_Version: '2.1.0',
        vnp_Command: 'pay',
        vnp_TmnCode: vnpayTmnCode,
        vnp_Amount: amount100,
        vnp_CurrCode: 'VND',
        vnp_TxnRef: txnRef,
        vnp_OrderInfo: `Thanh toan booking ${b.id}`,
        vnp_OrderType: 'other',
        vnp_Locale: 'vn',
        vnp_ReturnUrl: 'http://localhost/payment/vnpay/callback',
        vnp_IpAddr: '127.0.0.1',
        vnp_CreateDate: createDate,
      };
      qsParams.vnp_SecureHash = signVnpayParams(qsParams, vnpayHashSecret);
      const payUrl = `https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?${new URLSearchParams(qsParams).toString()}`;
      sendText(res, 200, payUrl);
      return;
    }

    const handleVnPayCallback = (isIpn) => {
      const fields = Object.fromEntries(urlObj.searchParams.entries());
      if (!verifyVnpayParams(fields, vnpayHashSecret) || fields.vnp_TmnCode !== vnpayTmnCode) {
        if (isIpn) return sendJson(res, 200, { RspCode: '97', Message: 'Chữ ký VNPay không hợp lệ' });
        return err(res, 400, 1400, 'Chữ ký VNPay không hợp lệ');
      }
      const txn = vnpayTxns.get(fields.vnp_TxnRef);
      if (!txn) {
        if (isIpn) return sendJson(res, 200, { RspCode: '01', Message: 'Không tìm thấy giao dịch' });
        return err(res, 404, 1404, 'Không tìm thấy giao dịch');
      }
      if (Number(fields.vnp_Amount) !== txn.amountVnd * 100) {
        if (isIpn) return sendJson(res, 200, { RspCode: '04', Message: 'Số tiền giao dịch không khớp' });
        return err(res, 400, 1400, 'Số tiền giao dịch không khớp');
      }
      if (txn.status === 'PAID') {
        if (isIpn) return sendJson(res, 200, { RspCode: '02', Message: 'Order already confirmed' });
        return ok(res, { status: 'paid', alreadyProcessed: true, bookingId: txn.bookingId });
      }
      const b = bookings.get(txn.bookingId);
      txn.status = 'PAID';
      b.status = 'CONFIRMED';
      b.reservationStatus = 'PAID';
      const invId = nextIds.invoice++;
      invoices.set(b.id, {
        id: invId,
        bookingId: b.id,
        accountId: b.userId,
        totalAmount: txn.amountVnd,
        status: 'PAID',
        txnRef: txn.txnRef,
        createdAt: new Date().toISOString(),
      });
      const list = deliveries.get(b.id) || [];
      list.push({ id: nextIds.delivery++, bookingId: b.id, templateCode: 'PAYMENT_RECEIPT', status: 'SENT', recipient: users.get(b.userId)?.email });
      deliveries.set(b.id, list);
      if (isIpn) return sendJson(res, 200, { RspCode: '00', Message: 'Confirm Success' });
      return ok(res, { status: 'paid', alreadyProcessed: false, bookingId: txn.bookingId });
    };

    if (method === 'GET' && relPath === '/payment/vnpay/ipn') return handleVnPayCallback(true);
    if (method === 'GET' && relPath === '/payment/vnpay/bookings/return') return handleVnPayCallback(false);

    if (method === 'GET' && /^\/payment\/momo\/bookings\/(\d+)\/quote$/.test(relPath)) {
      const bid = Number(relPath.split('/')[4]);
      const b = bookings.get(bid);
      if (!b) return err(res, 404, 1012, 'Not found');
      return ok(res, {
        amount: String(b.totalPrice),
        unitPrices: b.unitPrices || { ADULT: String(b.totalPrice) },
        singleSupplementPrice: '0',
      });
    }
    if (method === 'POST' && relPath === '/payment/momo/bookings') {
      sendText(res, 503, 'MoMo chưa được cấu hình; vui lòng cấu hình tài khoản test MoMo');
      return;
    }

    if (method === 'GET' && relPath === '/payment/reconciliation') {
      if (!hasAuthority(authCtx, 'RECONCILIATION_READ')) return err(res, 403, 1403, 'Forbidden');
      const view = (urlObj.searchParams.get('view') || 'ACTIONABLE').toUpperCase();
      const txnRefFilter = urlObj.searchParams.get('txnRef');
      const bookingIdFilter = urlObj.searchParams.get('bookingId') ? Number(urlObj.searchParams.get('bookingId')) : null;
      if (view === 'ALL' && !txnRefFilter && !bookingIdFilter) {
        return err(res, 400, 1400, 'view=ALL requires txnRef or bookingId');
      }
      const items = [...reconciliations.values()].filter((r) => {
        if (txnRefFilter && r.txnRef !== txnRefFilter) return false;
        if (bookingIdFilter && Number(r.bookingId) !== bookingIdFilter) return false;
        if (view === 'ACTIONABLE') return r.status !== 'RESOLVED';
        if (view === 'HISTORY') return r.status === 'RESOLVED';
        return true;
      });
      return ok(res, { items, hasNext: false, total: items.length });
    }
    if (method === 'GET' && /^\/payment\/reconciliation\/([^/]+)\/history$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'RECONCILIATION_HISTORY')) return err(res, 403, 1403, 'Forbidden');
      const txnRef = relPath.split('/')[3];
      return ok(res, reconciliations.get(txnRef)?.history || []);
    }
    if (method === 'POST' && /^\/payment\/reconciliation\/([^/]+)\/resolve$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'RECONCILIATION_RESOLVE')) return err(res, 403, 1403, 'Forbidden');
      const txnRef = relPath.split('/')[3];
      const body = parseJson();
      const validActions = ['UNPAID_CONFIRMED', 'PAYMENT_FOUND', 'REFUND_RECORDED'];
      if (!body || !validActions.includes(body.action) || body.confirmed !== true || !body.note || !body.reference || Number(body.amountVnd) <= 0) {
        return err(res, 400, 1400, 'Thông tin quyết định đối soát không hợp lệ');
      }
      const existing = reconciliations.get(txnRef);
      const history = existing?.history ? [...existing.history] : [];
      history.unshift({
        event: 'RESOLVED',
        action: body.action,
        amountVnd: Number(body.amountVnd),
        reference: body.reference,
        note: body.note,
        resolvedBy: authCtx.user.id,
        createdAt: new Date().toISOString(),
      });
      const rec = {
        ...(existing || {}),
        txnRef,
        txn_ref: txnRef,
        status: 'RESOLVED',
        decision: body,
        resolvedBy: authCtx.user.id,
        history,
      };
      reconciliations.set(txnRef, rec);
      return ok(res, { txn_ref: txnRef, txnRef, status: 'RESOLVED' });
    }

    if (method === 'GET' && /^\/invoice\/direct\/booking\/(\d+)$/.test(relPath)) {
      const bid = Number(relPath.split('/').pop());
      const inv = invoices.get(bid);
      if (!inv) return err(res, 404, 1404, 'Invoice not found');
      if (!isAdmin(authCtx) && inv.accountId !== authCtx.user.id) return err(res, 403, 1403, 'Forbidden');
      return ok(res, inv);
    }
    if (method === 'GET' && relPath === '/invoice/direct/all') {
      const mine = urlObj.searchParams.get('mine') === 'true';
      const items = [...invoices.values()].filter((i) => (mine ? i.accountId === authCtx.user.id : hasAuthority(authCtx, 'INVOICES_GET_ALL') || i.accountId === authCtx.user.id));
      return ok(res, items);
    }
    if (method === 'GET' && /^\/invoice\/direct\/(\d+)$/.test(relPath)) {
      const iid = Number(relPath.split('/').pop());
      const inv = [...invoices.values()].find((i) => i.id === iid);
      if (!inv) return err(res, 404, 1404, 'Invoice not found');
      if (!hasAuthority(authCtx, 'INVOICES_GET_DETAIL') && inv.accountId !== authCtx.user.id) {
        return err(res, 403, 1403, 'Forbidden');
      }
      return ok(res, inv);
    }
    if (method === 'POST' && relPath === '/invoice/direct/create') {
      if (!hasAuthority(authCtx, 'INVOICES_CREATE')) return err(res, 403, 1403, 'Forbidden');
      const body = parseJson();
      const bid = Number(body?.bookingRequest?.bookingId || body?.bookingId);
      const b = bookings.get(bid);
      if (!b) return err(res, 404, 1404, 'Booking not found');
      if (invoices.get(b.id)?.status === 'PAID') {
        return err(res, 409, 1409, 'Booking already paid');
      }
      b.status = 'CONFIRMED';
      b.reservationStatus = 'PAID';
      const inv = {
        id: nextIds.invoice++,
        bookingId: b.id,
        accountId: b.userId,
        totalAmount: b.totalPrice,
        status: 'PAID',
        txnRef: `DIRECT-${b.id}-${Date.now()}`,
        createdAt: new Date().toISOString(),
      };
      invoices.set(b.id, inv);
      return ok(res, inv, 'Created successfully');
    }

    // ==================== OPERATIONS PHASE 1/2 & CHANGES & AUDIT ====================
    if (method === 'GET' && /^\/booking\/operations\/deliveries\/(\d+)$/.test(relPath)) {
      const bid = Number(relPath.split('/').pop());
      return ok(res, deliveries.get(bid) || []);
    }
    if (method === 'POST' && /^\/booking\/operations\/deliveries\/(\d+)\/(\d+)\/retry$/.test(relPath)) {
      return ok(res, true);
    }
    if (method === 'GET' && relPath === '/booking/book/all') {
      const depFilter = urlObj.searchParams.get('departureId');
      const mine = urlObj.searchParams.get('mine') === 'true';
      const items = [...bookings.values()].filter((b) => {
        if (mine && b.userId !== authCtx.user.id) return false;
        if (!mine && !isAdmin(authCtx) && b.userId !== authCtx.user.id) return false;
        if (depFilter && b.tourDepartureId !== Number(depFilter)) return false;
        return true;
      }).map(serializeBooking);
      return ok(res, items);
    }
    if (method === 'POST' && /^\/booking\/book\/departures\/(\d+)\/pickup-announcements$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'TOUR_DEPARTURES_UPDATE')) return err(res, 403, 1403, 'Forbidden');
      const depId = Number(relPath.split('/')[4]);
      const dep = departures.find((d) => d.id === depId);
      if (!dep) return err(res, 404, 1404, 'Not found');
      if (dep.operationalStatus !== 'OPEN' || Date.parse(dep.departureDate) <= Date.now() || dep.meetingPoints.length === 0) {
        return err(res, 409, 1409, 'Cần chuyến chưa khởi hành và có ít nhất một điểm đón.');
      }
      const affected = [...bookings.values()].filter(
        (b) => b.tourDepartureId === depId && b.status === 'CONFIRMED' && invoices.get(b.id)?.status === 'PAID',
      );
      let withoutEmail = 0;
      let queued = 0;
      for (const b of affected) {
        const u = users.get(b.userId);
        if (!u?.email) withoutEmail += 1;
        else {
          queued += 1;
          const list = deliveries.get(b.id) || [];
          list.push({ id: nextIds.delivery++, bookingId: b.id, templateCode: 'PICKUP_ANNOUNCEMENT', status: 'SENT', recipient: u.email });
          deliveries.set(b.id, list);
        }
      }
      return ok(res, { queued, alreadyQueued: 0, withoutEmail });
    }
    if (method === 'GET' && /^\/booking\/operations\/invoice-transactions\/(\d+)$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'INVOICES_GET_ALL')) return err(res, 403, 1403, 'Forbidden');
      const bid = Number(relPath.split('/').pop());
      const inv = invoices.get(bid);
      return ok(res, inv ? [{ invoiceId: inv.id, bookingId: bid, status: inv.status, amount: inv.totalAmount, txnRef: inv.txnRef, reference: inv.txnRef, createdAt: inv.createdAt }] : []);
    }
    if (method === 'POST' && relPath === '/booking/operations/integrity/rescan') {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      return ok(res, { checkedAt: new Date().toISOString().slice(0, 19), items: [] });
    }
    if (method === 'GET' && relPath === '/booking/operations/departures/alerts') {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      const page = Number(urlObj.searchParams.get('page') || 0);
      const size = Number(urlObj.searchParams.get('size') || 20);
      const bookingIdParam = urlObj.searchParams.get('bookingId');
      const bookingIdFilter = bookingIdParam !== null && bookingIdParam !== '' ? Number(bookingIdParam) : null;
      const dayFilter = urlObj.searchParams.get('day') || null;
      const allItems = computeAlerts({ bookingId: bookingIdFilter, day: dayFilter });
      const start = Math.min(page * size, allItems.length);
      const end = Math.min(start + size, allItems.length);
      return ok(res, { items: allItems.slice(start, end), total: allItems.length, hasNext: end < allItems.length });
    }
    if (method === 'GET' && relPath === '/booking/operations/departures/assigned') {
      const ids = departures.filter((d) => d.guideAccountId === authCtx.user.id).map((d) => d.id);
      return ok(res, ids);
    }
    if (method === 'GET' && /^\/booking\/operations\/departures\/(\d+)\/manifest$/.test(relPath)) {
      const depId = Number(relPath.split('/')[4]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      if (!isAdmin(authCtx) && d.guideAccountId !== authCtx.user.id) return err(res, 403, 1403, 'Forbidden');
      return ok(res, computeManifest(d));
    }
    if (method === 'PUT' && /^\/booking\/operations\/departures\/(\d+)\/manifest\/guide$/.test(relPath)) {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      const depId = Number(relPath.split('/')[4]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      const body = parseJson() || {};
      if (body.accountId === null || body.accountId === undefined) {
        const prev = d.guideAccountId;
        d.guideAccountId = null;
        recordAudit({
          actorId: authCtx.user.id,
          actionType: 'GUIDE_UNASSIGNED',
          targetType: 'DEPARTURE',
          targetId: d.id,
          targetLabel: d.tourCode,
          summary: 'Gỡ phân công hướng dẫn viên',
          beforeState: prev ? { guideAccountId: prev } : {},
          afterState: {},
        });
        return ok(res, computeManifest(d));
      }
      const guide = users.get(Number(body.accountId));
      const guideRole = guide ? roles.find((r) => r.id === guide.roleId) : null;
      if (!guide || guide.status !== 'ACTIVE' || !guideRole?.permissions?.some((p) => p.code === 'TOUR_GUIDE_OPERATE')) {
        return err(res, 400, 1400, 'Tài khoản không phải hướng dẫn viên hợp lệ');
      }
      const dStart = Date.parse(d.departureDate);
      const dEnd = Date.parse(d.returnDate);
      const conflictDep = departures.find((other) => {
        if (other.id === d.id || other.guideAccountId !== guide.id || other.completedAt || other.operationalStatus === 'CANCELLED') {
          return false;
        }
        const oStart = Date.parse(other.departureDate);
        const oEnd = Date.parse(other.returnDate);
        return dStart < oEnd && dEnd > oStart;
      });
      if (conflictDep && (!body.forceOverride || !body.reason || !String(body.reason).trim())) {
        return err(res, 409, 1409, `GUIDE_SCHEDULE_CONFLICT: Trùng lịch #${conflictDep.id}`);
      }
      const prev = d.guideAccountId;
      d.guideAccountId = guide.id;
      recordAudit({
        actorId: authCtx.user.id,
        actionType: conflictDep ? 'GUIDE_CONFLICT_OVERRIDDEN' : 'GUIDE_ASSIGNED',
        targetType: 'DEPARTURE',
        targetId: d.id,
        targetLabel: d.tourCode,
        summary: 'Phân công hướng dẫn viên',
        reason: body.reason || null,
        beforeState: { guideAccountId: prev },
        afterState: { guideAccountId: guide.id },
      });
      return ok(res, computeManifest(d));
    }
    if (method === 'GET' && /^\/booking\/operations\/departures\/(\d+)\/manifest\/guide-conflicts$/.test(relPath)) {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      const depId = Number(relPath.split('/')[4]);
      const target = departures.find((x) => x.id === depId);
      if (!target) return err(res, 404, 1404, 'Not found');
      const ids = urlObj.searchParams.getAll('guideIds').flatMap((v) => v.split(',')).map(Number);
      if (ids.length > 30 || ids.some((id) => !Number.isInteger(id) || id < 1)) {
        return err(res, 400, 1400, 'Chọn tối đa 30 hướng dẫn viên.');
      }
      const tStart = Date.parse(target.departureDate);
      const tEnd = Date.parse(target.returnDate);
      const result = {};
      for (const gid of ids) {
        const conflict = departures.find((other) => {
          if (other.id === target.id || other.guideAccountId !== gid || other.completedAt || other.operationalStatus === 'CANCELLED') {
            return false;
          }
          return tStart < Date.parse(other.returnDate) && tEnd > Date.parse(other.departureDate);
        });
        if (conflict) result[String(gid)] = conflict.id;
      }
      return ok(res, result);
    }
    if (method === 'GET' && /^\/booking\/operations\/departures\/(\d+)\/manifest\/contacts$/.test(relPath)) {
      const depId = Number(relPath.split('/')[4]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      if (!isAdmin(authCtx) && d.guideAccountId !== authCtx.user.id) return err(res, 403, 1403, 'Forbidden');
      const m = computeManifest(d);
      const contacts = {};
      for (const pax of m.passengers) {
        const u = users.get(pax.accountId);
        if (u?.phone) contacts[String(pax.accountId)] = u.phone;
      }
      return ok(res, contacts);
    }
    if (method === 'GET' && /^\/booking\/operations\/departures\/(\d+)\/manifest\/report$/.test(relPath)) {
      const depId = Number(relPath.split('/')[4]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      if (!isAdmin(authCtx) && d.guideAccountId !== authCtx.user.id) return err(res, 403, 1403, 'Forbidden');
      return ok(res, d.report || null);
    }
    if (method === 'PUT' && /^\/booking\/operations\/departures\/(\d+)\/manifest\/passengers\/(\d+)$/.test(relPath)) {
      const parts = relPath.split('/');
      const depId = Number(parts[4]);
      const custId = Number(parts[7]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      if (!isAdmin(authCtx) && d.guideAccountId !== authCtx.user.id) return err(res, 403, 1403, 'Forbidden');
      const current = computeManifest(d);
      if (['COMPLETED', 'CANCELLED', 'INCIDENT', 'OVERDUE_UNCONFIRMED', 'SCHEDULED'].includes(current.phase)) {
        return err(res, 409, 1409, 'Chuyến chưa mở điểm danh hoặc đã khóa vận hành.');
      }
      const passenger = current.passengers.find((p) => p.customerId === custId);
      if (!passenger) return err(res, 404, 1404, 'Hành khách không thuộc đơn đã thanh toán của chuyến.');
      const body = parseJson();
      const st = body?.status;
      if (!st) return err(res, 409, 1409, 'Chọn trạng thái điểm danh.');
      const note = body?.note ? String(body.note).trim() : '';
      if ((st === 'SEPARATED' || st === 'UNVERIFIED_RETURN') && !note) {
        return err(res, 409, 1409, 'Cần ghi lý do và cách xử lý ngoại lệ.');
      }
      if (d.report && ['SUBMITTED', 'APPROVED'].includes(d.report.status)) {
        return err(res, 409, 1409, 'Báo cáo đang chờ duyệt hoặc đã duyệt.');
      }
      const admin = isAdmin(authCtx);
      const afterDeparture = current.phase !== 'BOARDING';
      let valid = false;
      if (st === 'BOARDED') {
        valid = passenger.status === 'EXPECTED' || admin;
      } else if (st === 'NO_SHOW') {
        valid = afterDeparture && (passenger.status === 'EXPECTED' || admin);
      } else if (['RETURNED', 'SEPARATED', 'UNVERIFIED_RETURN'].includes(st)) {
        valid = afterDeparture && (
          passenger.status === 'BOARDED' ||
          (admin && ['RETURNED', 'SEPARATED', 'UNVERIFIED_RETURN'].includes(passenger.status))
        );
      }
      if (!valid) {
        return err(res, 409, 1409, 'Không thể cập nhật hành khách sang trạng thái đã chọn.');
      }
      d.attendance.set(custId, { status: st, note: note || null });
      return ok(res, computeManifest(d));
    }
    if (method === 'GET' && /^\/booking\/operations\/departures\/(\d+)\/manifest\/itinerary$/.test(relPath)) {
      const depId = Number(relPath.split('/')[4]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      const tourIts = itineraries.filter((it) => it.tourId === d.tourId);
      const list = tourIts.map((it) => {
        const cp = d.checkpoints.get(it.id) || { status: 'NOT_STARTED', actualTime: null, note: null };
        return { id: it.id, day: it.dayNumber, title: it.title, ...cp };
      });
      return ok(res, list);
    }
    if (method === 'PATCH' && /^\/booking\/operations\/departures\/(\d+)\/manifest\/itinerary\/(\d+)$/.test(relPath)) {
      const parts = relPath.split('/');
      const depId = Number(parts[4]);
      const itId = Number(parts[7]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      if (!isAdmin(authCtx) && d.guideAccountId !== authCtx.user.id) return err(res, 403, 1403, 'Forbidden');
      const body = parseJson();
      d.checkpoints.set(itId, { status: body.status, actualTime: new Date().toISOString(), note: body.note || null });
      const tourIts = itineraries.filter((it) => it.tourId === d.tourId);
      return ok(res, tourIts.map((it) => ({ id: it.id, day: it.dayNumber, title: it.title, ...(d.checkpoints.get(it.id) || { status: 'NOT_STARTED' }) })));
    }
    if (method === 'PUT' && /^\/booking\/operations\/departures\/(\d+)\/manifest\/report$/.test(relPath)) {
      const depId = Number(relPath.split('/')[4]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      if (!isAdmin(authCtx) && d.guideAccountId !== authCtx.user.id) return err(res, 403, 1403, 'Forbidden');
      const current = computeManifest(d);
      if (current.phase !== 'IN_PROGRESS' && current.phase !== 'AWAITING_CLOSEOUT') {
        return err(res, 409, 1409, 'Chỉ lập báo cáo khi chuyến đang đi hoặc chờ chốt.');
      }
      const body = parseJson();
      if (!body?.summary || !String(body.summary).trim()) {
        return err(res, 400, 1400, 'Cần tóm tắt báo cáo chuyến.');
      }
      const submit = Boolean(body.submit);
      const handover = body.handoverNote ? String(body.handoverNote).trim() : '';
      const allTerminal = current.passengers.every((p) => !['EXPECTED', 'BOARDED'].includes(p.status));
      if (submit && (current.phase !== 'AWAITING_CLOSEOUT' || !allTerminal || !handover)) {
        return err(res, 409, 1409, 'Cần qua giờ về, xử lý xong danh sách khách và ghi nội dung bàn giao trước khi nộp.');
      }
      d.report = {
        guideId: authCtx.user.id,
        status: submit ? 'SUBMITTED' : 'DRAFT',
        summary: String(body.summary).trim(),
        incidentNote: body.incidentNote || null,
        handoverNote: handover || null,
        submittedAt: submit ? new Date().toISOString() : null,
      };
      return ok(res, d.report);
    }
    if (method === 'POST' && /^\/booking\/operations\/departures\/(\d+)\/manifest\/report\/review$/.test(relPath)) {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      const depId = Number(relPath.split('/')[4]);
      const d = departures.find((x) => x.id === depId);
      if (!d || !d.report) return err(res, 404, 1404, 'Report not found');
      const body = parseJson();
      d.report.status = body.approve ? 'APPROVED' : 'REVISION_REQUESTED';
      d.report.reviewedBy = authCtx.user.id;
      d.report.reviewedAt = new Date().toISOString();
      d.report.adminComment = body.comment || null;
      return ok(res, d.report);
    }
    if (method === 'PUT' && /^\/booking\/operations\/departures\/(\d+)\/manifest\/completion$/.test(relPath)) {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      const depId = Number(relPath.split('/')[4]);
      const d = departures.find((x) => x.id === depId);
      if (!d) return err(res, 404, 1404, 'Not found');
      const body = parseJson();
      if (!body?.note || !String(body.note).trim()) return err(res, 400, 1400, 'Thiếu ghi chú đóng chuyến');
      const current = computeManifest(d);
      const allTerminal = current.passengers.every((p) => !['EXPECTED', 'BOARDED'].includes(p.status));
      if (current.phase !== 'AWAITING_CLOSEOUT' || !allTerminal) {
        return err(res, 409, 1409, 'Chỉ chốt sau giờ về và khi đã xử lý toàn bộ danh sách hành khách.');
      }
      if ((!d.report || d.report.status !== 'APPROVED') && !body.override) {
        return err(res, 409, 1409, 'Cần báo cáo đã duyệt hoặc ghi rõ lý do chốt ngoại lệ.');
      }
      d.completedAt = new Date().toISOString();
      d.completedBy = authCtx.user.id;
      d.closeoutNote = body.note.trim();
      d.outcome = 'COMPLETED';
      return ok(res, computeManifest(d));
    }

    if (method === 'GET' && relPath === '/booking/operations/integrity') {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      return ok(res, { checkedAt: new Date().toISOString().slice(0, 19), items: [] });
    }
    if (method === 'GET' && relPath === '/booking/operations/report') {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      return ok(res, { bookingsCount: bookings.size, confirmedCount: [...bookings.values()].filter((b) => b.status === 'CONFIRMED').length });
    }

    // Booking changes (customer reschedule, shop incident, customer respond, review, refund, activate)
    if (method === 'GET' && relPath === '/booking/changes/eligible') {
      const cutoffMs = Date.now() + 72 * 3600_000;
      const eligible = [];
      for (const b of bookings.values()) {
        if (b.userId !== authCtx.user.id || b.status !== 'CONFIRMED') continue;
        if (invoices.get(b.id)?.status !== 'PAID') continue;
        const hasActive = [...changeRequests.values()].some(
          (c) => c.booking_id === b.id && ['PENDING', 'SUPPORT_REQUIRED'].includes(c.status),
        );
        if (hasActive) continue;
        const dep = departures.find((d) => d.id === b.tourDepartureId);
        if (!dep || dep.operationalStatus !== 'OPEN' || Date.parse(dep.departureDate) < cutoffMs) continue;
        const tour = tours.find((t) => t.id === dep.tourId);
        eligible.push({
          id: b.id,
          tour_departure_id: dep.id,
          departure_date: dep.departureDate,
          tour_title: tour?.tourTitle || 'Tour',
        });
      }
      return ok(res, eligible);
    }

    if (method === 'GET' && relPath === '/booking/changes/options') {
      const bid = Number(urlObj.searchParams.get('bookingId'));
      const b = bookings.get(bid);
      if (!b) return err(res, 404, 1404, 'Booking not found');
      if (b.userId !== authCtx.user.id) return err(res, 403, 1403, 'Forbidden');
      const src = departures.find((d) => d.id === b.tourDepartureId);
      if (!src) return ok(res, []);
      const srcDur = Date.parse(src.returnDate) - Date.parse(src.departureDate);
      const nowMs = Date.now();
      const opts = departures
        .filter((d) =>
          d.id !== src.id &&
          d.tourId === src.tourId &&
          d.operationalStatus === 'OPEN' &&
          d.availableSeats >= b.numberOfPeople &&
          Date.parse(d.departureDate) > nowMs &&
          Date.parse(d.returnDate) - Date.parse(d.departureDate) === srcDur,
        )
        .map((d) => ({
          id: d.id,
          tour_id: d.tourId,
          tour_code: d.tourCode,
          departure_date: d.departureDate,
          return_date: d.returnDate,
          available_seats: d.availableSeats,
          capacity: d.capacity,
          operational_status: d.operationalStatus,
        }));
      return ok(res, opts);
    }

    if (method === 'POST' && relPath === '/booking/changes/customer') {
      const body = parseJson();
      if (!body?.clientKey || !body?.bookingId || !body?.targetId || !body?.reason || !String(body.reason).trim()) {
        return err(res, 400, 1400, 'Thiếu thông tin yêu cầu dời lịch');
      }
      const b = bookings.get(Number(body.bookingId));
      if (!b) return err(res, 404, 1404, 'Booking not found');
      if (b.userId !== authCtx.user.id) return err(res, 403, 1403, 'Forbidden');
      const existingRetry = [...changeRequests.values()].find((c) => c.client_key === body.clientKey);
      if (existingRetry) {
        if (existingRetry.booking_id !== b.id || existingRetry.target_departure_id !== Number(body.targetId) || existingRetry.kind !== 'CUSTOMER') {
          return err(res, 409, 1409, 'Mã yêu cầu đã được dùng');
        }
        return ok(res, existingRetry);
      }
      if (b.status !== 'CONFIRMED' || invoices.get(b.id)?.status !== 'PAID') {
        return err(res, 409, 1409, 'Chỉ nhận yêu cầu dời lịch cho đơn đã thanh toán');
      }
      const src = departures.find((d) => d.id === b.tourDepartureId);
      const tgt = departures.find((d) => d.id === Number(body.targetId));
      if (!src || !tgt || src.operationalStatus !== 'OPEN' || tgt.operationalStatus !== 'OPEN') {
        return err(res, 409, 1409, 'Lịch đang được xử lý sự cố');
      }
      if (Date.now() > Date.parse(src.departureDate) - 72 * 3600_000) {
        return err(res, 409, 1409, 'Chỉ nhận yêu cầu dời lịch trước giờ khởi hành ít nhất 72 giờ');
      }
      if (src.tourId !== tgt.tourId || (Date.parse(tgt.returnDate) - Date.parse(tgt.departureDate)) !== (Date.parse(src.returnDate) - Date.parse(src.departureDate))) {
        return err(res, 409, 1409, 'Lịch mới không tương thích');
      }
      if (tgt.availableSeats < b.numberOfPeople) {
        return err(res, 409, 1409, 'Chuyến mới không đủ chỗ trống');
      }
      const hasActive = [...changeRequests.values()].some(
        (c) => c.booking_id === b.id && ['PENDING', 'SUPPORT_REQUIRED'].includes(c.status),
      );
      if (hasActive) return err(res, 409, 1409, 'Booking đã có yêu cầu đang xử lý');
      const cid = nextIds.change++;
      const cr = {
        id: cid,
        client_key: body.clientKey,
        booking_id: b.id,
        account_id: b.userId,
        kind: 'CUSTOMER',
        shop_change_id: null,
        source_departure_id: src.id,
        target_departure_id: tgt.id,
        source_departure_at: src.departureDate,
        source_return_at: src.returnDate,
        target_departure_at: tgt.departureDate,
        target_return_at: tgt.returnDate,
        status: 'PENDING',
        reason_code: 'CUSTOMER_REQUEST',
        reason: String(body.reason).trim(),
        version: 0,
        refund_requested: false,
        refund_amount: null,
        refund_reference: null,
        response_deadline: null,
        tour_title: tours.find((t) => t.id === src.tourId)?.tourTitle || 'Tour',
      };
      changeRequests.set(cid, cr);
      return ok(res, cr);
    }

    if (method === 'POST' && (relPath === '/booking/changes/shop' || relPath === '/booking/changes/shop/preview')) {
      const isPreview = relPath.endsWith('/preview');
      if (!hasAuthority(authCtx, 'SHOP_CHANGE_CREATE')) return err(res, 403, 1403, 'Forbidden');
      const body = parseJson();
      if (!body?.reason || String(body.reason).trim().length < 20) {
        return err(res, 400, 1400, 'Lý do sự cố phải từ 20 ký tự trở lên');
      }
      if (!body?.evidence || String(body.evidence).trim().length < 10) {
        return err(res, 400, 1400, 'Bằng chứng phải từ 10 ký tự trở lên');
      }
      if (!body?.originalCannotDepart) {
        return err(res, 409, 1409, 'Cần xác nhận chuyến cũ không thể khởi hành');
      }
      const dep = departures.find((d) => d.id === Number(body.sourceId));
      if (!dep) return err(res, 404, 1404, 'Departure not found');
      if (dep.operationalStatus !== 'OPEN') {
        return err(res, 409, 1409, 'Chuyến cũ không còn mở hoặc đang xử lý sự cố.');
      }
      if (Number(body.expectedVersion) !== dep.version) {
        return err(res, 409, 1409, 'Sức chứa/lịch đã thay đổi; tải lại trước khi xác nhận');
      }
      const nowMs = Date.now();
      const srcDepMs = Date.parse(dep.departureDate);
      const srcRetMs = Date.parse(dep.returnDate);
      const depAtMs = Date.parse(body.departureAt);
      const retAtMs = Date.parse(body.returnAt);
      const deadlineMs = Date.parse(body.responseDeadline);
      if (Number.isNaN(depAtMs) || Number.isNaN(retAtMs) || depAtMs <= nowMs || retAtMs <= depAtMs) {
        return err(res, 409, 1409, 'Ngày mới không hợp lệ');
      }
      if ((retAtMs - depAtMs) !== (srcRetMs - srcDepMs)) {
        return err(res, 409, 1409, 'Giữ nguyên thời lượng chuyến đi');
      }
      if (depAtMs === srcDepMs) {
        return err(res, 409, 1409, 'Ngày mới phải khác lịch cũ');
      }
      if (
        Number.isNaN(deadlineMs) ||
        deadlineMs <= nowMs ||
        deadlineMs >= depAtMs ||
        (srcDepMs > nowMs && deadlineMs >= srcDepMs)
      ) {
        return err(res, 409, 1409, 'Hạn phản hồi phải trước giờ khởi hành của các chuyến sắp tới.');
      }
      const affected = [...bookings.values()].filter((b) => b.tourDepartureId === dep.id && b.status === 'CONFIRMED');
      const occupiedSeats = affected.reduce((sum, b) => sum + b.numberOfPeople, 0);
      if (Number(body.capacity) < Math.max(1, occupiedSeats)) {
        return err(res, 409, 1409, 'Lịch thay thế phải đủ sức chứa cho toàn bộ booking đang có');
      }
      if (isPreview) {
        return ok(res, {
          bookingCount: affected.length,
          occupiedSeats,
          capacity: Number(body.capacity),
          version: dep.version,
        });
      }

      dep.operationalStatus = 'SUSPENDED';
      const replacement = {
        ...dep,
        id: nextIds.departure++,
        tourCode: `${dep.tourCode}-REP`,
        departureDate: body.departureAt,
        returnDate: body.returnAt,
        capacity: body.capacity,
        availableSeats: body.capacity,
        operationalStatus: 'REPLACEMENT_ONLY',
        version: 1,
        meetingPoints: dep.meetingPoints.map((mp) => ({ ...mp })),
        attendance: new Map(),
        checkpoints: new Map(),
        report: null,
      };
      departures.push(replacement);

      const proposalId = nextIds.change++;
      const createdChanges = [];
      for (const b of affected) {
        const cid = nextIds.change++;
        const cr = {
          id: cid,
          client_key: `${body.clientKey}:${b.id}`,
          booking_id: b.id,
          account_id: b.userId,
          kind: 'SHOP',
          shop_change_id: proposalId,
          source_departure_id: dep.id,
          target_departure_id: replacement.id,
          source_departure_at: dep.departureDate,
          source_return_at: dep.returnDate,
          target_departure_at: body.departureAt,
          target_return_at: body.returnAt,
          status: 'PENDING',
          reason_code: body.reasonCode,
          reason: body.reason,
          version: 0,
          refund_requested: false,
          refund_amount: null,
          refund_reference: null,
          response_deadline: body.responseDeadline,
          tour_title: tours.find((t) => t.id === dep.tourId)?.tourTitle || 'Tour',
        };
        changeRequests.set(cid, cr);
        createdChanges.push(cr);
      }
      shopProposals.set(proposalId, {
        id: proposalId,
        source_departure_id: dep.id,
        target_departure_id: replacement.id,
        status: 'PENDING',
        reason: body.reason,
      });
      recordAudit({
        actorId: authCtx.user.id,
        actionType: 'DEPARTURE_INCIDENT_DECLARED',
        targetType: 'DEPARTURE',
        targetId: dep.id,
        targetLabel: dep.tourCode,
        summary: 'Chuyển chuyến sang xử lý sự cố',
        reason: body.reason,
        beforeState: { status: 'OPEN' },
        afterState: { status: 'INCIDENT', replacementId: replacement.id },
      });
      return ok(res, { id: proposalId, source_departure_id: dep.id, target_departure_id: replacement.id, requests: createdChanges });
    }

    if (method === 'GET' && relPath === '/booking/changes/mine') {
      return ok(res, [...changeRequests.values()].filter((c) => c.account_id === authCtx.user.id));
    }
    if (method === 'GET' && relPath === '/booking/changes/admin') {
      if (!hasAuthority(authCtx, 'CHANGES_READ')) return err(res, 403, 1403, 'Forbidden');
      return ok(res, { requests: [...changeRequests.values()], proposals: [...shopProposals.values()] });
    }
    if (method === 'POST' && /^\/booking\/changes\/(\d+)\/respond$/.test(relPath)) {
      const cid = Number(relPath.split('/')[3]);
      const cr = changeRequests.get(cid);
      if (!cr) return err(res, 404, 1404, 'Not found');
      if (cr.account_id !== authCtx.user.id) return err(res, 403, 1403, 'Forbidden');
      const body = parseJson();
      if (Number(body.expectedVersion) !== cr.version) {
        return err(res, 409, 1409, 'Yêu cầu đã thay đổi; tải lại dữ liệu');
      }
      if (body.action === 'REFUND' || body.action === 'SUPPORT') {
        cr.refund_requested = body.action === 'REFUND';
        cr.status = 'SUPPORT_REQUIRED';
      } else if (body.action === 'ACCEPT') {
        cr.status = 'ACCEPTED';
      } else {
        return err(res, 409, 1409, 'Lựa chọn không hợp lệ');
      }
      cr.version += 1;
      return ok(res, cr);
    }
    if (method === 'POST' && /^\/booking\/changes\/(\d+)\/review$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'CHANGES_REVIEW')) return err(res, 403, 1403, 'Forbidden');
      const cid = Number(relPath.split('/')[3]);
      const cr = changeRequests.get(cid);
      if (!cr) return err(res, 404, 1404, 'Not found');
      const body = parseJson() || {};
      if (Number(body.expectedVersion) !== cr.version) {
        return err(res, 409, 1409, 'Yêu cầu đã thay đổi; tải lại dữ liệu');
      }
      const b = bookings.get(cr.booking_id);
      const src = departures.find((d) => d.id === cr.source_departure_id);
      const tgt = departures.find((d) => d.id === cr.target_departure_id);
      if (body.action === 'APPROVE') {
        if (!b || !src || !tgt || tgt.availableSeats < b.numberOfPeople) {
          return err(res, 409, 1409, 'Không đủ chỗ trống trên chuyến mới');
        }
        src.availableSeats += b.numberOfPeople;
        tgt.availableSeats -= b.numberOfPeople;
        b.tourDepartureId = tgt.id;
        cr.status = 'APPROVED';
        cr.version += 1;
        recordAudit({
          actorId: authCtx.user.id,
          actionType: 'BOOKING_RESCHEDULED',
          targetType: 'BOOKING',
          targetId: b.id,
          targetLabel: `Đơn #${b.id}`,
          summary: 'Chuyển lịch đặt chỗ',
          reason: body.note || null,
          beforeState: { departureId: src.id },
          afterState: { departureId: tgt.id },
        });
      } else if (body.action === 'REJECT') {
        cr.status = cr.kind === 'SHOP' ? 'SUPPORT_REQUIRED' : 'REJECTED';
        cr.version += 1;
      } else if (body.action === 'RECORD_CONSENT') {
        cr.status = 'ACCEPTED';
        cr.refund_requested = false;
        cr.version += 1;
      } else if (body.action === 'RECORD_REFUND_REQUEST') {
        cr.status = 'SUPPORT_REQUIRED';
        cr.refund_requested = true;
        cr.version += 1;
      } else {
        return err(res, 400, 1400, 'Thao tác không hợp lệ');
      }
      return ok(res, cr);
    }
    if (method === 'POST' && /^\/booking\/changes\/shop\/(\d+)\/activate$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'SHOP_CHANGE_CREATE')) return err(res, 403, 1403, 'Forbidden');
      const pid = Number(relPath.split('/')[4]);
      const prop = shopProposals.get(pid);
      if (!prop) return err(res, 404, 1404, 'Proposal not found');
      if (prop.status === 'COMPLETED') return ok(res, prop);
      const stillConfirmed = [...bookings.values()].some(
        (b) => b.tourDepartureId === prop.source_departure_id && b.status === 'CONFIRMED',
      );
      if (stillConfirmed) {
        return err(res, 409, 1409, 'Còn khách chưa được xử lý; không tự chuyển hay coi im lặng là đồng ý');
      }
      const src = departures.find((d) => d.id === prop.source_departure_id);
      const tgt = departures.find((d) => d.id === prop.target_departure_id);
      if (tgt) tgt.operationalStatus = 'OPEN';
      if (src) src.operationalStatus = 'CANCELLED';
      prop.status = 'COMPLETED';
      prop.completed_at = new Date().toISOString();
      recordAudit({
        actorId: authCtx.user.id,
        actionType: 'DEPARTURE_CANCELLED',
        targetType: 'DEPARTURE',
        targetId: prop.source_departure_id,
        targetLabel: src ? `Chuyến ${src.tourCode}` : `#${prop.source_departure_id}`,
        summary: 'Hủy chuyến do sự cố',
        reason: prop.reason || null,
        beforeState: { status: 'SUSPENDED' },
        afterState: { status: 'CANCELLED' },
      });
      return ok(res, prop);
    }
    if (method === 'POST' && /^\/booking\/changes\/(\d+)\/refund$/.test(relPath)) {
      if (!hasAuthority(authCtx, 'REFUNDS_RECORD')) return err(res, 403, 1403, 'Forbidden');
      const cid = Number(relPath.split('/')[3]);
      const cr = changeRequests.get(cid);
      if (!cr) return err(res, 404, 1404, 'Not found');
      const body = parseJson();
      if (Number(body.expectedVersion) !== cr.version) {
        return err(res, 409, 1409, 'Yêu cầu đã thay đổi; tải lại dữ liệu');
      }
      if (cr.kind !== 'SHOP' || cr.status !== 'SUPPORT_REQUIRED' || !cr.refund_requested) {
        return err(res, 409, 1409, 'Cần yêu cầu hoàn tiền rõ ràng từ khách trước');
      }
      if (!body.externalRefundCompleted) {
        return err(res, 409, 1409, 'Chỉ ghi nhận sau khi shop đã hoàn tiền thực tế');
      }
      const b = bookings.get(cr.booking_id);
      if (!b || Number(body.amount) !== Number(b.totalPrice)) {
        return err(res, 409, 1409, 'Chỉ ghi nhận hoàn toàn bộ đúng số tiền đã thanh toán');
      }
      cr.status = 'REFUNDED';
      cr.refund_amount = Number(body.amount);
      cr.refund_reference = body.reference;
      cr.version += 1;
      b.status = 'CANCELLED';
      b.reservationStatus = 'CANCELLED';
      const srcDep = departures.find((d) => d.id === b.tourDepartureId);
      if (srcDep) srcDep.availableSeats += b.numberOfPeople;
      recordAudit({
        actorId: authCtx.user.id,
        actionType: 'BOOKING_REFUND_RECORDED',
        targetType: 'BOOKING',
        targetId: cr.booking_id,
        targetLabel: `Đơn #${cr.booking_id}`,
        summary: 'Ghi nhận hoàn tiền hồ sơ dời lịch',
        reason: body.note,
      });
      return ok(res, cr);
    }

    // Admin Audit Logs
    if (method === 'GET' && (relPath === '/admin/audit-logs' || relPath === '/booking/operations/audit')) {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      const page = Number(urlObj.searchParams.get('page') || 0);
      const size = Number(urlObj.searchParams.get('size') || 20);
      const keyword = (urlObj.searchParams.get('keyword') || '').toLowerCase();
      const targetType = urlObj.searchParams.get('targetType');
      const actorId = urlObj.searchParams.get('actorId');
      const actionGroup = urlObj.searchParams.get('actionGroup');
      const filtered = auditLogs.filter((a) => {
        if (targetType && a.targetType !== targetType) return false;
        if (actorId && String(a.actorId) !== String(actorId)) return false;
        if (actionGroup && a.actionGroup !== actionGroup) return false;
        if (keyword && !JSON.stringify(a).toLowerCase().includes(keyword)) return false;
        return true;
      });
      const start = Math.min(page * size, filtered.length);
      const end = Math.min(start + size, filtered.length);
      return ok(res, { items: filtered.slice(start, end), hasNext: end < filtered.length, total: filtered.length });
    }
    if (method === 'GET' && relPath === '/admin/audit-logs/actors') {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      const kw = (urlObj.searchParams.get('keyword') || '').toLowerCase();
      const actorMap = new Map();
      actorMap.set('1', { actorId: '1', actorName: users.get(1)?.username || 'Admin SGU', actorRole: 'admin' });
      for (const a of auditLogs) {
        if (!actorMap.has(a.actorId)) {
          actorMap.set(a.actorId, { actorId: a.actorId, actorName: a.actorName, actorRole: a.actorRole });
        }
      }
      const list = [...actorMap.values()].filter(
        (act) => !kw || act.actorName.toLowerCase().includes(kw) || act.actorId.includes(kw),
      );
      return ok(res, list);
    }
    if (method === 'GET' && /^\/admin\/audit-logs\/(\d+)$/.test(relPath)) {
      if (!isAdmin(authCtx)) return err(res, 403, 1403, 'Forbidden');
      const aid = Number(relPath.split('/').pop());
      const a = auditLogs.find((x) => x.id === aid);
      return a ? ok(res, a) : err(res, 404, 1404, 'Not found');
    }

    // ==================== AI ASSISTANT ====================
    if (method === 'GET' && relPath === '/ai/policies') {
      return ok(res, {
        policyKey: 'sgu-tour-policies',
        policyVersion: '2026.1',
        sourceLabel: 'Chính sách SGU Tour',
        cancellationRules: ['Hủy trước 7 ngày hoàn 80%', 'Sự cố bất khả kháng hoàn 100% hoặc đổi chuyến'],
      });
    }

    if (method === 'POST' && relPath === '/ai/conversations') {
      const convId = b64url(crypto.randomBytes(32)).slice(0, 43);
      aiConversations.set(convId, { owner: aiOwner, turnVersion: 0, history: [] });
      return ok(res, {
        conversationId: convId,
        turnVersion: 0,
        expiresAt: new Date(Date.now() + 3600_000).toISOString(),
      }, 'Đã tạo phiên tư vấn', 201);
    }

    if (method === 'POST' && relPath === '/ai/conversations/reset') {
      const body = parseJson();
      if (!body?.conversationId || !/^[A-Za-z0-9_-]{43}$/.test(body.conversationId)) {
        return err(res, 400, 1400, 'conversationId không hợp lệ');
      }
      const nextId = b64url(crypto.randomBytes(32)).slice(0, 43);
      aiConversations.set(nextId, { owner: aiOwner, turnVersion: 0, history: [] });
      return ok(res, {
        conversationId: nextId,
        turnVersion: 0,
        expiresAt: new Date(Date.now() + 3600_000).toISOString(),
      }, 'Đã bắt đầu phiên mới');
    }

    if (method === 'POST' && relPath === '/ai/booking-help') {
      if (rawBody.length > 65024) {
        return sendJson(res, 413, {
          code: 4130,
          message: 'Yêu cầu tư vấn không hợp lệ hoặc vượt giới hạn.',
          result: null,
          error: { type: 'PAYLOAD_TOO_LARGE', retryable: false, retryAfterSeconds: null },
        });
      }
      const body = parseJson();
      if (!body?.message || !String(body.message).trim() || [...String(body.message)].length > 16000) {
        return sendJson(res, 400, {
          code: 4000,
          message: 'Yêu cầu tư vấn không hợp lệ hoặc vượt giới hạn.',
          result: null,
          error: { type: 'INVALID_REQUEST', retryable: false, retryAfterSeconds: null },
        });
      }
      if (isAiProhibited(body.message)) {
        return sendJson(res, 422, {
          code: 4220,
          message: 'Trợ lý SGU Tour chỉ hỗ trợ tour, lịch trình và chính sách trên website. Không xử lý yêu cầu viết/chạy code, SQL hoặc truy cập hệ thống nội bộ.',
          result: null,
          error: { type: 'AI_SCOPE_REJECTED', retryable: false, retryAfterSeconds: null },
        });
      }
      const normalized = String(body.message)
        .normalize('NFD')
        .replace(/[\u0300-\u036f]/g, '')
        .replace(/đ/g, 'd')
        .replace(/Đ/g, 'D')
        .toLowerCase();
      const idMatch = /(?:booking id|ma booking|booking|ma dat cho|ma dat tour|ma don|don so|booking so)\s*#?\s*(\d{1,10})(?!\d)/.exec(normalized);
      const explicitId = idMatch ? Number(idMatch[1]) : null;
      const isPersonal =
        explicitId !== null ||
        /\b(don cua toi|booking cua toi|kiem tra|trang thai|tinh trang|da thanh toan|chua thanh toan|han)\b/.test(normalized);
      if (!isPersonal) {
        return ok(res, { handled: false, reply: '', selectedBookingId: null, choices: [], checkedAt: null, policy: null }, 'Tra cứu booking');
      }
      if (!authCtx) {
        return ok(res, {
          handled: true,
          reply: 'Bạn cần đăng nhập để tra cứu booking của chính mình.',
          selectedBookingId: null,
          choices: [],
          checkedAt: null,
          policy: { policyKey: 'P16' },
        }, 'Tra cứu booking');
      }
      const own = [...bookings.values()].filter((b) => b.userId === authCtx.user.id);
      const isFollowup = /(con bao lau|con bao nhieu|don nay|tour nay|han luc nao|het han chua|da thanh toan chua|diem tap trung)/.test(normalized);
      let matches = own;
      if (explicitId !== null) {
        matches = own.filter((b) => b.id === explicitId);
      } else if (body.selectedBookingId && isFollowup) {
        matches = own.filter((b) => b.id === Number(body.selectedBookingId));
      }
      if (matches.length === 0) {
        return ok(res, {
          handled: true,
          reply: explicitId !== null
            ? 'Không tìm thấy booking này trong tài khoản của bạn.'
            : 'Chưa tìm thấy booking của bạn.',
          selectedBookingId: null,
          choices: [],
          checkedAt: new Date().toISOString(),
          policy: { policyKey: 'P16' },
        }, 'Tra cứu booking');
      }
      if (matches.length !== 1 && explicitId === null) {
        return ok(res, {
          handled: true,
          reply: 'Hãy chọn đúng booking bên dưới hoặc nhập mã booking để kiểm tra hạn.',
          selectedBookingId: null,
          choices: matches.map((b) => ({
            bookingId: b.id,
            tourTitle: tours.find((t) => t.id === b.tourId)?.tourTitle || 'Tour',
            departureAt: departures.find((d) => d.id === b.tourDepartureId)?.departureDate || null,
            state: b.status === 'CONFIRMED' ? 'PAID' : 'HELD',
          })),
          checkedAt: new Date().toISOString(),
          policy: { policyKey: 'P16' },
        }, 'Tra cứu booking');
      }
      const selected = matches[0];
      const tourTitle = tours.find((t) => t.id === selected.tourId)?.tourTitle || 'Tour SGU';
      const stateMsg = selected.status === 'CONFIRMED'
        ? 'Hệ thống đã ghi nhận thanh toán khớp payment/hóa đơn (PAID / CONFIRMED).'
        : 'Đơn chưa thanh toán (PENDING_PAYMENT / HELD).';
      return ok(res, {
        handled: true,
        reply: `Booking #${selected.id} — ${tourTitle}. ${stateMsg}`,
        selectedBookingId: selected.id,
        choices: [],
        checkedAt: new Date().toISOString(),
        policy: { policyKey: selected.status === 'CONFIRMED' ? 'P06' : 'P01' },
      }, 'Tra cứu booking');
    }

    if (method === 'POST' && relPath === '/ai/chat') {
      if (rawBody.length > 65024) {
        return sendJson(res, 413, {
          code: 4130,
          message: 'Yêu cầu tư vấn không hợp lệ hoặc vượt giới hạn.',
          result: null,
          error: { type: 'PAYLOAD_TOO_LARGE', retryable: false, retryAfterSeconds: null },
        });
      }
      const body = parseJson();
      if (!body?.conversationId || !/^[A-Za-z0-9_-]{43}$/.test(body.conversationId)) {
        return err(res, 400, 1400, 'conversationId không hợp lệ');
      }
      if (!body?.requestId || !/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(body.requestId)) {
        return err(res, 400, 1400, 'requestId không hợp lệ');
      }
      if (!body.message || !String(body.message).trim() || [...String(body.message)].length > 16000) {
        return sendJson(res, 400, {
          code: 4000,
          message: 'Yêu cầu tư vấn không hợp lệ hoặc vượt giới hạn.',
          result: null,
          error: { type: 'INVALID_REQUEST', retryable: false, retryAfterSeconds: null },
        });
      }
      if (isAiProhibited(body.message)) {
        return sendJson(res, 422, {
          code: 4220,
          message: 'Trợ lý SGU Tour chỉ hỗ trợ tour, lịch trình và chính sách trên website. Không xử lý yêu cầu viết/chạy code, SQL hoặc truy cập hệ thống nội bộ.',
          result: null,
          error: { type: 'AI_SCOPE_REJECTED', retryable: false, retryAfterSeconds: null },
        });
      }
      const conv = aiConversations.get(body.conversationId);
      if (!conv) return err(res, 404, 1404, 'Phiên tư vấn không tồn tại');

      const msg = String(body.message || '')
        .normalize('NFD')
        .replace(/[\u0300-\u036f]/g, '')
        .replace(/đ/g, 'd')
        .replace(/Đ/g, 'D')
        .toLowerCase();
      if (body.selectedTourId) {
        const tour = tours.find((t) => t.id === Number(body.selectedTourId));
        if (tour && /(diem tap trung|gio co mat|tap trung|gia|lich trinh|di nhung dau|khoi hanh|thoi luong|price|itinerary)/.test(msg)) {
          conv.turnVersion += 1;
          const dep = body.selectedDepartureId
            ? departures.find((d) => d.id === Number(body.selectedDepartureId))
            : departures.find((d) => d.tourId === tour.id);
          const mpText = dep?.meetingPoints?.[0]?.address || 'Chưa cấu hình điểm đón';
          return ok(res, {
            conversationId: body.conversationId,
            requestId: body.requestId,
            turnVersion: conv.turnVersion,
            status: 'ANSWERED',
            reply: `Tour "${tour.tourTitle}" có thời lượng ${tour.duration} ngày, giá tham khảo ${tour.basePrice} VND. Điểm tập trung: ${mpText}.`,
            tourOverview: {
              tourId: tour.id,
              title: tour.tourTitle,
              referenceAdultPriceVnd: tour.basePrice,
            },
            expiresAt: new Date(Date.now() + 3600_000).toISOString(),
          }, 'Đã xử lý tư vấn');
        }
      }

      if (Buffer.byteLength(String(body.message), 'utf8') > 11000) {
        return sendJson(res, 400, {
          code: 4000,
          message: 'Nội dung và ngữ cảnh tư vấn quá dài. Bạn vui lòng rút gọn câu hỏi hoặc bắt đầu phiên mới.',
          result: null,
          error: { type: 'AI_INPUT_TOO_LARGE', retryable: false, retryAfterSeconds: null },
        });
      }

      // Open-ended LLM chat without GROQ_API_KEY
      sendJson(res, 503, {
        code: 5030,
        message: 'Dịch vụ AI tạm thời chưa cấu hình khóa nhà cung cấp.',
        error: { type: 'AI_PROVIDER_NOT_CONFIGURED', retryable: false },
      });
      return;
    }

    err(res, 404, 1404, `Route not found: ${method} ${pathname}`);
  });

  // RFC 6455 WebSocket + Engine.IO v4 / Socket.IO v4 handler
  server.on('upgrade', (req, socket) => {
    const urlObj = new URL(req.url, 'http://localhost');
    if (!urlObj.pathname.startsWith('/socket.io')) {
      socket.destroy();
      return;
    }
    const origin = req.headers.origin;
    if (origin && !ALLOWED_SOCKET_ORIGINS.has(origin)) {
      socket.write('HTTP/1.1 403 Forbidden\r\n\r\n');
      socket.destroy();
      return;
    }
    const key = req.headers['sec-websocket-key'];
    if (!key) {
      socket.destroy();
      return;
    }
    const accept = crypto.createHash('sha1').update(`${key}${WS_MAGIC}`).digest('base64');
    socket.write(
      [
        'HTTP/1.1 101 Switching Protocols',
        'Upgrade: websocket',
        'Connection: Upgrade',
        `Sec-WebSocket-Accept: ${accept}`,
        '\r\n',
      ].join('\r\n'),
    );

    const sid = crypto.randomUUID();
    const client = { sid, socket, rooms: new Set() };
    wsClients.add(client);

    // Send Engine.IO v4 OPEN packet
    socket.write(
      encodeWsTextFrame(
        `0${JSON.stringify({ sid, upgrades: [], pingInterval: 25000, pingTimeout: 60000, maxPayload: 1000000 })}`,
      ),
    );

    let buffer = Buffer.alloc(0);
    socket.on('data', (chunk) => {
      buffer = Buffer.concat([buffer, chunk]);
      while (buffer.length >= 2) {
        const b0 = buffer[0];
        const b1 = buffer[1];
        const opcode = b0 & 0x0f;
        const masked = (b1 & 0x80) !== 0;
        let payloadLen = b1 & 0x7f;
        let offset = 2;
        if (payloadLen === 126) {
          if (buffer.length < 4) return;
          payloadLen = buffer.readUInt16BE(2);
          offset = 4;
        } else if (payloadLen === 127) {
          if (buffer.length < 10) return;
          payloadLen = Number(buffer.readBigUInt64BE(2));
          offset = 10;
        }
        const maskLen = masked ? 4 : 0;
        if (buffer.length < offset + maskLen + payloadLen) return;

        let payload = buffer.subarray(offset + maskLen, offset + maskLen + payloadLen);
        if (masked) {
          const mask = buffer.subarray(offset, offset + 4);
          const unmasked = Buffer.allocUnsafe(payloadLen);
          for (let i = 0; i < payloadLen; i += 1) {
            unmasked[i] = payload[i] ^ mask[i % 4];
          }
          payload = unmasked;
        }
        buffer = buffer.subarray(offset + maskLen + payloadLen);

        if (opcode === 0x8) {
          wsClients.delete(client);
          socket.end();
          return;
        }
        if (opcode === 0x9) {
          socket.write(encodeWsPongFrame(payload));
          continue;
        }
        if (opcode === 0x1) {
          const msg = payload.toString('utf8');
          if (msg === '2') {
            socket.write(encodeWsTextFrame('3'));
          } else if (msg.startsWith('40')) {
            socket.write(encodeWsTextFrame(`40${JSON.stringify({ sid })}`));
          } else if (msg.startsWith('42')) {
            try {
              const [eventName, arg] = JSON.parse(msg.slice(2));
              if (eventName === 'join_room' && typeof arg === 'string' && ROOM_REGEX.test(arg)) {
                const tourRooms = [...client.rooms].filter((r) => ROOM_REGEX.test(r)).length;
                if (tourRooms < 5) client.rooms.add(arg);
              } else if (eventName === 'leave_room' && typeof arg === 'string') {
                client.rooms.delete(arg);
              }
            } catch {}
          }
        }
      }
    });

    socket.on('close', () => wsClients.delete(client));
    socket.on('error', () => wsClients.delete(client));
  });

  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const { port } = server.address();
  const originUrl = `http://127.0.0.1:${port}`;

  return {
    port,
    baseUrl: originUrl,
    frontendUrl: originUrl,
    socketUrl: originUrl,
    close: () =>
      new Promise((resolve) => {
        for (const c of wsClients) {
          try {
            c.socket.destroy();
          } catch {}
        }
        wsClients.clear();
        server.close(() => resolve());
      }),
  };
}
