package com.airecharge.invoice;

import com.airecharge.common.PageResult;
import com.airecharge.constant.*;
import com.airecharge.entity.Order;
import com.airecharge.exception.BusinessException;
import com.airecharge.recharge.NotificationService;
import com.airecharge.repository.OrderRepository;
import com.airecharge.invoice.InvoiceApplication.Status;
import jakarta.mail.internet.InternetAddress;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
@Transactional
public class InvoiceService {
    private final InvoiceRepository invoices;
    private final InvoiceProfileRepository profiles;
    private final InvoiceFileRepository files;
    private final InvoiceEventRepository events;
    private final OrderRepository orders;
    private final NotificationService notifications;

    @Value("${mail.site-url:}") private String siteUrl;
    private static final int PAGE_SIZE = 20;
    private static final Sort NEWEST = Sort.by(Sort.Direction.DESC,"createdAt","id");
    private static final int MAX_PDF_BYTES = 5 * 1024 * 1024;

    public Map<String,Object> validateDetails(String type, Map<String,Object> input) {
        if ("NONE".equals(type)) return Map.of();
        boolean special = "SPECIAL".equals(type);
        if (!special && !"NORMAL".equals(type)) throw invalid("请选择普票或专票");
        if (input == null) throw invalid("请填写开票资料");
        Map<String,Object> result = new LinkedHashMap<>();
        for (String field : List.of("title","tax_id","email","address","phone","bank_name","bank_account")) {
            Object raw = input.get(field);
            if (raw != null && !(raw instanceof String)) throw invalid("开票资料格式无效");
            String value = raw == null ? "" : ((String)raw).strip();
            if (value.length()>255 || value.chars().anyMatch(Character::isISOControl)) throw invalid("开票资料过长或含控制字符");
            if (value.isEmpty() && (special || field.equals("title") || field.equals("email"))) throw invalid("请填写完整的开票资料");
            result.put(field,value);
        }
        String email = (String) result.get("email");
        try {
            InternetAddress recipient = new InternetAddress(email,true);
            recipient.validate();
            if (!email.equals(recipient.getAddress()) || !email.contains("@")) throw invalid("请输入有效的接收邮箱");
        } catch (jakarta.mail.internet.AddressException e) {
            throw invalid("请输入有效的接收邮箱");
        }
        String tax = ((String)result.get("tax_id")).toUpperCase(Locale.ROOT);
        if (!tax.isEmpty() && !tax.matches("[0-9A-Z]{15,20}")) throw invalid("请检查纳税人识别号");
        result.put("tax_id",tax);
        return result;
    }

    private InvoiceDetails snapshot(String type, Map<String,Object> input) {
        if ("NONE".equals(type)) throw invalid("请选择发票类型");
        var validated = validateDetails(type,input);
        var details = new InvoiceDetails();
        details.setTitle((String)validated.get("title"));
        details.setEmail((String)validated.get("email"));
        details.setTaxId((String)validated.get("tax_id"));
        details.setAddress((String)validated.get("address"));
        details.setPhone((String)validated.get("phone"));
        details.setBankName((String)validated.get("bank_name"));
        details.setBankAccount((String)validated.get("bank_account"));
        return details;
    }

    /** The trusted settlement caller holds the recharge order lock in this transaction. */
    public void createForTopUp(UUID userId, UUID orderId, String type, Map<String,Object> info,
                               BigDecimal paidAmount, BigDecimal surcharge) {
        if ("NONE".equals(type) || invoices.findByOrderId(orderId).isPresent()) return;
        create(userId,orderId,"RECHARGE",type,info,paidAmount,surcharge);
    }

    public InvoiceApplication apply(UUID userId, UUID orderId, String type, Map<String,Object> details) {
        Order order=orders.findByIdForUpdate(orderId).orElseThrow(InvoiceService::missing);
        if (!userId.equals(order.getUserId())) throw missing();
        ensurePaid(order);
        if (order.getOrderType()!=OrderType.DIRECT && order.getOrderType()!=OrderType.CART)
            throw invalid("充值订单按付款前选择的发票类型办理");
        if (order.getPaymentMethod()==null || "wallet".equalsIgnoreCase(order.getPaymentMethod()))
            throw invalid("余额消费请按充值订单办理开票");
        if (invoices.findByOrderId(orderId).isPresent()) throw invalid("该订单已有申请，请查看开票记录");
        return create(userId,orderId,"PRODUCT",type,details,actual(order),BigDecimal.ZERO);
    }

