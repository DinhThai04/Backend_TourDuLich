import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { E2E_ROOT, loadConfig } from '../lib/config.mjs';
import {
  buildSignedVnpayCallback,
  canonicalQuery,
  extractVnpayUrlParams,
  signVnpayParams,
  verifyVnpayParams,
} from '../lib/vnpay_signer.mjs';
import { assertJwtClaims, decodeJwt } from '../lib/http_client.mjs';
import { decodeSocketPacket, encodeEventPacket } from '../lib/socketio_client.mjs';
import {
  VERIFIED_VIETNAM_ADDRESSES,
  isValidVietnamAddressFormat,
  minimalJpegBuffer,
  uniquePersonName,
  uniquePhone,
  validAdultPassenger,
  validChildPassenger,
  validCustomerRegisterPayload,
} from '../lib/fixtures.mjs';

test('SelfTest 1: VNPay canonicalQuery uses TreeMap lexicographical sort and Java UTF-8 URL encoding', () => {
  const q = canonicalQuery({
    vnp_TxnRef: 'ORD 123',
    vnp_Amount: '350000000',
    vnp_OrderInfo: 'Thanh toán tour Đà Nẵng!',
    vnp_Empty: '',
    vnp_Null: null,
  });
  assert.equal(
    q,
    'vnp_Amount=350000000&vnp_OrderInfo=Thanh+to%C3%A1n+tour+%C4%90%C3%A0+N%E1%BA%B5ng%21&vnp_TxnRef=ORD+123',
  );
});

test('SelfTest 2: VNPay HMAC-SHA512 produces 128-hex lowercase signature and rejects tampering', () => {
  const secret = 'test_vnpay_secret_key_for_unit_self_test';
  const fields = {
    vnp_TmnCode: 'TMN01',
    vnp_Amount: '1000000',
    vnp_TxnRef: 'REF001',
    vnp_ResponseCode: '00',
    vnp_SecureHashType: 'HMACSHA512',
    vnp_SecureHash: 'should_be_ignored_when_signing',
  };
  const sig = signVnpayParams(fields, secret);
  assert.match(sig, /^[a-f0-9]{128}$/);
  assert.equal(verifyVnpayParams({ ...fields, vnp_SecureHash: sig }, secret), true);
  assert.equal(verifyVnpayParams({ ...fields, vnp_Amount: '9999999', vnp_SecureHash: sig }, secret), false);
  assert.equal(verifyVnpayParams({ ...fields, vnp_SecureHash: 'a'.repeat(128) }, secret), false);
});

test('SelfTest 3: VNPay URL extractor & signed callback builder preserve vnp_TxnRef and vnp_Amount', () => {
  const secret = 'callback_secret_key_12345';
  const url =
    'https://sandbox.vnpayment.vn/paymentv2/vpcpay.html?vnp_TmnCode=MOCK01&vnp_Amount=50000000&vnp_TxnRef=TXN999&vnp_CreateDate=20261127100000&vnp_SecureHash=abc';
  const extracted = extractVnpayUrlParams(url);
  assert.equal(extracted.vnp_TxnRef, 'TXN999');
  assert.equal(extracted.vnp_Amount, '50000000');

  const signed = buildSignedVnpayCallback(url, { vnp_ResponseCode: '00', vnp_TransactionStatus: '00' }, secret);
  assert.equal(signed.vnp_TxnRef, 'TXN999');
  assert.equal(signed.vnp_TmnCode, 'MOCK01');
  assert.equal(verifyVnpayParams(signed, secret), true);
});

test('SelfTest 4: JWT decoder validates HS256 header and expected claims', () => {
  const header = Buffer.from(JSON.stringify({ alg: 'HS256', typ: 'JWT' })).toString('base64url');
  const payload = Buffer.from(
    JSON.stringify({
      sub: '42',
      iss: 'tour.com',
      exp: Math.floor(Date.now() / 1000) + 3600,
      jti: '11111111-1111-4111-8111-111111111111',
      tokenType: 'access',
      sessionEpoch: 1,
      credentialVersion: 1,
      scope: 'ROLE_USER',
    }),
  ).toString('base64url');
  const token = `${header}.${payload}.fakesig`;

  const decoded = decodeJwt(token);
  assert.equal(decoded.payload.sub, '42');
  const validated = assertJwtClaims(token, 'access');
  assert.equal(validated.scope, 'ROLE_USER');
  assert.throws(() => assertJwtClaims(token, 'refresh'), /Expected tokenType=refresh/);
});

