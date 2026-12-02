/**
 * Bước của thanh tiến trình nạp hàng (ShipperTab) suy từ sự kiện tủ, khi đã chọn đơn.
 *
 * @param {string} orderId   mã đơn đang chọn
 * @param {Array<{type?: string, orderId?: string|null}>} kioskEvents sự kiện kiosk đã poll
 * @returns {number} 2..6 (2 = chờ quét QR shipper, 6 = đã nạp xong)
 */
export function buocNapTuSuKien(orderId, kioskEvents) {
  // SHIPPER_VERIFIED được backend ghi với orderId = null (MqttService.handleShipperQr): lúc quét QR
  // định danh tủ chưa biết đơn nào. Lọc cứng `e.orderId === orderId` (60f6cd6) loại mất nó ⇒ thanh
  // kẹt ở bước 2 sau khi quét QR. Backend đã lọc SHIPPER_VERIFIED chỉ còn QR của chính shipper
  // đang đăng nhập (ShipperController#getKioskEvents), nên nhận bản ghi không gắn đơn là an toàn.
  const eventsForActiveOrder = (kioskEvents || []).filter(
    (e) => e.orderId === orderId || (e.type === 'SHIPPER_VERIFIED' && !e.orderId)
  );
  const co = (loai) => eventsForActiveOrder.some((e) => e.type === loai);
  if (co('DEPOSIT_SUCCESS')) return 6;
  if (co('COMPARTMENT_SELECTED')) return 5;
  if (co('ORDER_VALID')) return 4;
  if (co('SHIPPER_VERIFIED')) return 3;
  return 2;
}
