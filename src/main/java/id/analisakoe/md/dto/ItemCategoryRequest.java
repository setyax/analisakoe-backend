package id.analisakoe.md.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record ItemCategoryRequest(
    @NotBlank(message = "Kode wajib")
    @Size(max = 30, message = "Kode maksimal 30 karakter")
    @Pattern(regexp = "^[A-Za-z0-9_-]+$", message = "Kode hanya boleh huruf, angka, - dan _")
    String code,

    @NotBlank(message = "Nama wajib")
    @Size(max = 200, message = "Nama maksimal 200 karakter")
    String name,

    @Positive(message = "Parent tidak valid")
    Long parentId
) {}