test('SelfTest 5: Socket.IO v4 packet codec encodes and decodes EIO/SIO packets accurately', () => {
  const encoded = encodeEventPacket('join_room', 'tour_15');
  assert.equal(encoded, '42["join_room","tour_15"]');

  const openPkt = decodeSocketPacket('0{"sid":"abc","pingInterval":25000}');
  assert.equal(openPkt.eioType, 'open');
  assert.equal(openPkt.data.sid, 'abc');

  assert.equal(decodeSocketPacket('2').eioType, 'ping');
  assert.equal(decodeSocketPacket('3').eioType, 'pong');

  const connPkt = decodeSocketPacket('40{"sid":"s1"}');
  assert.equal(connPkt.sioType, 'connect');
  assert.equal(connPkt.data.sid, 's1');

  const evPkt = decodeSocketPacket('42["new_review",{"id":7,"tourId":15,"rating":5}]');
  assert.equal(evPkt.sioType, 'event');
  assert.equal(evPkt.eventName, 'new_review');
  assert.equal(evPkt.payload.tourId, 15);
});

test('SelfTest 6: vietnamAddress.json catalog entries match PassengerAddress format strictly', () => {
  for (const addr of VERIFIED_VIETNAM_ADDRESSES) {
    assert.equal(isValidVietnamAddressFormat(addr.full), true, `Expected valid address: ${addr.full}`);
  }
  assert.equal(isValidVietnamAddressFormat('123 Fake St, Ward X, Province Y'), false);
  assert.equal(isValidVietnamAddressFormat(', Phường Ba Đình, Thành phố Hà Nội'), false);
  assert.equal(isValidVietnamAddressFormat('No commas here'), false);
});

test('SelfTest 7: Fixture generators obey RegisterRequest, CustomerRequest, and JPEG binary rules', () => {
  const nameRx = /^[\p{L}\p{M}]+(?: +[\p{L}\p{M}]+)*$/u;
  const person = uniquePersonName('Nguyen');
  assert.match(person, nameRx);
  assert.match(uniquePhone(), /^0[0-9]{9,10}$/);

  const reg = validCustomerRegisterPayload();
  assert.match(reg.username, nameRx);
  assert.equal(isValidVietnamAddressFormat(reg.address), true);

  const adult = validAdultPassenger();
  assert.match(adult.fullName, nameRx);
  assert.ok(['Male', 'Female'].includes(adult.gender));

  const child = validChildPassenger();
  assert.match(child.guardianName, nameRx);
  assert.match(child.guardianPhone, /^0[0-9]{9,10}$/);

  const jpg = minimalJpegBuffer();
  assert.equal(jpg[0], 0xff);
  assert.equal(jpg[1], 0xd8);
  assert.equal(jpg[jpg.length - 2], 0xff);
  assert.equal(jpg[jpg.length - 1], 0xd9);
});

test('SelfTest 8: Live mode isolation check guarantees mock_gateway.mjs is never statically imported or loaded in live mode', () => {
  const configSrc = fs.readFileSync(path.join(E2E_ROOT, 'lib/config.mjs'), 'utf8');
  assert.equal(/^\s*import\s+.*mock_gateway/m.test(configSrc), false, 'config.mjs must not statically import mock_gateway.mjs');

  const testFiles = fs
    .readdirSync(path.join(E2E_ROOT, 'tests'))
    .filter((f) => f.endsWith('.mjs'));
  for (const file of testFiles) {
    const src = fs.readFileSync(path.join(E2E_ROOT, 'tests', file), 'utf8');
    if (file === 'self_test.harness.test.mjs') {
      assert.equal(/^\s*import\s+.*mock_gateway/m.test(src), false, `${file} must not import mock_gateway`);
    } else {
      assert.equal(/mock_gateway/.test(src), false, `${file} must not reference mock_gateway directly`);
    }
  }

  const savedMode = process.env.E2E_MODE;
  try {
    process.env.E2E_MODE = 'live';
    const cfg = loadConfig();
    assert.equal(cfg.mode, 'live');
    assert.equal(cfg.mockHandle, undefined);
  } finally {
    if (savedMode === undefined) delete process.env.E2E_MODE;
    else process.env.E2E_MODE = savedMode;
  }
});