    private InvoiceApplication create(UUID userId, UUID orderId, String source, String type, Map<String,Object> details,
                                      BigDecimal paidAmount, BigDecimal surcharge) {
        if (paidAmount==null || paidAmount.signum()<=0 || surcharge==null || surcharge.signum()<0
                || surcharge.compareTo(paidAmount)>0) throw invalid("无效的开票金额");
        var row = new InvoiceApplication();
        row.setUserId(userId);
        row.setOrderId(orderId);
        row.setSource(source);
        row.setInvoiceType(type);
        row.setDetails(snapshot(type,details));
        row.setPaidAmount(paidAmount);
        row.setSurcharge(surcharge);
        row.setRequestedAmount(paidAmount);
        invoices.save(row);
        event(row,userId,"APPLY",null);
        return row;
    }

    @Transactional(readOnly=true)
    public PageResult<InvoiceApplication> list(UUID owner, Status status, int page) {
        PageRequest request=page(page,PAGE_SIZE,NEWEST);
        var result=owner!=null ? invoices.findByUserId(owner,request) :
                status==null ? invoices.findAll(request) : invoices.findByStatus(status,request);
        return PageResult.of(result,result.getContent());
    }

    public record OrderOption(UUID id, BigDecimal amount, LocalDateTime paidAt) {}

    @Transactional(readOnly=true)
    public PageResult<OrderOption> eligible(UUID user,int page) {
        var result=invoices.eligible(user,page(page,PAGE_SIZE,Sort.unsorted()));
        return PageResult.of(result,result.stream().map(o -> new OrderOption(o.getId(),actual(o),o.getPaidAt())).toList());
    }

    private static BigDecimal actual(Order order) {
        return order.getActualAmount()==null ? order.getTotalAmount() : order.getActualAmount();
    }

    private static PageRequest page(int page,int size,Sort sort) {
        if (page<1) throw invalid("页码无效");
        return PageRequest.of(page-1,size,sort);
    }

    @Transactional(readOnly=true)
    public List<InvoiceProfile> profiles(UUID user) {
        return profiles.findByUserIdOrderByCreatedAtDesc(user);
    }

    public InvoiceProfile saveProfile(UUID user,UUID id,String type,Map<String,Object> details) {
        var profile=id==null ? new InvoiceProfile() : profiles.findByIdAndUserId(id,user).orElseThrow(InvoiceService::missing);
        profile.setUserId(user);
        profile.setInvoiceType(type);
        profile.setDetails(snapshot(type,details));
        return profiles.save(profile);
    }

    public void removeProfile(UUID user,UUID id) {
        profiles.delete(profiles.findByIdAndUserId(id,user).orElseThrow(InvoiceService::missing));
    }

    public InvoiceApplication correct(UUID id,UUID owner,Map<String,Object> details) {
        var row=locked(id);
        owned(row,owner);
        if (row.getStatus()!=Status.REJECTED && row.getStatus()!=Status.CANCELLED) throw invalid("当前状态不能重新申请");
        row.setDetails(snapshot(row.getInvoiceType(),details));
        row.setReason(null);
        row.setStatus(Status.PENDING);
        event(row,owner,"RESUBMIT",null);
        return row;
    }

    public void cancel(UUID id,UUID owner) {
        var row=locked(id);
        owned(row,owner);
        if (row.getStatus()!=Status.PENDING) throw invalid("仅待审核申请可以撤回");
        row.setStatus(Status.CANCELLED);
        event(row,owner,"CANCEL",null);
    }

    public InvoiceApplication review(UUID id,UUID admin,boolean approve,String reason) {
        var row=locked(id);
        if (row.getStatus()!=Status.PENDING && !(row.getStatus()==Status.PROCESSING && !approve))
            throw invalid("申请状态已变更，请刷新");
        if (!approve && (reason==null || reason.isBlank() || reason.length()>500)) throw invalid("请填写驳回原因（最多 500 字）");
        row.setReason(approve ? null : reason.strip());
        row.setStatus(approve ? Status.PROCESSING : Status.REJECTED);
        event(row,admin,approve ? "APPROVE" : "REJECT",row.getReason());
        return row;
    }

