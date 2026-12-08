package com.airecharge.invoice;

import com.airecharge.common.ApiResponse;
import com.airecharge.context.RequestContext;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/user/invoices")
public class InvoiceController {
    private final InvoiceService service;

    public record Input(UUID orderId,String invoiceType,Map<String,Object> details) {}

    @GetMapping
    public ApiResponse<?> list(@RequestParam(defaultValue="1") int page) {
        return ApiResponse.success(service.list(RequestContext.getUserId(),null,page));
    }

    @GetMapping("/orders")
    public ApiResponse<?> orders(@RequestParam(defaultValue="1") int page) {
        return ApiResponse.success(service.eligible(RequestContext.getUserId(),page));
    }

    @PostMapping
    public ApiResponse<?> apply(@RequestBody Input input) {
        if (input.orderId()==null) throw new com.airecharge.exception.BusinessException(com.airecharge.constant.ErrorCode.BAD_REQUEST,"请选择订单");
        return ApiResponse.success(service.apply(RequestContext.getUserId(),input.orderId(),input.invoiceType(),input.details()));
    }

    @PostMapping("/{id}/resubmit")
    public ApiResponse<?> resubmit(@PathVariable UUID id,@RequestBody Input input) {
        return ApiResponse.success(service.correct(id,RequestContext.getUserId(),input.details()));
    }

    @PostMapping("/{id}/cancel")
    public ApiResponse<?> cancel(@PathVariable UUID id) {
        service.cancel(id,RequestContext.getUserId());
        return ApiResponse.success(null);
    }

    @GetMapping("/{id}/file")
    public ResponseEntity<byte[]> file(@PathVariable UUID id) {
        return download(id,service.file(id,RequestContext.getUserId()));
    }

    static ResponseEntity<byte[]> download(UUID id,byte[] data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=invoice-"+id+".pdf")
                .contentType(MediaType.APPLICATION_PDF).body(data);
    }

    @GetMapping("/profiles")
    public ApiResponse<?> profiles() {
        return ApiResponse.success(service.profiles(RequestContext.getUserId()));
    }

    @PostMapping("/profiles")
    public ApiResponse<?> addProfile(@RequestBody Input input) {
        return ApiResponse.success(service.saveProfile(RequestContext.getUserId(),null,input.invoiceType(),input.details()));
    }

    @PutMapping("/profiles/{id}")
    public ApiResponse<?> updateProfile(@PathVariable UUID id,@RequestBody Input input) {
        return ApiResponse.success(service.saveProfile(RequestContext.getUserId(),id,input.invoiceType(),input.details()));
    }

    @DeleteMapping("/profiles/{id}")
    public ApiResponse<?> deleteProfile(@PathVariable UUID id) {
        service.removeProfile(RequestContext.getUserId(),id);
        return ApiResponse.success(null);
    }
}
