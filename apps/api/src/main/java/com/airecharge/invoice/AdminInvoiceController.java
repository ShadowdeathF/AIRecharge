package com.airecharge.invoice;

import com.airecharge.common.ApiResponse;
import com.airecharge.context.RequestContext;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/admin/invoices")
public class AdminInvoiceController {
    private final InvoiceService service;
    public record Rejection(String reason) {}

    @GetMapping
    public ApiResponse<?> list(@RequestParam(required=false) InvoiceApplication.Status status,
                               @RequestParam(defaultValue="1") int page) {
        return ApiResponse.success(service.list(null,status,page));
    }

    @PostMapping("/{id}/approve")
    public ApiResponse<?> approve(@PathVariable UUID id) {
        return ApiResponse.success(service.review(id,RequestContext.getUserId(),true,null));
    }

    @PostMapping("/{id}/reject")
    public ApiResponse<?> reject(@PathVariable UUID id,@RequestBody Rejection input) {
        return ApiResponse.success(service.review(id,RequestContext.getUserId(),false,input.reason()));
    }

    @PostMapping(path="/{id}/issue",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<?> issue(@PathVariable UUID id,@RequestParam("invoice_number") String number,
                                @RequestParam("issued_amount") BigDecimal amount,@RequestParam MultipartFile file) {
        return ApiResponse.success(service.issue(id,RequestContext.getUserId(),number,amount,file));
    }

    @GetMapping("/{id}/file")
    public ResponseEntity<byte[]> file(@PathVariable UUID id) {
        return InvoiceController.download(id,service.file(id,null));
    }

    @GetMapping("/export")
    public void export(@RequestParam(required=false) InvoiceApplication.Status status,HttpServletResponse response) throws IOException {
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=invoice-applications.csv");
        response.setHeader(HttpHeaders.CACHE_CONTROL,"no-store");
        service.export(status,response.getWriter());
    }
}
