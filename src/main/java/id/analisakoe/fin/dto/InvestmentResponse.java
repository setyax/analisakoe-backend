package id.analisakoe.fin.dto;

import id.analisakoe.fin.entity.Investment;

import java.math.BigDecimal;
import java.time.LocalDate;

public record InvestmentResponse(
    Long id,
    String code,
    String name,
    LocalDate acquisitionDate,
    BigDecimal bookValue,
    BigDecimal lastFairValue,
    String status
) {
    public static InvestmentResponse from(Investment e) {
        return new InvestmentResponse(
            e.getId(), e.getCode(), e.getName(), e.getAcquisitionDate(),
            e.getBookValue(), e.getLastFairValue(), e.getStatus());
    }
}