test('SelfTest 9: GATEWAY_URL takes precedence over BASE_URL and populates gatewayUrl and baseUrl', () => {
  const savedGateway = process.env.GATEWAY_URL;
  const savedBase = process.env.BASE_URL;
  try {
    process.env.BASE_URL = 'http://fallback.example:8888/';
    process.env.GATEWAY_URL = 'http://primary.example:9999/';
    const cfg = loadConfig();
    assert.equal(cfg.gatewayUrl, 'http://primary.example:9999');
    assert.equal(cfg.baseUrl, 'http://primary.example:9999');

    delete process.env.GATEWAY_URL;
    const fallbackCfg = loadConfig();
    assert.equal(fallbackCfg.gatewayUrl, 'http://fallback.example:8888');
    assert.equal(fallbackCfg.baseUrl, 'http://fallback.example:8888');
  } finally {
    if (savedGateway === undefined) delete process.env.GATEWAY_URL;
    else process.env.GATEWAY_URL = savedGateway;
    if (savedBase === undefined) delete process.env.BASE_URL;
    else process.env.BASE_URL = savedBase;
  }
});

test('SelfTest 10: FRONTEND_ENABLED controls config.frontendEnabled with true default', () => {
  const savedFrontend = process.env.FRONTEND_ENABLED;
  try {
    delete process.env.FRONTEND_ENABLED;
    assert.equal(loadConfig().frontendEnabled, true);

    process.env.FRONTEND_ENABLED = 'false';
    assert.equal(loadConfig().frontendEnabled, false);

    process.env.FRONTEND_ENABLED = 'true';
    assert.equal(loadConfig().frontendEnabled, true);
  } finally {
    if (savedFrontend === undefined) delete process.env.FRONTEND_ENABLED;
    else process.env.FRONTEND_ENABLED = savedFrontend;
  }
});

test('SelfTest 11: run_e2e.sh is executable and forwards CLI / env options cleanly', () => {
  const shPath = path.join(E2E_ROOT, 'run_e2e.sh');
  const st = fs.statSync(shPath);
  assert.ok((st.mode & 0o111) !== 0, 'run_e2e.sh must have executable permission');

  const helpOut = execFileSync(shPath, ['--help'], { encoding: 'utf8' });
  assert.match(helpOut, /--mode=live\|mock/);
  assert.match(helpOut, /--tier=all\|self\|1\|2\|3\|4/);
});

test('SelfTest 12: run_e2e.mjs validates E2E_TIER env var and CLI --tier= override', () => {
  const mjsPath = path.join(E2E_ROOT, 'run_e2e.mjs');
  let badEnvExit = 0;
  try {
    execFileSync(process.execPath, [mjsPath], {
      env: { ...process.env, E2E_TIER: 'bogus_tier' },
      stdio: 'pipe',
    });
  } catch (err) {
    badEnvExit = err.status;
  }
  assert.equal(badEnvExit, 2, 'Invalid E2E_TIER must exit with status 2');

  // CLI --tier=self overrides invalid E2E_TIER? Wait: use --help to avoid recursive spawn, and test invalid --tier=bogus exits 2
  let badCliExit = 0;
  try {
    execFileSync(process.execPath, [mjsPath, '--tier=nope'], {
      env: { ...process.env, E2E_TIER: 'self' },
      stdio: 'pipe',
    });
  } catch (err) {
    badCliExit = err.status;
  }
  assert.equal(badCliExit, 2, 'Invalid CLI --tier= must exit with status 2 even when E2E_TIER is valid');
});
