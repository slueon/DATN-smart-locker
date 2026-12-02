// Chạy: node --test src/utils/depositProgress.test.js
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { buocNapTuSuKien } from './depositProgress.js';

// Đúng hình dạng backend ghi ở MqttService.handleShipperQr: SHIPPER_VERIFIED không có orderId
// (tủ chưa biết đơn nào khi shipper quét QR định danh), chỉ có shipperId.
const verified = { seq: 10, type: 'SHIPPER_VERIFIED', orderId: null, shipperId: 'shipper_a' };

test('quét QR shipper xong (sự kiện không gắn đơn) ⇒ sang bước 3', () => {
  assert.equal(buocNapTuSuKien('ORD-1', [verified]), 3);
});

test('chưa có sự kiện ⇒ bước 2', () => {
  assert.equal(buocNapTuSuKien('ORD-1', []), 2);
});

test('ORDER_VALID của đơn đang chọn ⇒ bước 4', () => {
  const ev = [{ seq: 11, type: 'ORDER_VALID', orderId: 'ORD-1' }, verified];
  assert.equal(buocNapTuSuKien('ORD-1', ev), 4);
});

test('sự kiện ORDER_VALID / DEPOSIT_SUCCESS của ĐƠN KHÁC không đẩy bước đơn đang chọn', () => {
  const ev = [
    { seq: 12, type: 'DEPOSIT_SUCCESS', orderId: 'ORD-2' },
    { seq: 11, type: 'ORDER_VALID', orderId: 'ORD-2' },
  ];
  assert.equal(buocNapTuSuKien('ORD-1', ev), 2);
});

test('SHIPPER_VERIFIED gắn đơn khác (nếu có) không tính cho đơn đang chọn', () => {
  const ev = [{ seq: 13, type: 'SHIPPER_VERIFIED', orderId: 'ORD-2' }];
  assert.equal(buocNapTuSuKien('ORD-1', ev), 2);
});

test('DEPOSIT_SUCCESS của đơn đang chọn ⇒ bước 6', () => {
  const ev = [{ seq: 14, type: 'DEPOSIT_SUCCESS', orderId: 'ORD-1' }, verified];
  assert.equal(buocNapTuSuKien('ORD-1', ev), 6);
});
