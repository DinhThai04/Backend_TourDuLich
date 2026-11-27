import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { BACKEND_ROOT } from './config.mjs';

const ALPHA = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz';

/**
 * Valid (province, ward) pairs verified directly against
 * `Backend_TourDuLich/booking_service/src/main/resources/address/vietnamAddress.json`.
 */
export const VERIFIED_VIETNAM_ADDRESSES = [
  {
    street: '123 Đường Hoàng Hoa Thám',
    ward: 'Phường Ba Đình',
    province: 'Thành phố Hà Nội',
    full: '123 Đường Hoàng Hoa Thám, Phường Ba Đình, Thành phố Hà Nội',
  },
  {
    street: '45 Đường Lê Lợi',
    ward: 'Phường Bến Thành',
    province: 'Thành phố Hồ Chí Minh',
    full: '45 Đường Lê Lợi, Phường Bến Thành, Thành phố Hồ Chí Minh',
  },
  {
    street: '88 Đường Bạch Đằng',
    ward: 'Phường Hải Châu',
    province: 'Thành phố Đà Nẵng',
    full: '88 Đường Bạch Đằng, Phường Hải Châu, Thành phố Đà Nẵng',
  },
];

let addressCatalogCache = null;

export function loadVietnamAddressCatalog() {
  if (addressCatalogCache) return addressCatalogCache;
  const candidates = [
    path.join(BACKEND_ROOT, 'booking_service/src/main/resources/address/vietnamAddress.json'),
    path.join(BACKEND_ROOT, 'order_service/src/main/resources/address/vietnamAddress.json'),
  ];
  for (const filePath of candidates) {
    if (fs.existsSync(filePath)) {
      const raw = JSON.parse(fs.readFileSync(filePath, 'utf8'));
      const map = new Map();
      for (const province of raw) {
        const wards = new Set();
        for (const ward of province[2] || []) {
          wards.add(ward[1]);
        }
        map.set(province[1], wards);
      }
      addressCatalogCache = map;
      return map;
    }
  }
  return null;
}

export function isValidVietnamAddressFormat(address) {
  if (typeof address !== 'string') return false;
  const lastComma = address.lastIndexOf(',');
  if (lastComma < 0) return false;
  const prevComma = address.lastIndexOf(',', lastComma - 1);
  if (prevComma < 0) return false;
  const street = address.slice(0, prevComma).trim();
  const ward = address.slice(prevComma + 1, lastComma).trim();
  const province = address.slice(lastComma + 1).trim();
  if (!/[\p{L}\p{N}]/u.test(street)) return false;

  const catalog = loadVietnamAddressCatalog();
  if (catalog) {
    const wards = catalog.get(province);
    return Boolean(wards && wards.has(ward));
  }
  return VERIFIED_VIETNAM_ADDRESSES.some((a) => a.ward === ward && a.province === province);
}

let seq = 0;

export function alphaToken(length = 8) {
  seq += 1;
  let n = Date.now() * 97 + seq;
  let out = '';
  for (let i = 0; i < length; i += 1) {
    out += ALPHA[n % ALPHA.length];
    n = Math.floor(n / ALPHA.length) + (i + 3) * 17;
  }
  return out;
}

/**
 * Generates letters-and-single-spaces names satisfying:
 * `[\p{L}\p{M}]+(?: +[\p{L}\p{M}]+)*` (2..50 chars).
 */
export function uniquePersonName(prefix = 'Nguyen') {
  const cleanPrefix = String(prefix).replace(/[^A-Za-z]/g, '') || 'Khach';
  return `${cleanPrefix} ${alphaToken(7)}`;
}

export function uniqueEmail(prefix = 'e2e') {
  const id = crypto.randomUUID().slice(0, 12);
  return `${prefix}.${id}@example.test`;
}

export function uniquePhone() {
  seq += 1;
  const tail = String((Date.now() + seq * 131) % 100000000).padStart(8, '0');
  return `09${tail}`;
}

export function uniqueClientKey() {
  return crypto.randomUUID();
}

export function validAddress(index = 0) {
  return VERIFIED_VIETNAM_ADDRESSES[index % VERIFIED_VIETNAM_ADDRESSES.length].full;
}

export function validCustomerRegisterPayload(overrides = {}) {
  return {
    username: uniquePersonName('KhachHang'),
    email: uniqueEmail('customer'),
    phone: uniquePhone(),
    address: validAddress(0),
    password: 'TestPass@2026!',
    ...overrides,
  };
}

export function validAdultPassenger(overrides = {}) {
  return {
    fullName: uniquePersonName('HanhKhach'),
    birthdate: '1994-05-15',
    address: validAddress(0),
    gender: 'Male',
    ...overrides,
  };
}

export function validChildPassenger(overrides = {}) {
  return {
    fullName: uniquePersonName('TreEm'),
    birthdate: '2016-06-01',
    address: validAddress(1),
    gender: 'Female',
    guardianName: uniquePersonName('NguoiGiamHo'),
    guardianPhone: uniquePhone(),
    ...overrides,
  };
}

