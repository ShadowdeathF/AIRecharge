package com.airecharge.invoice;

import jakarta.mail.MessagingException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class InvoiceMailSender {
    private final InvoiceFileRepository files;
    private final JavaMailSender mail;
    @Value("${spring.mail.username:}") private String from;

    /** Called only by the durable notification worker, after issuance has committed. */
    public void send(UUID invoiceId, String recipient, String subject, String body) {
        var file=files.findById(invoiceId).orElseThrow();
        var message=mail.createMimeMessage();
        try {
            var helper=new MimeMessageHelper(message,true,"UTF-8");
            helper.setFrom(from);
            helper.setTo(recipient);
            helper.setSubject(subject);
            helper.setText(body,false);
            helper.addAttachment("invoice-"+invoiceId+".pdf",new ByteArrayResource(file.getContent()),"application/pdf");
        } catch (MessagingException e) {
            throw new MailPreparationException("无法生成发票邮件",e);
        }
        mail.send(message);
    }
}
