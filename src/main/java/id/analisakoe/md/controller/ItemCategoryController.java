package id.analisakoe.md.controller;

import id.analisakoe.common.PageResponse;
import id.analisakoe.md.dto.ItemCategoryRequest;
import id.analisakoe.md.dto.ItemCategoryResponse;
import id.analisakoe.md.service.ItemCategoryService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/md/item-categories")
public class ItemCategoryController {

    private final ItemCategoryService service;

    public ItemCategoryController(ItemCategoryService service) { this.service = service; }

    @GetMapping
    @PreAuthorize("hasAuthority('md.item.read') or hasRole('ADMIN')")
    public PageResponse<ItemCategoryResponse> list(
        @RequestParam(required = false) String search,
        @PageableDefault(size = 20, sort = "code", direction = Sort.Direction.ASC) Pageable pageable
    ) {
        return service.list(search, pageable);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('md.item.read') or hasRole('ADMIN')")
    public ItemCategoryResponse get(@PathVariable Long id) {
        return service.get(id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('md.item.write') or hasRole('ADMIN')")
    public ResponseEntity<ItemCategoryResponse> create(@RequestBody @Valid ItemCategoryRequest req) {
        return ResponseEntity.status(201).body(service.create(req));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('md.item.write') or hasRole('ADMIN')")
    public ItemCategoryResponse update(@PathVariable Long id, @RequestBody @Valid ItemCategoryRequest req) {
        return service.update(id, req);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('md.item.write') or hasRole('ADMIN')")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }
}
