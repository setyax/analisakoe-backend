package id.analisakoe.sal.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Payload create/update Sales Return. Seluruh referensi diverifikasi di service. */
public record SalesReturnRequest(
    @NotNull(message = "Tanggal retur wajib")
    LocalDate docDate,

    @NotNull(message = "Customer wajib")
    @Positive(message = "Customer tidak valid")
    Long customerId,

    @Positive(message = "Invoice tidak valid")
    Long salesInvoiceId,

    @NotNull(message = "Gudang penerima wajib")
    @Positive(message = "Gudang tidak valid")
    Long warehouseId,

    @Size(max = 2000, message = "Remarks maksimal 2000 karakter")
    String remarks,

    /** EXCLUDE (harga belum termasuk pajak) | INCLUDE (harga sudah termasuk pajak) | NONE (tanpa pajak). */
    String taxType,

    @NotEmpty(message = "Minimal 1 item retur")
    @Valid
    List<Line> lines
) {
    /** Kompatibilitas pemanggil lama tanpa taxType. */
    public SalesReturnRequest(LocalDate docDate, Long customerId, Long salesInvoiceId,
                              Long warehouseId, String remarks, List<Line> lines) {
        this(docDate, customerId, salesInvoiceId, warehouseId, remarks, "EXCLUDE", lines);
    }
    public record Line(
        @NotNull(message = "Item wajib")
        @Positive(message = "Item tidak valid")
        Long itemId,

        @NotNull(message = "UoM wajib")
        @Positive(message = "UoM tidak valid")
        Long uomId,

        @NotNull(message = "Qty wajib")
        @DecimalMin(value = "0.0001", message = "Qty harus lebih dari nol")
        BigDecimal qty,

        @NotNull(message = "Harga wajib")
        @DecimalMin(value = "0", message = "Harga tidak boleh negatif")
        BigDecimal price
    ) {}
}
