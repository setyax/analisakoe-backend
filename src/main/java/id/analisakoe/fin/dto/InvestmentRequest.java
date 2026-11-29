package id.analisakoe.fin.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

public record InvestmentRequest(
    @NotBlank(message = "Kode wajib")
    @Size(max = 50, message = "Kode maksimal 50 karakter")
    @Pattern(regexp = "^[A-Za-z0-9_-]+$", message = "Kode hanya boleh huruf, angka, - dan _")
    String code,

    @NotBlank(message = "Nama wajib")
    @Size(max = 200, message = "Nama maksimal 200 karakter")
    String name,

    @NotNull(message = "Tanggal akuisisi wajib")
    LocalDate acquisitionDate,

    @NotNull(message = "Nilai tercatat wajib")
    @DecimalMin(value = "0", message = "Nilai tercatat tidak boleh negatif")
    BigDecimal bookValue,

    @NotNull(message = "Nilai wajar terakhir wajib")
    @DecimalMin(value = "0", message = "Nilai wajar tidak boleh negatif")
    BigDecimal lastFairValue,

    @NotBlank(message = "Status wajib")
    @Pattern(regexp = "ACTIVE|SOLD|IMPAIRED", message = "Status tidak valid")
    String status
) {}
