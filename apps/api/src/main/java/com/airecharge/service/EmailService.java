package com.airecharge.service;

import java.util.UUID;

public interface EmailService {

    void sendDeliveryEmail(UUID orderId);

    void sendReceiptEmail(UUID orderId);
}
