package id.analisakoe.md.dto;

import id.analisakoe.md.entity.ItemCategory;

public record ItemCategoryResponse(
    Long id,
    String code,
    String name,
    Long parentId,
    String parentName
) {
    public static ItemCategoryResponse from(ItemCategory e) {
        return from(e, null);
    }

    public static ItemCategoryResponse from(ItemCategory e, String parentName) {
        return new ItemCategoryResponse(e.getId(), e.getCode(), e.getName(), e.getParentId(), parentName);
    }
}
