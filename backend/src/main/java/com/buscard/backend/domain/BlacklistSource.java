package com.buscard.backend.domain;

/**
 * Lý do thẻ bị đưa vào danh sách đen, theo thứ tự ưu tiên tăng dần: mỗi thẻ có một mục, và lý do yếu hơn không bao giờ
 * ghi đè lý do mạnh hơn (nên hủy báo mất không thể gỡ lệnh cấm do gian lận hoặc do admin đặt).
 */
public enum BlacklistSource {
    LOST, MANUAL, FRAUD, REPLACED, REVOKED
}
