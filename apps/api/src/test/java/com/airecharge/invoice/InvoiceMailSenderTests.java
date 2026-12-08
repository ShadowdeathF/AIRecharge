package com.airecharge.invoice;

import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InvoiceMailSenderTests {
    @Test void sendsTheIssuedDocumentToTheDesignatedInvoiceAddress() throws Exception {
        UUID id=UUID.randomUUID();
        var files=mock(InvoiceFileRepository.class);
        var mail=mock(JavaMailSender.class);
        var message=new MimeMessage(Session.getInstance(new Properties()));
        when(mail.createMimeMessage()).thenReturn(message);
        byte[] pdf="%PDF-1.7 test attachment".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        when(files.findById(id)).thenReturn(Optional.of(new InvoiceFile(id,pdf)));
        var sender=new InvoiceMailSender(files,mail);
        ReflectionTestUtils.setField(sender,"from","shop@example.test");
        sender.send(id,"finance@example.test","电子发票","请查收附件");
        verify(mail).send(message);
        message.saveChanges();
        assertEquals("finance@example.test",message.getAllRecipients()[0].toString());
        var parts=(Multipart)message.getContent();
        var attachment=parts.getBodyPart(parts.getCount()-1);
        assertEquals("invoice-"+id+".pdf",attachment.getFileName());
        assertArrayEquals(pdf,attachment.getInputStream().readAllBytes());
    }
}
