// Chạy: node --test src/utils/lockerHealth.test.js
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { getLockerHealth, HEARTBEAT_FRESH_MS } from './lockerHealth.js';

const cachDay = (ms) => new Date(Date.now() - ms).toISOString();

test('tủ thật vừa mất kết nối (nhịp tim còn mới) ⇒ Offline ngay, không chờ 5 phút', () => {
  const h = getLockerHealth({ connectionStatus: 'OFFLINE', lastHeartbeat: cachDay(10_000) });
  assert.equal(h.label, 'Offline');
  assert.equal(h.tone, 'rose');
});

test('tủ thật còn nhịp tim, không báo mất kết nối ⇒ Online', () => {
  assert.equal(getLockerHealth({ connectionStatus: 'ONLINE', lastHeartbeat: cachDay(30_000) }).label, 'Online');
});

test('DB còn ghi ONLINE nhưng tủ im quá 5 phút ⇒ vẫn Offline', () => {
  const locker = { connectionStatus: 'ONLINE', lastHeartbeat: cachDay(HEARTBEAT_FRESH_MS + 1000) };
  assert.equal(getLockerHealth(locker).label, 'Offline');
});

test('tủ đang bảo trì mà còn nhịp tim ⇒ không bị tính là mất kết nối', () => {
  assert.equal(getLockerHealth({ connectionStatus: 'MAINTENANCE', lastHeartbeat: cachDay(30_000) }).key, 'ONLINE');
});

test('tủ ảo ⇒ luôn Online, kể cả khi cột ghi OFFLINE', () => {
  assert.equal(getLockerHealth({ isVirtual: true, connectionStatus: 'OFFLINE', lastHeartbeat: null }).key, 'VIRTUAL');
});
