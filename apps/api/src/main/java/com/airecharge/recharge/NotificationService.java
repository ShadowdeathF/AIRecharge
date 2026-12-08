package com.airecharge.recharge;

import com.airecharge.service.EmailService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationService {
    private final MailNotices notices;
    private final JavaMailSender mail;
    private final EmailService legacyMail;
    private final com.airecharge.invoice.InvoiceMailSender invoiceMail;
    private final TransactionTemplate transactions;

    @Value("${mail.enabled:false}")
    private boolean enabled;

    @Value("${spring.mail.username:}")
    private String from;

    /** Enqueue in the transaction that owns and locks this business event. */
    @Transactional
    public void enqueue(String eventKey, String email, String subject, String body) {
        if (email == null || email.isBlank() || notices.existsByEventKey(eventKey)) return;
        MailNotice notice = new MailNotice();
        notice.setEventKey(eventKey);
        notice.setRecipient(email);
        notice.setSubject(subject);
        notice.setBody(body);
        notices.save(notice);
    }

    @Transactional
    public void delivery(UUID orderId, String recipient) {
        String key = "cdk-delivery:" + orderId;
        if (recipient == null || recipient.isBlank() || notices.existsByEventKey(key)) return;
        MailNotice notice = new MailNotice();
        notice.setEventKey(key);
        notice.setDeliveryOrderId(orderId);
        notices.save(notice);
    }

    @Scheduled(
            scheduler = "mailScheduler",
            initialDelayString = "${recharge.mail-initial-ms:10000}",
            fixedDelayString = "${recharge.mail-delay-ms:10000}")
    public void dispatch() {
        if (!enabled) return;
        for (UUID id : notices.due(LocalDateTime.now(), PageRequest.of(0, 30)))
            transactions.executeWithoutResult(tx -> send(id));
    }

    private void send(UUID id) {
        var notice = notices.lock(id).orElseThrow();
        var now = LocalDateTime.now();
        if (notice.getNextAttempt() == null || notice.getNextAttempt().isAfter(now)) return;
        notice.setAttempts(notice.getAttempts() + 1);
        try {
            if (notice.getEventKey().startsWith("guest-receipt:"))
                legacyMail.sendReceiptEmail(notice.getDeliveryOrderId());
            else if (notice.getDeliveryOrderId() != null)
                legacyMail.sendDeliveryEmail(notice.getDeliveryOrderId());
            else if (notice.getEventKey().startsWith("invoice-issued:")) {
                UUID invoiceId =
                        UUID.fromString(notice.getEventKey().substring("invoice-issued:".length()));
                invoiceMail.send(
                        invoiceId, notice.getRecipient(), notice.getSubject(), notice.getBody());
            } else {
                SimpleMailMessage message = new SimpleMailMessage();
                message.setFrom(from);
                message.setTo(notice.getRecipient());
                message.setSubject(notice.getSubject());
                message.setText(notice.getBody());
                mail.send(message);
            }
            notice.setSentAt(now);
            notice.setNextAttempt(null);
        } catch (RuntimeException ex) {
            notice.setNextAttempt(
                    now.plusSeconds(Math.min(86400, 15L << Math.min(13, notice.getAttempts()))));
            log.warn("Mail notice {} deferred after attempt {}", id, notice.getAttempts());
        }
    }
}
