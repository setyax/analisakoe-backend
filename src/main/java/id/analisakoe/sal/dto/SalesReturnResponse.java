package id.analisakoe.sal.dto;

import id.analisakoe.sal.entity.SalesReturnDtl;
import id.analisakoe.sal.entity.SalesReturnHdr;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record SalesReturnResponse(
    Long id,
    String docNo,
    LocalDate docDate,
    Long customerId,
    String customerName,
    Long salesInvoiceId,
    Long warehouseId,
    BigDecimal totalAmount,
    BigDecimal taxAmount,
    String taxType,
    String status,
    String remarks,
    List<Line> lines
) {
    public record Line(
        Long itemId,
        Long uomId,
        BigDecimal qty,
        BigDecimal price,
        BigDecimal total
    ) {}

    public static SalesReturnResponse from(SalesReturnHdr e, String customerName) {
        List<Line> lines = e.getDetails().stream()
            .map(SalesReturnResponse::from)
            .toList();
        return new SalesReturnResponse(
            e.getId(), e.getDocNo(), e.getDocDate(), e.getCustomerId(), customerName,
            e.getSalesInvoiceId(), e.getWarehouseId(), e.getTotalAmount(), e.getTaxAmount(),
            e.getTaxType() == null ? "EXCLUDE" : e.getTaxType(),
            e.getStatus(), e.getRemarks(), lines);
    }

    private static Line from(SalesReturnDtl d) {
        return new Line(d.getItemId(), d.getUomId(), d.getQty(), d.getPrice(), d.getTotal());
    }
}
