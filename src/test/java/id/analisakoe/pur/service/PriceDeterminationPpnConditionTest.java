package id.analisakoe.pur.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Regresi agregasi condition TAX di {@link PriceDeterminationService#determine}.
 *
 * EntityManager di-mock sehingga tidak dibutuhkan DB/Spring context.
 */
@ExtendWith(MockitoExtension.class)
class PriceDeterminationPpnConditionTest {

    private static final LocalDate DATE = LocalDate.of(2026, 11, 29);

    @Mock
    private EntityManager em;

    @Test
    @DisplayName("Satu condition TAX 11% menetapkan taxRate dan menghitung PPN 110")
    void determine_singleTaxCondition_setsRate11AndCalculates() {
        stubQueries(List.<Object[]>of(
                taxRow("INFO_RECORD", "PPN", "11", 90)));

        var det = service().determine(1L, 11L, 7L, 8L, 9L, DATE, BigDecimal.ONE, null);

        assertRate("11", det.taxRate());
        assertConditionAmount("PPN", "110.0000", det);
        var result = service().calculate(det, BigDecimal.ONE, "INCLUDE");
        assertRp("1000.00", result.dpp(), "dpp");
        assertRp("110.00", result.taxAmount(), "taxAmount");
        assertRp("1110.00", result.lineTotal(), "lineTotal");
    }

    @Test
    @DisplayName("Dua condition TAX 11% + 1% diagregasi menjadi 12%")
    void determine_twoTaxConditions_aggregateTo12() {
        stubQueries(List.of(
                taxRow("INFO_RECORD", "PPN", "11", 90),
                taxRow("INFO_RECORD", "PPNM", "1", 91)));

        var det = service().determine(1L, 11L, 7L, 8L, 9L, DATE, BigDecimal.ONE, null);
        var svc = service();

        assertRate("12", det.taxRate());
        assertConditionAmount("PPN", "110.0000", det);
        assertConditionAmount("PPNM", "10.0000", det);
        var result = svc.calculate(det, BigDecimal.ONE, "EXCLUDE");
        assertRp("1000.00", result.dpp(), "dpp");
        assertRp("120.00", result.taxAmount(), "taxAmount");
        assertRp("1120.00", result.lineTotal(), "lineTotal");
    }

    @Test
    @DisplayName("Condition TAX dengan rate null menekan fallback legacy EXCLUDE")
    void determine_taxConditionWithNullRate_suppressesLegacyExclude() {
        stubQueries(List.<Object[]>of(
                taxRow("INFO_RECORD", "PPN", null, 90)));

        var det = service().determine(1L, 11L, 7L, 8L, 9L, DATE, BigDecimal.ONE, null);

        assertRate("0", det.taxRate());
        assertConditionAmount("PPN", "0.0000", det);
        var result = service().calculate(det, BigDecimal.ONE, "EXCLUDE");
        assertRp("0.00", result.taxAmount(), "taxAmount");
        assertRp("1000.00", result.lineTotal(), "lineTotal");
    }

    private PriceDeterminationService service() {
        return new PriceDeterminationService(em);
    }

    private void stubQueries(List<Object[]> taxRows) {
        when(em.createNativeQuery(anyString())).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            Query query = mock(Query.class, Answers.RETURNS_SELF);
            if (sql.contains("condition_class = 'PRICE'")) {
                doReturn(List.<Object[]>of(baseRow())).when(query).getResultList();
            } else if (sql.contains("condition_class IN ('DISCOUNT', 'SURCHARGE', 'TAX')")) {
                doReturn(taxRows).when(query).getResultList();
            } else {
                doReturn(List.of()).when(query).getResultList();
            }
            return query;
        });
    }

    private Object[] baseRow() {
        return new Object[]{"INFO_RECORD", new BigDecimal("1000"), BigDecimal.ONE,
                "PB00", "IDR", BigDecimal.ONE};
    }

    private Object[] taxRow(String source, String type, String rate, int sequence) {
        return new Object[]{source, "TAX", type, rate == null ? null : new BigDecimal(rate),
                BigDecimal.ZERO, BigDecimal.ONE, sequence, BigDecimal.ONE};
    }

    private void assertConditionAmount(String type, String expected,
                                       PriceDeterminationService.Determination det) {
        var condition = det.conditions().stream()
                .filter(c -> "TAX".equals(c.conditionClass()) && type.equals(c.conditionType()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Condition TAX " + type + " tidak ditemukan"));
        assertRp(expected, condition.amount(), "amount condition " + type);
    }

    private static void assertRate(String expected, BigDecimal actual) {
        assertNotNull(actual, "taxRate tidak boleh null saat ada condition TAX");
        assertRp(expected, actual, "taxRate");
    }

    private static void assertRp(String expected, BigDecimal actual, String field) {
        BigDecimal exp = new BigDecimal(expected);
        assertEquals(0, exp.compareTo(actual),
                () -> field + ": expected Rp" + exp.toPlainString()
                        + " but was Rp" + actual.toPlainString());
    }
}
