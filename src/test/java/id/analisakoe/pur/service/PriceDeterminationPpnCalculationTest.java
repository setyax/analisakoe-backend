package id.analisakoe.pur.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Regresi PPN untuk {@link PriceDeterminationService#calculate}.
 *
 * Semua angka dinyatakan dalam rupiah dan dibandingkan dengan {@code compareTo}
 * supaya tidak sensitif terhadap skala BigDecimal.
 */
class PriceDeterminationPpnCalculationTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DisplayName("calculate() menghasilkan DPP, PPN, dan total sesuai aturan server")
    void calculatePpn(Case c) {
        var service = new PriceDeterminationService(null);
        var determination = new PriceDeterminationService.Determination(
                true,
                c.price(),
                c.price(),
                BigDecimal.ONE,
                "INFO_RECORD",
                "PB00",
                "IDR",
                BigDecimal.ONE,
                c.taxRate(),
                List.of());

        var result = service.calculate(determination, c.qty(), c.taxType());

        assertRp(c.dpp(), result.dpp(), "dpp");
        assertRp(c.tax(), result.taxAmount(), "taxAmount");
        assertRp(c.total(), result.lineTotal(), "lineTotal");
    }

    private static Stream<Case> cases() {
        return Stream.of(
                // taxRate dari condition TAX menang atas taxType lama.
                new Case("taxRate11_noTax_addsPpn", bd("1000"), bd("1"), bd("11"), "NO_TAX",
                        "1000.00", "110.00", "1110.00"),
                new Case("taxRate11_exclude_conditionWins", bd("1000"), bd("1"), bd("11"), "EXCLUDE",
                        "1000.00", "110.00", "1110.00"),
                new Case("taxRate11_include_conditionWinsAndStillAdds", bd("1000"), bd("1"), bd("11"), "INCLUDE",
                        "1000.00", "110.00", "1110.00"),
                new Case("taxRate11_qty2_scalesDppAndTax", bd("1000"), bd("2"), bd("11"), "NO_TAX",
                        "2000.00", "220.00", "2220.00"),
                new Case("taxRate11_decimalPrice_roundsHalfUp", bd("1234.56"), bd("3"), bd("11"), "NO_TAX",
                        "3703.68", "407.40", "4111.08"),
                new Case("taxRate11_halfCentDpp_roundsHalfUp", bd("10.005"), bd("1"), bd("11"), "NO_TAX",
                        "10.01", "1.10", "11.11"),
                new Case("taxRateZero_exclude_suppressesLegacy", bd("1000"), bd("1"), bd("0"), "EXCLUDE",
                        "1000.00", "0.00", "1000.00"),
                new Case("taxRate11_5_appliesDecimalRate", bd("1000"), bd("1"), bd("11.5"), "NO_TAX",
                        "1000.00", "115.00", "1115.00"),
                new Case("taxRate12_include_stillAdditive", bd("1000"), bd("1"), bd("12"), "INCLUDE",
                        "1000.00", "120.00", "1120.00"),

                // Fallback legacy bila tidak ada condition TAX.
                new Case("legacyNoTax_zeroTax", bd("1000"), bd("1"), null, "NO_TAX",
                        "1000.00", "0.00", "1000.00"),
                new Case("legacyExclude_uses0_11", bd("1000"), bd("1"), null, "EXCLUDE",
                        "1000.00", "110.00", "1110.00"),
                new Case("legacyInclude_uses11Over111", bd("1000"), bd("1"), null, "INCLUDE",
                        "1000.00", "99.10", "1000.00"),
                new Case("legacyInclude_exact1110_noDoubleCount", bd("1110"), bd("1"), null, "INCLUDE",
                        "1110.00", "110.00", "1110.00"),
                new Case("legacyExclude_roundsHalfUp", bd("333.33"), bd("1"), null, "EXCLUDE",
                        "333.33", "36.67", "370.00"),
                new Case("legacyInclude_roundsHalfUp", bd("100.01"), bd("1"), null, "INCLUDE",
                        "100.01", "9.91", "100.01"),

                // Price 4 desimal: DPP dibulatkan dulu, baru PPN.
                new Case("conditionRate_fourDecimalPrice_roundsDppThenTax", bd("100.1234"), bd("10"), bd("11"), "NO_TAX",
                        "1001.23", "110.14", "1111.37"),
                new Case("nullQty_yieldsZero", bd("1000"), null, bd("11"), "NO_TAX",
                        "0.00", "0.00", "0.00"));
    }

    private static BigDecimal bd(String value) {
        return new BigDecimal(value);
    }

    private static void assertRp(String expected, BigDecimal actual, String field) {
        BigDecimal exp = bd(expected);
        assertEquals(0, exp.compareTo(actual),
                () -> field + ": expected Rp" + exp.toPlainString()
                        + " but was Rp" + actual.toPlainString());
    }

    private record Case(String name, BigDecimal price, BigDecimal qty, BigDecimal taxRate,
                        String taxType, String dpp, String tax, String total) {}
}