export function futureLocalDateTime(daysAhead = 15, hour = 8, minute = 0) {
  const d = new Date(Date.now() + daysAhead * 86400_000);
  const yyyy = d.getUTCFullYear();
  const mm = String(d.getUTCMonth() + 1).padStart(2, '0');
  const dd = String(d.getUTCDate()).padStart(2, '0');
  const hh = String(hour).padStart(2, '0');
  const mi = String(minute).padStart(2, '0');
  return `${yyyy}-${mm}-${dd}T${hh}:${mi}:00`;
}

export function pastLocalDateTime(minutesAgo = 30) {
  const d = new Date(Date.now() - minutesAgo * 60_000);
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Ho_Chi_Minh',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  }).formatToParts(d);
  const m = Object.fromEntries(parts.map((p) => [p.type, p.value]));
  return `${m.year}-${m.month}-${m.day}T${m.hour}:${m.minute}:${m.second}`;
}

/**
 * Minimal valid 1x1 JPEG binary buffer (SOI + APP0 + DQT + SOF0 + DHT + SOS + EOI).
 */
export function minimalJpegBuffer() {
  return Buffer.from([
    0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46, 0x49, 0x46, 0x00, 0x01, 0x01, 0x01, 0x00, 0x48,
    0x00, 0x48, 0x00, 0x00, 0xff, 0xdb, 0x00, 0x43, 0x00, 0x03, 0x02, 0x02, 0x03, 0x02, 0x02, 0x03,
    0x03, 0x03, 0x03, 0x04, 0x03, 0x03, 0x04, 0x05, 0x08, 0x05, 0x05, 0x04, 0x04, 0x05, 0x0a, 0x07,
    0x07, 0x06, 0x08, 0x0c, 0x0a, 0x0c, 0x0c, 0x0b, 0x0a, 0x0b, 0x0b, 0x0d, 0x0e, 0x12, 0x10, 0x0d,
    0x0e, 0x11, 0x0e, 0x0b, 0x0b, 0x10, 0x16, 0x10, 0x11, 0x13, 0x14, 0x15, 0x15, 0x15, 0x0c, 0x0f,
    0x17, 0x18, 0x16, 0x14, 0x18, 0x12, 0x14, 0x15, 0x14, 0xff, 0xc0, 0x00, 0x0b, 0x08, 0x00, 0x01,
    0x00, 0x01, 0x01, 0x01, 0x11, 0x00, 0xff, 0xc4, 0x00, 0x14, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00,
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x09, 0xff, 0xc4, 0x00, 0x14,
    0x10, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
    0x00, 0x00, 0xff, 0xda, 0x00, 0x08, 0x01, 0x01, 0x00, 0x00, 0x3f, 0x00, 0xd2, 0xcf, 0x20, 0xff,
    0xd9,
  ]);
}

export function buildTourFormData({
  tourProgram,
  tourTitle,
  description = 'Hanh trinh tham quan tieu chuan E2E',
  duration = 3,
  departureLocationId,
  destinationLocationId,
  basePrice = 2500000,
  vehicleId = 'VH-OTO-29',
  tourPriceId,
  includeImage = false,
}) {
  const fd = new FormData();
  fd.append('tourProgram', tourProgram || `E2E-${alphaToken(5).toUpperCase()}`);
  fd.append('tourTitle', tourTitle || `Tour Kham Pha ${alphaToken(6)}`);
  fd.append('description', description);
  fd.append('duration', String(duration));
  fd.append('departureLocationId', String(departureLocationId));
  fd.append('destinationLocationId', String(destinationLocationId));
  fd.append('basePrice', String(basePrice));
  fd.append('vehicleId', String(vehicleId));
  fd.append('tourPriceId', String(tourPriceId));
  if (includeImage) {
    fd.append('files', new Blob([minimalJpegBuffer()], { type: 'image/jpeg' }), 'e2e-tour.jpg');
  }
  return fd;
}

/**
 * Minimal valid 1x1 transparent PNG binary buffer.
 */
export function minimalPngBuffer() {
  return Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=',
    'base64',
  );
}

export function buildMultipartImageFormData(
  fieldName,
  buffer,
  filename = 'image.jpg',
  mimeType = 'image/jpeg',
  extraFields = {},
) {
  const fd = new FormData();
  for (const [key, val] of Object.entries(extraFields)) {
    if (val !== undefined && val !== null) {
      fd.append(key, String(val));
    }
  }
  fd.append(fieldName, new Blob([buffer], { type: mimeType }), filename);
  return fd;
}

export function validRolePayload(overrides = {}) {
  return {
    name: `E2E Role ${alphaToken(6)}`,
    description: 'Role created by E2E fixture',
    active: true,
    permissions: [],
    ...overrides,
  };
}

export function validPermissionPayload(overrides = {}) {
  return {
    code: `E2E_PERM_${alphaToken(6).toUpperCase()}`,
    name: `E2E Permission ${alphaToken(4)}`,
    apiPath: `/api/v1/e2e/${alphaToken(6).toLowerCase()}`,
    method: 'GET',
    module: 'E2E',
    ...overrides,
  };
}
