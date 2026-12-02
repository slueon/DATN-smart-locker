/**
 * Mở gộp (2026-12-01) — các ngăn sẽ bung ra khi khách dùng MÃ CỦA `order` tại tủ.
 *
 * Khớp luật backend `PickupService.moGopDonCungKhach`: cùng tủ, cùng SĐT, trạng thái
 * DEPOSITED/PICKUP_OPENED, có số ngăn, chưa quá hạn lưu kho. Ngăn của chính đơn đứng đầu.
 * `orders` là danh sách đơn của chính khách (API by-phone), nên không lộ ngăn người khác.
 *
 * @returns {number[]} số ngăn 1-based, không trùng
 */
export function nganMoGop(order, orders, now = Date.now()) {
  if (!order || order.compartmentIndex == null) return [];
  const phone = (order.customerPhone || '').trim().toLowerCase();
  const cungNhom = (orders || []).filter((o) => o
    && o.orderId !== order.orderId
    && o.lockerId && o.lockerId === order.lockerId
    && (o.customerPhone || '').trim().toLowerCase() === phone
    && (o.status === 'DEPOSITED' || o.status === 'PICKUP_OPENED')
    && o.compartmentIndex != null
    && !(o.expiryDeadline && new Date(o.expiryDeadline).getTime() < now));
  const khac = [...new Set(cungNhom.map((o) => Number(o.compartmentIndex)))]
    .filter((n) => n !== Number(order.compartmentIndex))
    .sort((a, b) => a - b);
  return [Number(order.compartmentIndex), ...khac];
}
