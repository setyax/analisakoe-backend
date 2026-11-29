package id.analisakoe.fin.controller;

import id.analisakoe.common.PageResponse;
import id.analisakoe.fin.dto.InvestmentRequest;
import id.analisakoe.fin.dto.InvestmentResponse;
import id.analisakoe.fin.service.InvestmentService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/fin/investments")
public class InvestmentController {

    private final InvestmentService service;

    public InvestmentController(InvestmentService service) { this.service = service; }

    @GetMapping
    @PreAuthorize("hasAuthority('fin.investment.read') or hasRole('ADMIN')")
    public PageResponse<InvestmentResponse> list(
        @RequestParam(required = false) String search,
        @PageableDefault(size = 20, sort = "code", direction = Sort.Direction.ASC) Pageable pageable
    ) {
        return service.list(search, pageable);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('fin.investment.read') or hasRole('ADMIN')")
    public InvestmentResponse get(@PathVariable Long id) {
        return service.get(id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('fin.investment.write') or hasRole('ADMIN')")
    public ResponseEntity<InvestmentResponse> create(@RequestBody @Valid InvestmentRequest req) {
        return ResponseEntity.status(201).body(service.create(req));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('fin.investment.write') or hasRole('ADMIN')")
    public InvestmentResponse update(@PathVariable Long id, @RequestBody @Valid InvestmentRequest req) {
        return service.update(id, req);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('fin.investment.write') or hasRole('ADMIN')")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }
}
