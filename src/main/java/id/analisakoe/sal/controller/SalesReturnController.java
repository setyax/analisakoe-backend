package id.analisakoe.sal.controller;

import id.analisakoe.common.PageResponse;
import id.analisakoe.sal.dto.SalesReturnRequest;
import id.analisakoe.sal.dto.SalesReturnResponse;
import id.analisakoe.sal.service.SalesReturnService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/sal/returns")
public class SalesReturnController {

    private final SalesReturnService service;

    public SalesReturnController(SalesReturnService service) { this.service = service; }

    @GetMapping
    @PreAuthorize("hasAuthority('sal.return.read') or hasRole('ADMIN')")
    public PageResponse<SalesReturnResponse> list(
        @RequestParam(required = false) String search,
        @PageableDefault(size = 20, sort = "docDate", direction = Sort.Direction.DESC) Pageable pageable
    ) {
        return service.list(search, pageable);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('sal.return.read') or hasRole('ADMIN')")
    public SalesReturnResponse get(@PathVariable Long id) {
        return service.get(id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('sal.return.write') or hasRole('ADMIN')")
    public ResponseEntity<SalesReturnResponse> create(@RequestBody @Valid SalesReturnRequest req) {
        return ResponseEntity.status(201).body(service.create(req));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('sal.return.write') or hasRole('ADMIN')")
    public SalesReturnResponse update(@PathVariable Long id, @RequestBody @Valid SalesReturnRequest req) {
        return service.update(id, req);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('sal.return.write') or hasRole('ADMIN')")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }
}