    public InvoiceApplication issue(UUID id,UUID admin,String number,BigDecimal amount,MultipartFile file) {
        var row=locked(id);
        if (row.getStatus()!=Status.PROCESSING) throw invalid("请先审核待开票申请");
        ensurePaid(orders.findByIdForUpdate(row.getOrderId()).orElseThrow(InvoiceService::missing));
        if (number==null || !number.matches("[A-Za-z0-9-]{1,64}")) throw invalid("请填写有效的发票号码");
        if (amount==null || amount.signum()<=0 || amount.compareTo(row.getRequestedAmount())>0
                || amount.stripTrailingZeros().scale()>2) throw invalid("实开金额必须大于零且不超过申请金额，最多保留两位小数");
        if (invoices.existsByInvoiceNumber(number)) throw invalid("发票号码已登记");
        byte[] content=readPdf(file);
        row.setInvoiceNumber(number);
        row.setIssuedAmount(amount);
        row.setIssuedAt(LocalDateTime.now());
        row.setStatus(Status.ISSUED);
        files.save(new InvoiceFile(id,content));
        event(row,admin,"ISSUE",null);
        String center = siteUrl.replaceAll("/+$","") + "/my/invoices";
        notifications.enqueue("invoice-issued:"+id,row.getDetails().getEmail(),"电子发票已开具",
                "订单 " + row.getOrderId() + " 的发票已开具，发票号码 " + number + "，实开金额 ¥" + amount.toPlainString()
                        + "。请登录商城，在发票管理中下载电子发票：" + center);
        return row;
    }

    private static byte[] readPdf(MultipartFile file) {
        if (file==null || file.isEmpty() || file.getSize()>MAX_PDF_BYTES) throw invalid("请选择 5 MB 以内的 PDF 文件");
        try {
            byte[] bytes=file.getBytes();
            String header=new String(bytes,0,Math.min(bytes.length,8),StandardCharsets.US_ASCII);
            int tail=Math.min(bytes.length,1024);
            String trailer=new String(bytes,bytes.length-tail,tail,StandardCharsets.US_ASCII);
            if (!header.matches("%PDF-[12]\\.[0-9]") || !trailer.contains("%%EOF")) throw invalid("电子发票必须是 PDF 文件");
            return bytes;
        } catch (IOException e) { throw invalid("读取电子发票失败"); }
    }

    @Transactional(readOnly=true)
    public byte[] file(UUID id,UUID owner) {
        var row=invoices.findById(id).orElseThrow(InvoiceService::missing);
        if (owner!=null) owned(row,owner);
        if (row.getStatus()!=Status.ISSUED) throw missing();
        return files.findById(id).orElseThrow(InvoiceService::missing).getContent();
    }

    @Transactional(readOnly=true)
    public void export(Status filter,Writer writer) throws IOException {
        writer.write("\uFEFF申请编号,订单编号,用户编号,业务来源,发票类型,状态,抬头,税号,接收邮箱,实付金额,开票加价,申请金额,实开金额,发票号码,驳回原因,申请时间,开票时间\r\n");
        Page<InvoiceApplication> rows;
        int page=1;
        do {
            var request=page(page++,250,NEWEST);
            rows=filter==null ? invoices.findAll(request) : invoices.findByStatus(filter,request);
            for (var row:rows) {
                Object[] fields={row.getId(),row.getOrderId(),row.getUserId(),row.getSource(),row.getInvoiceType(),row.getStatus(),
                        row.getDetails().getTitle(),row.getDetails().getTaxId(),row.getDetails().getEmail(),row.getPaidAmount(),
                        row.getSurcharge(),row.getRequestedAmount(),row.getIssuedAmount(),row.getInvoiceNumber(),row.getReason(),row.getCreatedAt(),row.getIssuedAt()};
                var line=new StringJoiner(",");
                for (Object field:fields) {
                    String value=Objects.toString(field,"");
                    if (!value.isEmpty() && "=+-@\t\r\n".indexOf(value.charAt(0))>=0) value="'"+value;
                    line.add("\"" + value.replace("\"","\"\"") + "\"");
                }
                writer.write(line+"\r\n");
            }
        } while (rows.hasNext());
    }

    private void event(InvoiceApplication row, UUID actor,String action,String reason) {
        events.save(new InvoiceEvent(row.getId(),actor,action,reason));
    }

    private InvoiceApplication locked(UUID id) { return invoices.locked(id).orElseThrow(InvoiceService::missing); }
    private static void owned(InvoiceApplication row,UUID owner) {
        if (!row.getUserId().equals(owner)) throw missing();
    }
    private static void ensurePaid(Order order) {
        if (order.getPaidAt()==null || (order.getStatus()!=OrderStatus.PAID && order.getStatus()!=OrderStatus.DELIVERED))
            throw invalid("请使用已完成付款的订单申请开票");
    }
    private static BusinessException invalid(String message) {return new BusinessException(ErrorCode.BAD_REQUEST,message);}
    private static BusinessException missing() {return new BusinessException(ErrorCode.NOT_FOUND,"记录不存在",HttpStatus.NOT_FOUND);}
}
