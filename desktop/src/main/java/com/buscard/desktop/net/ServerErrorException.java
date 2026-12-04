package com.buscard.desktop.net;

/**
 * Backend (hoặc thứ gì đứng trước nó) đã trả lời, nhưng thất bại với yêu cầu này (5xx, 408, chuyển hướng bất ngờ).
 * Các yêu cầu khác vẫn có thể thành công.
 */
public class ServerErrorException extends BackendUnavailableException {

    public ServerErrorException(String message) {
        super(message, null);
    }
}
