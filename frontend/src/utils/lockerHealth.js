/**
 * GĐ8 — helper sức khoẻ trạm tủ, DÙNG CHUNG cho `AdminTab` và `LockerNetworkMapTab`.
 *
 * <p><b>Vì sao tách ra file riêng thay vì copy:</b> hai màn hình (dashboard KPI và bản đồ quản
 * trị) phải nói **cùng một ngôn ngữ** về trạng thái tủ. Nếu mỗi nơi tự viết ngưỡng, chỉ cần ai
 * sửa 5 phút thành 3 phút ở một chỗ là hai màn hình hiển thị mâu thuẫn — admin nhìn bản đồ thấy
 * đỏ, nhìn dashboard thấy xanh, và không ai biết cái nào đúng.
 *
 * <p><b>Vì sao KHÔNG tin `connectionStatus = ONLINE`:</b> backend cập nhật cột đó khi có bản tin MQTT
 * nhưng KHÔNG có scheduler chuyển sang OFFLINE khi tủ im lặng. Đo thật ngày 10/11: cả 10 tủ ghi
 * `ONLINE` trong khi HN_02 im 17 giờ, HN_04–10 im 3 ngày. Muốn hiện Online phải có `lastHeartbeat` mới.
 *
 * <p><b>Chiều `OFFLINE` thì tin ngay:</b> đó là lúc broker báo tủ đã mất kết nối (Last Will, khoảng
 * 10 giây sau khi mất điện). Ngưỡng 5 phút chỉ còn để dự phòng khi backend lỡ mất tin này.
 */

/** Dưới ngưỡng này: coi là đang online. Quá ngưỡng: Offline (bỏ mức "Không rõ" ở GĐ66). */
export const HEARTBEAT_FRESH_MS = 5 * 60 * 1000;

/** Broker đã báo tủ mất kết nối. Chỉ có nghĩa với tủ thật. */
export const isReportedOffline = (locker) =>
  String(locker?.connectionStatus || '').toUpperCase() === 'OFFLINE';

/**
 * Thời gian tương đối tiếng Việt: "vừa xong" / "12 phút trước" / "2 ngày trước".
 *
 * @param {string|number|Date|null} iso thời điểm nhịp tim cuối
 */
export const formatRelativeTime = (iso) => {
  if (!iso) return 'chưa từng gửi';
  const t = new Date(iso).getTime();
  if (Number.isNaN(t)) return 'không rõ';
  const diffSec = Math.max(0, Math.round((Date.now() - t) / 1000));
  if (diffSec < 60) return 'vừa xong';
  const diffMin = Math.round(diffSec / 60);
  if (diffMin < 60) return `${diffMin} phút trước`;
  const diffHour = Math.round(diffMin / 60);
  if (diffHour < 24) return `${diffHour} giờ trước`;
  return `${Math.round(diffHour / 24)} ngày trước`;
};

/**
 * Trạng thái một tủ. GĐ12: chia làm hai loại.
 *
 * <p><b>Tủ ảo</b> ({@code isVirtual === true}) — khai báo trong CSDL, không có thiết bị nên không
 * bao giờ có nhịp tim. Nếu suy thuần từ nhịp tim thì chúng luôn hiện "Mất kết nối" — sai sự thật
 * theo hướng ngược lại (chúng không hỏng, chúng không tồn tại về mặt thiết bị). Nhánh này phải
 * đứng TRƯỚC mọi nhánh dựa trên {@code ageMs}.
 *
 * <p><b>Tủ thật</b> — GĐ66: chỉ còn 2 mức. Nhịp tim &lt; 5 phút và broker không báo mất kết nối là
 * Online (xanh), còn lại là Offline (đỏ). Bỏ mức "Không rõ" 5–60 phút để admin chỉ phải đọc
 * xanh/đỏ/xám.
 *
 * @returns {{key: string, label: string, tone: 'emerald'|'rose', rel: string, ageMs: number|null, isVirtual: boolean}}
 *   `tone` dùng để tô màu: emerald = xanh (online), rose = đỏ (offline).
 */
export const getLockerHealth = (locker) => {
  const hb = locker?.lastHeartbeat ? new Date(locker.lastHeartbeat).getTime() : null;
  const ageMs = hb != null && !Number.isNaN(hb) ? Date.now() - hb : null;
  const rel = formatRelativeTime(locker?.lastHeartbeat);
  const isVirtual = locker?.isVirtual === true;

  // GĐ12 — nhãn phải NÓI RÕ đây là tủ khai báo, không phải tủ đang chạy thật. Vẫn giữ `rel`
  // (thời gian nhịp tim cuối) để người đọc biết tủ này không có thiết bị gửi nhịp tim.
  if (isVirtual) {
    return { key: 'VIRTUAL', label: 'Online (tủ ảo)', tone: 'emerald', rel, ageMs, isVirtual };
  }

  if (ageMs == null) {
    return { key: 'NEVER', label: 'Chưa có tín hiệu', tone: 'rose', rel, ageMs, isVirtual };
  }
  if (ageMs > HEARTBEAT_FRESH_MS || isReportedOffline(locker)) {
    return { key: 'STALE', label: 'Offline', tone: 'rose', rel, ageMs, isVirtual };
  }
  return { key: 'ONLINE', label: 'Online', tone: 'emerald', rel, ageMs, isVirtual };
};

/** Màu hex ứng với tone — dùng cho Leaflet (nhận chuỗi màu, không nhận class Tailwind). */
export const TONE_HEX = {
  emerald: '#10b981',
  rose: '#ef4444',
};
