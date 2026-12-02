// Chạy: node --test src/utils/pickupGroup.test.js
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { nganMoGop } from './pickupGroup.js';

const NOW = new Date('2026-12-01T12:00:00').getTime();
const don = (orderId, compartmentIndex, extra = {}) => ({
  orderId, compartmentIndex, lockerId: 'LOCKER_HN_01', customerPhone: '0988123456',
  status: 'DEPOSITED', expiryDeadline: '2026-12-02T23:59:00', ...extra,
});

test('2 đơn cùng khách cùng tủ ⇒ mã của áo (ngăn 2) mở ngăn 2 rồi 1', () => {
  const quan = don('ORD-Q', 1);
  const ao = don('ORD-A', 2);
  assert.deepEqual(nganMoGop(ao, [quan, ao], NOW), [2, 1]);
});

test('đơn ở tủ khác, chưa nạp, quá hạn, đã xong ⇒ không gộp', () => {
  const chinh = don('ORD-1', 1);
  const list = [
    chinh,
    don('ORD-2', 2, { lockerId: 'LOCKER_HN_02' }),
    don('ORD-3', 2, { status: 'PENDING' }),
    don('ORD-4', 2, { expiryDeadline: '2026-12-01T11:00:00' }),
    don('ORD-5', 2, { status: 'COMPLETED' }),
  ];
  assert.deepEqual(nganMoGop(chinh, list, NOW), [1]);
});

test('đơn chưa có ngăn ⇒ rỗng', () => {
  assert.deepEqual(nganMoGop(don('ORD-X', null), [], NOW), []);
});
