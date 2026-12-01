import crypto from 'node:crypto';

/**
 * Matches Java `URLEncoder.encode(value, StandardCharsets.UTF_8)` byte-for-byte.
 * Unreserved in Java URLEncoder: A-Z a-z 0-9 . - * _ ; space -> '+' ; everything else -> %XX uppercase hex.
 */
export function javaUrlEncode(value) {
  const bytes = Buffer.from(String(value), 'utf8');
  let out = '';
  for (const b of bytes) {
    if (
      (b >= 0x41 && b <= 0x5a) || // A-Z
      (b >= 0x61 && b <= 0x7a) || // a-z
      (b >= 0x30 && b <= 0x39) || // 0-9
      b === 0x2e || // .
      b === 0x2d || // -
      b === 0x2a || // *
      b === 0x5f // _
    ) {
      out += String.fromCharCode(b);
    } else if (b === 0x20) {
      out += '+';
    } else {
      out += '%' + b.toString(16).toUpperCase().padStart(2, '0');
    }
  }
  return out;
}

/**
 * Exact equivalent of `VnPaySignature.canonicalQuery(Map<String, String> fields)`:
 * TreeMap lexicographical sort over keys, filtering null/empty values, UTF-8 form-URL-encoded.
 */
export function canonicalQuery(fields) {
  const keys = Object.keys(fields || {}).sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
  const parts = [];
  for (const key of keys) {
    const val = fields[key];
    if (val === null || val === undefined) continue;
    const str = String(val);
    if (str.length === 0) continue;
    parts.push(`${javaUrlEncode(key)}=${javaUrlEncode(str)}`);
  }
  return parts.join('&');
}

export function hmacSha512Hex(secretKey, data) {
  if (!secretKey || data === null || data === undefined) {
    throw new Error('Missing secretKey or data for VNPay HMAC-SHA512');
  }
  return crypto.createHmac('sha512', secretKey).update(Buffer.from(String(data), 'utf8')).digest('hex');
}

export function signVnpayParams(fields, secretKey) {
  const filtered = { ...fields };
  delete filtered.vnp_SecureHash;
  delete filtered.vnp_SecureHashType;
  const query = canonicalQuery(filtered);
  return hmacSha512Hex(secretKey, query);
}

export function verifyVnpayParams(fields, secretKey) {
  const received = fields?.vnp_SecureHash;
  if (typeof received !== 'string' || received.length !== 128) {
    return false;
  }
  const expected = signVnpayParams(fields, secretKey);
  const a = Buffer.from(expected, 'ascii');
  const b = Buffer.from(received.toLowerCase(), 'ascii');
  if (a.length !== b.length) return false;
  return crypto.timingSafeEqual(a, b);
}

export function extractVnpayUrlParams(paymentUrl) {
  const parsed = new URL(paymentUrl);
  const params = {};
  for (const [k, v] of parsed.searchParams.entries()) {
    params[k] = v;
  }
  return params;
}

export function formatVietnamVnpayTimestamp(date = new Date()) {
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone: 'Asia/Ho_Chi_Minh',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
  }).formatToParts(date);
  const map = Object.fromEntries(parts.map((p) => [p.type, p.value]));
  return `${map.year}${map.month}${map.day}${map.hour}${map.minute}${map.second}`;
}

export function buildSignedVnpayCallback(paymentUrl, overrides = {}, secretKey) {
  const source = extractVnpayUrlParams(paymentUrl);
  const params = {
    vnp_TmnCode: overrides.vnp_TmnCode ?? source.vnp_TmnCode,
    vnp_Amount: overrides.vnp_Amount ?? source.vnp_Amount,
    vnp_BankCode: overrides.vnp_BankCode ?? 'NCB',
    vnp_BankTranNo: overrides.vnp_BankTranNo ?? `VNP${Date.now()}`,
    vnp_CardType: overrides.vnp_CardType ?? 'ATM',
    vnp_OrderInfo: overrides.vnp_OrderInfo ?? source.vnp_OrderInfo ?? `Thanh toan tour`,
    vnp_PayDate: overrides.vnp_PayDate ?? source.vnp_CreateDate ?? formatVietnamVnpayTimestamp(),
    vnp_ResponseCode: overrides.vnp_ResponseCode ?? '00',
    vnp_TransactionNo: overrides.vnp_TransactionNo ?? String(Math.floor(10000000 + Math.random() * 89999999)),
    vnp_TransactionStatus: overrides.vnp_TransactionStatus ?? '00',
    vnp_TxnRef: overrides.vnp_TxnRef ?? source.vnp_TxnRef,
  };
  for (const [k, v] of Object.entries(overrides)) {
    if (v === undefined || v === null) {
      delete params[k];
    } else {
      params[k] = String(v);
    }
  }
  const secureHash = signVnpayParams(params, secretKey);
  return {
    ...params,
    vnp_SecureHash: secureHash,
  };
}
