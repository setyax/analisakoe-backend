# Rencana Implementasi TenantContext + CompanyContext
AnalisaKoe ERP — Spring Boot 3.3.5 / Java 17 / PostgreSQL

## 1. Tujuan

Menggantikan seluruh hardcoded `tenantId = 1L` dan `companyId = 11L` dengan konteks request yang berasal dari:
- **UI (Thymeleaf):** `SessionUser` di `HttpSession` (`tenantId`, `activeCompanyId`)
- **REST (JWT):** claim `tenant` + claim `company` (hasil lookup `core.user_company` / `default_company_id`)

Hasil akhir:
1. Ganti cabang di header benar-benar mengisolasi data dan posting.
2. Semua dokumen, jurnal, stok, dan laporan otomatis memakai tenant/company aktif.
3. Ada pertahanan berlapis: context → repository/native query → service → database (RLS).
4. Bisa diaudit: `created_by`, `changed_by`, tenant/company tercatat saat mutasi.

---

## 2. Kondisi saat ini (baseline)

| Aspek | Implementasi saat ini | Masalah |
|---|---|---|
| Tenant | `UiLoginController.java:59,86` mengambil `resp.user().tenantId()` → `SessionUser.tenantId` | JWT sudah punya claim `tenant` (`JwtService.java:40`) tapi belum dipakai sebagai context |
| Company/cabang | `core.company`, relasi `core.user_company`, `default_company_id` di `core.app_user` | Banyak service memakai literal `11L` (hasil perubahan sementara) |
| Switch cabang | `BranchController.java:14-40` mengubah `activeCompanyId` di session | Tidak berpengaruh ke service yang hardcode; redirect memakai `Referer` |
| Session guard | `SessionInterceptor` + `WebConfig.addPathPatterns("/ui/**")` hanya cek session | Tidak ada autorisasi per aksi |
| Query | Campuran JPA + native query dengan `:tenantId`, `:compId` | Banyak yang masih `findByTenantId(1L)` tanpa company |
| Penomoran | `NumberRangeService.java:23-24` hardcode tenant `1`, unik per `(tenant, doc_type, period)` | Nomor dokumen belum per company/tahun |
| Periode | `FiscalPeriodGuardService.assertOpen(tenantId, companyId, ...)` | Tidak semua transaksi memanggil guard |
| DB | Koneksi sebagai `postgres` superuser | RLS akan bypass jika belum dibuat role aplikasi |
| Flyway | `spring.flyway.enabled: false` | Migrasi baru belum bisa jalan otomatis |

---

## 3. Arsitektur target

```
Request
  │
  ├─ UI  : HttpSession → SessionUser(tenantId, activeCompanyId, id)
  └─ REST: JWT claims tenant + company (+ lookup DB bila perlu)
             │
             ▼
      ContextFilter (populate ThreadLocal, selalu clear di finally)
             │
             ▼
      ContextHolder  ← dipakai service / controller / audit
             │
             ├─ JPA     : Hibernate @Filter (tenant, company)
             ├─ Native  : ScopedQueryHelper → wajib :tenantId / :companyId
             ├─ Service : context.tenantId() / context.companyId()
             └─ DB      : RLS SET LOCAL app.tenant_id / app.company_id
```

### Prinsip
- **Satu sumber kebenaran:** `ContextHolder`, bukan parameter yang dilempar-lempar.
- **Default deny:** mode strict → jika context tidak ada, request ditolak (`400/403`), bukan jatuh ke `1L`/`11L`.
- **Transisi bertahap:** mode `warn` sebelum `strict`, dengan log perbedaan antara context dan literal lama.

---

## 4. Komponen yang dibuat

### 4.1 `RequestContext` + `ContextHolder`

Lokasi: `src/main/java/id/analisakoe/context/`

```java
public record RequestContext(
    Long tenantId,
    Long companyId,
    Long userId,
    String source   // "UI" | "JWT" | "SYSTEM"
) {}

public final class ContextHolder {
    private static final ThreadLocal<RequestContext> CTX = new ThreadLocal<>();

    public static void set(RequestContext c) { CTX.set(c); }
    public static RequestContext get() { return CTX.get(); }
    public static void clear() { CTX.remove(); }

    public static Long tenantId() {
        RequestContext c = CTX.get();
        if (c == null || c.tenantId() == null) throw new IllegalStateException("Tenant context kosong");
        return c.tenantId();
    }

    public static Long companyId() {
        RequestContext c = CTX.get();
        if (c == null || c.companyId() == null) throw new IllegalStateException("Company context kosong");
        return c.companyId();
    }
}
```

Tambahkan `ContextService` (bean) untuk memudahkan injection:

```java
@Service
public class ContextService {
    public Long tenantId()  { return ContextHolder.tenantId(); }
    public Long companyId() { return ContextHolder.companyId(); }
    public Long userId()    { return ContextHolder.get().userId(); }
}
```

### 4.2 `ContextFilter`

Lokasi: `src/main/java/id/analisakoe/context/ContextFilter.java`

```java
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20) // setelah JwtAuthFilter, sebelum MVC
public class ContextFilter extends OncePerRequestFilter {

    @Value("${app.context.strict:false}") boolean strict;

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String path = req.getRequestURI().substring(req.getContextPath().length());
        try {
            RequestContext ctx = null;

            // 1) UI: session
            if (path.startsWith("/ui/")) {
                HttpSession s = req.getSession(false);
                SessionUser u = s == null ? null : (SessionUser) s.getAttribute(SessionInterceptor.SESSION_USER);
                if (u != null) ctx = new RequestContext(
                    u.getTenantId(), u.getActiveCompanyId(), u.getId(), "UI");
            }
            // 2) REST: JWT (diproses JwtAuthFilter → SecurityContext)
            else if (SecurityContextHolder.getContext().getAuthentication() != null) {
                Claims claims = ...; // dari JwtService, simpan di request attribute di JwtAuthFilter
                ctx = new RequestContext(
                    ((Number) claims.get("tenant")).longValue(),
                    claims.get("company") != null ? ((Number) claims.get("company")).longValue() : null,
                    ((Number) claims.get("uid")).longValue(), "JWT");
            }

            ContextHolder.set(ctx);
            MDC.put("tenantId",  ctx != null ? String.valueOf(ctx.tenantId()) : "-");
            MDC.put("companyId", ctx != null ? String.valueOf(ctx.companyId()) : "-");

            if (strict && ctx == null && !isPublic(path)) {
                res.sendError(HttpServletResponse.SC_BAD_REQUEST, "Tenant/company context tidak ditemukan");
                return;
            }
            chain.doFilter(req, res);
        } finally {
            ContextHolder.clear();
            MDC.remove("tenantId");
            MDC.remove("companyId");
        }
    }
}
```

**Catatan penting:** `JwtAuthFilter` perlu menyimpan `Claims` ke `request.setAttribute("jwt.claims", claims)` agar `ContextFilter` tidak parse ulang token.

### 4.3 `ScopedQueryHelper` untuk native query

Karena `@Filter` Hibernate **tidak berlaku untuk native query**, semua native query wajib distandardisasi:

```java
public final class ScopedQueryHelper {
    public static void apply(Query<?> q) {
        q.setParameter("tenantId", ContextHolder.tenantId());
        q.setParameter("companyId", ContextHolder.companyId());
    }
}
```

Pemakaian:

```java
String sql = """
    SELECT id, doc_no FROM pur.purchase_order_hdr
    WHERE tenant_id = :tenantId AND company_id = :companyId AND status = 'OPEN'
    """;
var q = em.createNativeQuery(sql).setParameter("status", "OPEN");
ScopedQueryHelper.apply(q); // akan throw di mode strict jika lupa
```

Tambahkan ArchUnit/test statis: **dilarang** native query mengandung `tenant_id = 1` / `company_id = 11`.

### 4.4 `RunAs` untuk job/async

Scheduled job/async tidak punya request context. Sediakan wrapper:

```java
public static void runAs(Long tenantId, Long companyId, Long userId, Runnable task) {
    RequestContext prev = ContextHolder.get();
    try {
        ContextHolder.set(new RequestContext(tenantId, companyId, userId, "SYSTEM"));
        task.run();
    } finally {
        ContextHolder.set(prev);
    }
}
```

---

## 5. Perubahan pada JWT & switch company

### 5.1 `JwtService`
Tambahkan claim company:

```java
.claim("tenant", principal.getUser().getTenantId())
.claim("company", principal.getUser().getDefaultCompanyId()) // tambahkan field di AppUser jika belum ada
```

### 5.2 `JwtAuthFilter`
- Perbaiki bug: gunakan authority dari `UserDetails` (DB), bukan dari claim `auth` yang stale.
- Simpan `claims` ke request attribute untuk `ContextFilter`.
- Cek `user.isEnabled()` dan `isAccountNonLocked()`.

### 5.3 REST switch company
Endpoint baru:

```
POST /auth/switch-company  { "companyId": 9 }
```

Validasi:
- `companyId` harus ada di `core.user_company` untuk user & tenant tersebut.
- Status company `ACTIVE`.
- Response: access token baru dengan claim `company` terbaru.

### 5.4 UI switch company
`BranchController` tetap, tapi:
- Pindahkan validasi ke `CompanyAccessService.isAllowed(userId, tenantId, companyId)`.
- Ganti redirect `Referer` → allowlist path internal.
- Setelah switch, `ContextFilter` akan otomatis memakai company baru pada request berikutnya.

---

## 6. Perubahan service & controller (bertahap)

### 6.1 Pola lama → baru

**Lama**
```java
final Long tenantId = (user != null && user.getTenantId() != null) ? user.getTenantId() : 1L;
final Long compId = (user != null && user.getActiveCompanyId() != null)
                  ? user.getActiveCompanyId() : 11L;
hdr.setTenantId(1L);
hdr.setCompanyId(11L);
```

**Baru**
```java
hdr.setTenantId(context.tenantId());
hdr.setCompanyId(context.companyId());
```

Controller UI cukup memanggil `context.tenantId()` / `context.companyId()`; tidak perlu lagi mengambil `SessionUser` kecuali untuk ditampilkan di view.

### 6.2 Urutan konversi modul (minimal risiko)

1. **Master data** (`md.*`): item, customer, supplier, UOM, warehouse, price list, exchange rate.
2. **Purchasing** (`pur.*`): PR → PO → GRN → PI → retur → 3-way match.
3. **Sales** (`sal.*`): quotation → SO → DO/GI → SI → retur → payment.
4. **Inventory** (`inv.*`, `StockValuationService`): stock in/out, transfer, adjustment, opname.
5. **Finance** (`fin.*`): COA, journal, AR/AP, cash bank, laporan.
6. **HR / tax / notification**: payroll, cash advance, Coretax, notifikasi ber-tenant.

Setiap modul: konversi → test → deploy → baru lanjut modul berikutnya.

### 6.3 Penomoran & periode (kerjakan bersama modul terkait)

- `NumberRangeService.generate(docType)` → pakai `(tenantId, companyId, year)` dari context.
- Ubah unik `core.number_range` menjadi `(tenant_id, company_id, doc_type, period)` via Flyway.
- `FiscalPeriodGuardService.assertOpen(date, docType, refId)` → tenant/company dari context; panggil di **semua** service posting (SI, payment, retur, adjustment, opname, cash bank).

---

## 7. Pertahanan database (RLS)

Lakukan setelah aplikasi stabil di mode strict.

### 7.1 Role aplikasi (wajib, karena `postgres` superuser bypass RLS)

```sql
CREATE ROLE analisakoe_app LOGIN PASSWORD '...';
GRANT CONNECT ON DATABASE analisakoe TO analisakoe_app;
GRANT USAGE ON SCHEMA core, md, pur, sal, inv, fin, hr TO analisakoe_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA core, md, pur, sal, inv, fin, hr TO analisakoe_app;
```

### 7.2 Policy (contoh `md.customer`)

```sql
ALTER TABLE md.customer ENABLE ROW LEVEL SECURITY;
ALTER TABLE md.customer FORCE ROW LEVEL SECURITY;

CREATE POLICY customer_tenant_company ON md.customer
  USING (
    tenant_id  = current_setting('app.tenant_id', true)::bigint
    AND company_id = current_setting('app.company_id', true)::bigint
  )
  WITH CHECK (
    tenant_id  = current_setting('app.tenant_id', true)::bigint
    AND company_id = current_setting('app.company_id', true)::bigint
  );
```

Terapkan ke semua tabel yang punya `tenant_id`/`company_id` (generate SQL dari katalog).

### 7.3 Set setting per transaksi

Gunakan `TransactionSynchronizationManager.registerSynchronization()` di `ContextFilter` (atau Hibernate `StatementInspector`):

```sql
SET LOCAL app.tenant_id  = :tenantId;
SET LOCAL app.company_id = :companyId;
```

`SET LOCAL` aman karena ikut transaction dan otomatis hilang setelah commit/rollback.

---

## 8. Config baru

`application.yml`:

```yaml
app:
  context:
    strict: true         # mode transisi: false
    warn-on-fallback: true
  jwt:
    secret: ${APP_JWT_SECRET}

spring:
  flyway:
    enabled: true        # WAJIB sebelum migrasi V56+
    validate-on-migrate: true
```

Tambahkan `APP_JWT_SECRET` ke environment (docker-compose sudah punya `JWT_SECRET`, tapi belum dipetakan ke `app.jwt.secret`).

---

## 9. Tahapan implementasi (roadmap)

| Fase | Aktivitas | Exit criteria |
|---|---|---|
| **0 — Inventory** | Daftar semua literal tenant/company, native query tanpa filter, service yang belum pakai session | Laporan daftar lengkap + baseline test |
| **1 — Fondasi** | `RequestContext`, `ContextHolder`, `ContextFilter`, `ContextService`, `ScopedQueryHelper`, MDC | Context terisi di UI & REST; ThreadLocal bersih; log mismatch muncul |
| **2 — JWT & switch** | Claim `company`, `/auth/switch-company`, perbaiki authority stale, validasi `BranchController` | Switch company mengubah context di UI dan REST |
| **3 — Konversi modul** | Master → P2P → O2C → Inventory → Finance → HR (Fase 6.2) | Tiap modul lolos test isolasi |
| **4 — Strict mode** | `app.context.strict=true`, hapus fallback `1L`/`11L`, native query guard | Tidak ada literal tenant/company di source |
| **5 — DB RLS** | Role aplikasi + policy + `SET LOCAL` + Flyway ON | User company 11 tidak bisa SELECT data company 9 walau lewat SQL manual |
| **6 — Observability** | Audit trail pakai `context.userId()`, metrik context-missing, alert | Audit log berisi user/tenant/company; alert saat context gagal |

---

## 10. Testing

### Wajib
1. **Unit:** `ContextHolder` set/get/clear, `strict` melempar exception bila kosong.
2. **MockMvc:**
   - Login sebagai user company 11 → hanya lihat data company 11.
   - Switch ke company 9 → hasil berubah, data company 11 tidak muncul.
   - User company 11 POST dokumen → `company_id = 11` tersimpan.
3. **JWT:** token tanpa claim `company` ditolak di strict mode.
4. **Native query guard:** query tanpa `:tenantId`/`:companyId` gagal saat test.
5. **RLS (Testcontainers Postgres):** query langsung sebagai `analisakoe_app` dengan `app.company_id=11` tidak melihat baris company 9.
6. **Regresi finansial:** jurnal debit=kredit, HPP/COGS, reversal, dan saldo stok tetap benar setelah konversi.
7. **CI gate:** grep/ArchUnit melarang `1L`/`11L` sebagai tenant/company di `src/main/java`.

### Progres implementasi (27 Nov 2026)

- Fase 1–3 selesai: `RequestContext`, `ContextHolder`, `ContextFilter`, `ContextService`, claim JWT `company`, `/auth/switch-company`, `CompanyAccessService`, serta 5 service master data.
- Fase 4 (P2P) sebagian besar selesai:
  - **Purchase Request**: list, form, create, edit, view, update, confirm/unconfirm/void/delete, print, report, `/api/pr-available`, `/api/pr-details`, dan **My Requests** sudah memakai `context.tenantId()` + `context.companyId()` (baik query maupun parameter bound).
  - **Purchase Order**: list, master, create/edit/view/update, mutasi status, validasi qty PR, dan policy check sudah terfilter company.
  - **GRN / Invoice / RFQ / 3-way match**: daftar dokumen dan master sudah terfilter company;penulisan dokumen mengikuti company aktif atau company dokumen induk.
  - `NumberRangeService` memakai tenant dari context (entity `core.number_range` masih per-tenant, bukan per-company).
  - Retur pembelian: tenant literal `1` pada INSERT transaksi, header, dan jurnal diganti `context.tenantId()`.
- **Price list pembelian (27 Nov 2026)**: diselaraskan dengan pendekatan condition record SAP. `pur.price_list` kini punya `company_id`, `condition_type` (default `PB00`), dan `price_unit`; migrasi `V58__price_list_company_condition.sql` menambah unique condition key `(tenant, company, supplier, item, uom, currency, valid_from, valid_to, min_qty, condition_type)`. Semua query price list (form, simpan, hapus, wizard copy, `/api/get-price`, retur pembelian)sudah difilter tenant + company. Determinasi harga memakai scale terbesar dengan `min_qty <= qty` (bukan sekadar `ORDER BY min_qty DESC`). Baris PO menyimpan `price_source` (`PRICE_LIST`/`RFQ`/`MANUAL`), `condition_type`, dan `price_unit`.
- Migrasi `V58` sudah dijalankan manual via `psql` karena `spring.flyway.enabled=false`; file migrasi tetap disimpan untuk berikutnya.
- Verifikasi price list: user company 11 melihat 21 baris harga dan PR company 11; user company 9 melihat 0 baris dan harga tidak ditemukan. Uji scale: qty 1 → 450.000, qty 10 → 400.000. Data/user uji sudah dihapus.
- **Urutan determinasi + condition terpisah (27 Nov 2026)**: migrasi `V59__price_condition_sequence.sql` menambah `condition_source` (`CONTRACT`/`INFO_RECORD`/`RFQ`/`LAST_PO`/`MANUAL`), `condition_class` (`PRICE`/`DISCOUNT`/`SURCHARGE`/`TAX`), `rate`, `calculation_order`, serta tabel audit `pur.po_condition`. Urutan: kontrak → price list/info record → RFQ yang menang → PO terakhir → manual. Diskon/surcharge/pajak dihitung setelah harga dasar dan disimpan per baris PO. `/api/get-price` mengembalikan `basePrice`, `price` (setelah condition non-pajak), `taxRate`, dan daftar condition; form PO menampilkan ringkasan condition dan mengirim `basePrice` agar tidak double discount saat simpan.
- Verifikasi condition: diskon 10% + pajak 11% mengubah harga dasar 450.000 → 405.000 (`taxRate=11`); saat ada record CONTRACT 400.000, urutan memilih CONTRACT dan harga akhir 360.000. Simpan PO menghasilkan header `total=799.200`, `tax=79.200` untuk qty 2, dengan 3 baris `pur.po_condition` (PRICE CONTRACT, DISCOUNT, TAX). Data/user uji sudah dihapus.
- Verifikasi RFQ & LAST_PO (28 Nov 2026): kombinasi supplier 1 / item 2 / uom 1 (tanpa price list) dengan RFQ `WON` harga 300.000 dan PO `RECEIVED` harga 250.000 menghasilkan `priceSource=RFQ`, `price=300.000`. Setelah status RFQ diubah jadi `LOST`, determinasi jatuh ke `priceSource=LAST_PO`, `price=250.000`. Semua fixture dan user uji sudah dihapus; jumlah baris kembali ke 6 PO, 2 RFQ, 21 price list, 0 `po_condition`.
- Audit context (28 Nov 2026): perbaikan fondasi strict — `/ui` ikut cabang UI, UI tanpa session di-redirect ke `/ui/login` (termasuk header `HX-Redirect` untuk HTMX), REST tanpa JWT dijawab **401 JSON**, `IllegalStateException` dari `ContextService` diterjemahkan **400** (bukan 500), dan polling notifikasi mengalihkan ke login bila session habis.
- Konversi lanjutan (28 Nov 2026): 17 service bersama, 27 UI controller, dan 19 UI controller dengan literal SQL diubah memakai `context.tenantId()`/`context.companyId()` atau parameter `:tenantId`. Warning “company aktif ≠ fallback 11” dihapus karena tidak lagi mencerminkan perilaku transaksi. Fallback non-company (warehouse/supplier `1L`, increment `+ 1L`, argumen warehouse ke-2 `stockIn`/`stockOut`) sengaja dipertahankan.
- Verifikasi strict (28 Nov 2026, instance port 8086): `/ping` 200; `/ui/login` 200; `/ui/` dan `/ui/purchasing/pr` tanpa session → **302 ke login**; `/auth/me` tanpa JWT → **401**; login UI → 302 dashboard; halaman purchasing dan `/ui/notifications/api/list` → **200**; login REST → token dan `/auth/me` ber-JWT → **200**. Probe `/md/items` → 500 karena user uji `usersby` (role STAFF/VIEWER) tidak memiliki permission `md.item.read`, bukan karena context.
- **Mode saat ini: `app.context.strict=true`** di `application.yml` dan `application-example.yml`. Fallback transisi `1`/`11` masih ada di `ContextService` hanya untuk mode `warn` dan tidak dipakai dalam mode strict.
- Uji regresi lintas company (28 Nov 2026): user uji `regtest9`/`regtest10` (role ADMIN, company default 9/10) menulis cost center via UI. Hasil: `RECT9` tersimpan di `(tenant=1, company=9)` dan `RECT10` di `(tenant=1, company=10)`. Sebelum perbaikan, halaman list cost center menampilkan data kedua company; setelah `UiCostCenterController` memakai `:tenantId`/`:compId` pada query list, dropdown parent, lookup by-id, UPDATE, dan DELETE, masing-masing user hanya melihat datanya sendiri (own=true, other=false). Akses by-id company 9 ke data company 10 kini ditolak (edit → 302 “Data tidak ditemukan”, delete → 302 tanpa menghapus). User dan data uji sudah dihapus.
- Audit lanjutan (28 Nov 2026): masih ada ~100 query tanpa predikat tenant/company di luar P2P, terutama `UiBatchProcessController` (posting AR/AP/inventory/depresi/cash global, void dan hapus jurnal lintas company), daftar/mutasi dokumen O2C/R2R dan HR/asset berbasis id saja, serta repository `@Query` di `JournalRepository`, `InvStockBalanceRepository`, `ReportService`, `FinanceService`, dan `GrnService`. Ini bukan kegagalan strict mode — strict menjamin context ada, tetapi tidak otomatis menambahkan filter ke query. Prioritas: P0 batch posting & jurnal, P1 akses by-id dokumen, P2 service/repository.
- Perbaikan P0 audit (28 Nov 2026): `UiBatchProcessController` kini memfilter tenant/company pada seluruh posting AR/AP/inventory/depresi/kas-bank, void/hapus jurnal, dan reset status. `UiJournalController`, `UiApPaymentController`, `UiPaymentController`, `UiFinanceController`, dan `UiCashAdvanceController` juga memakai company aktif untuk daftar jurnal, kas/bank, AR/AP, bank, supplier/customer, serta lookup COA. Depresi aset di-scope lewat join ke `fin.asset_master` karena `fin.asset_depreciation_log` tidak punya kolom tenant/company.
- Akun demo (28 Nov 2026): user `demo` / password `demo123` (migrasi `V60__demo_readonly_user.sql`, diapply manual via `psql`). Role `DEMO` hanya memiliki 26 permission `*.read` plus laporan `fin.report.bs`/`fin.report.is`; modul UI ditampilkan tanpa `USER_MGMT`; company dibatasi hanya **11**. `SessionInterceptor` menolak semua mutasi UI, dan `DemoReadOnlyFilter` menolak semua mutasi REST (`POST`/`PUT`/`DELETE`/`PATCH`) untuk `ROLE_DEMO` (403) termasuk endpoint tanpa `@PreAuthorize`. `GlobalExceptionHandler` menerjemahkan `AccessDeniedException` menjadi 403 (sebelumnya 500). Halaman login menampilkan kredensial demo.
- Verifikasi demo: halaman login menampilkan kredensial; login UI 302 → dashboard 200; halaman purchasing 200; POST UI → **403**; login REST OK; `/auth/me` 200; `GET /md/items` 200; `POST /md/items` → **403**.
- Perbaikan P1 audit (28 Nov 2026): `UiUserController` kini membatasi list, form, create, update, dan delete ke tenant/company aktif serta hanya mengizinkan assignment company yang dimiliki actor. `UiDepartmentController`, `UiPositionController`, `UiSalespersonController`, `UiFixedAssetController`, dan `UiNoteController` sudah memakai `:tenantId`/`:compId` pada list, dropdown, lookup by-id, update, dan delete. `NoteService` memakai repository scoped, dan unpost note sekarang menghapus jurnal dengan filter tenant/company via `JournalService.deleteByTypeAndRemarks(tenantId, companyId, ...)`.
- Perbaikan P1 O2C (28 Nov 2026): `UiSalesInvoiceController` (list, confirm, unconfirm, void, edit, update, reversal jurnal), `UiSalesOrderController` (service + controller by-id, void, unconfirm, dropdown), `UiSalesQuotationController` (list, detail, send/accept/reject/void, convert), dan `UiSalesReturnController` (list, confirm/unconfirm/void/delete) kini terfilter tenant/company aktif. `SalesOrderService` memakai `SalesOrderRepository.findByIdAndTenantIdAndCompanyId`.
- Perbaikan P2 batch (28 Nov 2026): `UiPurchaseInvoiceController` (list/view/edit/update/confirm/void/delete + lookup GRN dan jurnal), `UiRfqController` (approval submit/approve/reject, convert-to-po, close/void, PR update), `UiGrnController` (lookup header, 3-way match, pi-reference, delete, API PO details), `UiInventoryAdjustmentController`, `UiStockOpnameController`, `UiExpenseController`, `UiFiscalPeriodController`, `UiPaymentMethodController`, `UiPaymentTermController`, dan `UiUomSetController` kini memakai `:tenantId`/`:compId` pada list, lookup by-id, mutasi, dan query turunan. Repository baru: `GrnRepository.findByIdAndTenantIdAndCompanyId`, `PurchaseInvoiceRepository.findByIdAndTenantIdAndCompanyId`, `SalesOrderRepository.findByIdAndTenantIdAndCompanyId`. Master tenant-level (`md.uom`, `md.uom_set`, `md.payment_term`, `fin.payment_method`) difilter tenant saja; tabel detail yang tidak punya kolom tenant/company diamankan lewat join/EXISTS ke header yang sudah terfilter. Fallback `warehouseId = 1L` sengaja dipertahankan.
- Verifikasi audit lintas company (28 Nov 2026): 30/30 pemeriksaan lolos untuk users, department, position, salesperson, asset, note, fiscal period, expense, stock opname, sales order, quotation, return, invoice, purchase invoice, RFQ, cross-company edit (403), dan demo REST write (403 dengan pesan `read-only`). Fixture audit sudah dibersihkan.
- Modul Employee Request (28 Nov 2026): migrasi `V61__employee_request_crud.sql` menambahkan `hr.employee_request_hdr` + `hr.employee_request_dtl` (item, UOM, qty, keterangan, tanggal kebutuhan — tanpa harga), permission `hr.employee_request.read/write`, dan menu HR & GA `/ui/hr/employee-requests`. `UiEmployeeRequestController` memfilter tenant/company pada list, dropdown, by-id, create/update, status (submit/approve/reject/cancel), dan delete; akses lintas company menghasilkan 403. Alur CRUD dan isolasi company sudah diuji.
- Lookup item tenant-level (28 Nov 2026): dropdown item di `UiMyRequestController`, `UiStockOpnameController`, `UiGrnController`, dan `UiEmployeeRequestController` kini memakai `findByTenantIdAndDeletedAtIsNull` / filter `tenant_id` saja. Ini mengatasi dropdown kosong pada company yang belum memiliki master item; transaksi tetap disimpan di company aktif.
- Pilihan company pada master (28 Nov 2026): form Employee (`/ui/hr/employees`) dan Salesperson (`/ui/master/salespersons`) kini memiliki dropdown company berdasarkan `core.user_company` user yang login, kolom COMPANY di daftar, dan validasi 403 untuk company yang tidak diakses. List/edit/delete karyawan dan salesperson juga di-scope `tenant_id + company_id`; employee pada form salesperson otomatis difilter sesuai company terpilih. Akun demo tetap 403 untuk mutasi.
- Tampilan My Requests (29 Nov 2026): urutan kolom diubah menjadi Tanggal, Doc No, Item, Requestor, Remarks, Status, Aksi. Tanggal diformat `dd-MM-yyyy`; nama requestor diambil dari `hr.employee` pada tenant/company aktif. Tombol **+ New Request** dipindah ke bagian atas. Setiap baris memiliki tombol **Detail** (read-only, tersedia untuk semua status); **Edit/Cancel/Hapus** tetap hanya untuk status `DRAFT`/`CANCELLED` sesuai aturan bisnis PR. Badge status dan tombol aksi kini memakai class CSS bersama dengan ukuran/warna proporsional per status.
### Batch 1 — Best practice ERP (29 Nov 2026)

- **Fondasi numerik & jurnal**: `V62__number_range_company_scoped.sql` (diapply manual) menambah `company_id` dan unique `(tenant, company, doc_type, period)`. `NumberRangeService`, `NumberRange` entity/repo, serta seluruh pemanggil (PO, PR, PI, SI, GRN, Retur, Kas Bon, pembayaran) memakai penomoran per company dan tanggal dokumen.
- **Jurnal kanonik**: `JournalService` sekarang mencari COA `ACTIVE` non-header pada `tenant + company`, mewajibkan minimal 2 baris, debit XOR kredit, nominal > 0, serta menyimpan `ref_type`/`ref_id`. Tidak ada lagi penghapusan jurnal tanpa scope. `JournalHdr.status` dipakai untuk menandai `REVERSED`. Reversal invoice penjualan memakai COA `2201` (COA `4301` tidak tersedia di company 11).
- **Finance/R2R**: repository COA/journal/AR/AP/cash dan `FinanceService`, `ReportService`, report controller, serta `UiPaymentController` difilter tenant + company. `batchPost*` mengagregasi error dan melempar `BusinessException`. Penerimaan pembayaran mencatat `:compId` dan memakai tanggal dokumen asal saat reversal.
- **P2P**: `GrnService` + `UiGrnController` (bug index qty `d[1]`→`d[2]`, urutan confirm setelah validasi over-receive), `PurchaseInvoiceService`/`PurchaseInvoiceRepository`, `UiPurchaseInvoiceController` (3-way match qty + price tolerance 2%, void tanpa silent catch, reversal via service), `UiApPaymentController` (invoice/payment/jurnal ter-scope), dan `UiPurchaseReturnController` (POSTED tidak bisa dihapus/diubah). Direct PO kini wajib minimal 1 baris item dan total dihitung dari baris (bukan input bebas).
- **O2C**: `StockValuationService.stockOut()` mengunci saldo dengan `FOR UPDATE`. `UiSalesReturnController.confirm/unconfirm` kini memanggil `SalesReturnService.post/unpost` (stok + jurnal + reversal), void menolak status POSTED. `refreshGoodsIssueStatus()` tidak menurunkan status terminal (`DELIVERED`/`CLOSED`/`CONFIRMED`/`VOID`) dan query turunannya ter-scope. `SalesDeliveryService` ditandai `@Deprecated` (jalur legacy dormant).
- **HR/master**: `UiCompanyController`, `UiRoleController`, `UiPayrollController`, `PayrollService`, `CashAdvanceService`, dan repository terkait difilter tenant + company. Kas Bon kini punya `doc_no` dari number range, pencarian jurnal/kas saat unpost ter-scope, dan `UiLoginController` menggabungkan permission role (`core.role_permission`) dengan permission langsung (`sys.user_permission`).
- **Otorisasi UI server-side (C1)**: `SessionInterceptor` menolak mutasi `/ui/**` bila pengguna tidak memiliki permission write modul (ADMIN bypass), selain pembatasan read-only akun DEMO. Permission baru `fin.journal.write` dan backfill `sys.user_permission` ada di `V63__permission_sync_and_journal_write.sql` (diapply manual).
- Fallback non-company yang diminta (`warehouse 1L`, `supplier 1L`, `+ 1L`, argumen warehouse ke-2 `stockIn`/`stockOut`) sengaja tidak diubah.
- Belum selesai: RLS/DB role, Flyway otomatis, audit trail, test automatis, dan konversi sisa query tanpa filter di luar jalur kritis di atas.

### Perbaikan UI/UX prioritas P0 + P1 (29 Nov 2026)

- **Fondasi bersama**: `lang="id"` dan meta description pada seluruh template; `meta ui-guard/ui-readonly/ui-canwrite`; CSS bersama baru `static/css/ui-components.css` (token warna, tabel, tombol, breadcrumb, toast, modal, sidebar drawer, scroll tabel); duplikasi `<style>` di `fragments/head.html` dipindahkan ke CSS; `theme.css` dibuat sebagai shim kompatibilitas untuk 3 halaman PO lama; konflik layout/`!important` di `app.css` dikonsolidasikan.
- **Navigasi & keterbacaan**: breadcrumb dan `aria-current` di header/sidebar; group menu keyboard-friendly; label `for`, `aria-label`, `aria-live`, `scope` pada komponen utama; kontras teks dinaikkan (`#475569`); halaman error ramah (403/404/500) lewat `UiErrorController` + `ui/error/error.html`; judul halaman login memakai `h1`.
- **Paginator**: hanya berjalan pada `table[data-erp-list]` dan bukan di dalam `<form>`, sehingga tabel form transaksi tidak lagi terkena paginator/filter. Penanda ditambahkan ke seluruh template `*_list.html` (kecuali `stock_balance.html` yang ditangani manual).
- **Guard otorisasi UI**: `SessionInterceptor` mengekspos `uiReadOnly`/`uiCanWrite` ke template; tombol/form mutasi pada akun demo atau pengguna tanpa permission write dinonaktifkan/disembunyikan, sementara otorisasi server-side 403 tetap berlaku. Switch company dan logout dikecualikan (`data-ui-allow`).
- **Feedback**: `.success-msg`/`.error-msg` otomatis tampil sebagai toast dengan `aria-live`; `erpConfirm(message, callback, title)` dipakai pada aksi PR/PO/AP payment/invoice void, batch posting, dan payroll. `alert()` diganti toast pada alur tersebut.
- **Bug UI**: link dashboard ke `/ui/sales/orders`; `colspan` tabel stok 8→9; dropdown tahun payroll diisi dinamis dan JS validasi period diperbaiki; `required` tanpa `name` pada price input PO dihapus; UOM direct PO mengikuti item terpilih (`data-uom`).
- **Verifikasi**: build `mvn -q -DskipTests clean package` sukses; restart JAR PID 8912; `/api/ping` 200; login demo UI 200; GET halaman demo 200; POST demo UI 403 dengan halaman ramah; login admin dan halaman Dashboard/PR/direct-PO/stock-balance/payroll 200; `theme.css` 200. Lighthouse ulang: login Accessibility/Best Practices/SEO **1.00/1.00/1.00**; halaman PR demo **0.88/1.00/1.00** (sisa: `color-contrast`, `label`, `list`, `td-has-header` pada tabel lama).
- Commit terkait: `cf1ef70` (fondasi), `41c8e59` (guard & konfirmasi).

---

## 11. Risiko & mitigasi

| Risiko | Mitigasi |
|---|---|
| ThreadLocal bocor ke thread pool | `finally { ContextHolder.clear(); }` di filter; test async |
| Native query lolos dari `@Filter` | `ScopedQueryHelper` + static check + strict mode |
| Data lama company 1 vs user company 11 | Backfill via SQL `BEGIN; ... ROLLBACK;` dulu, baru commit setelah verifikasi |
| Flyway mati → migrasi tidak jalan | Aktifkan Flyway + `validate-on-migrate` di Fase 0/5 |
| Superuser bypass RLS | Buat role `analisakoe_app`, jangan pakai `postgres` di runtime |
| Job scheduled tanpa context | `ContextHolder.runAs(...)` |
| Switch cabang tapi token REST lama | `/auth/switch-company` mengeluarkan token baru; TTL access token pendek |
| User tidak punya company | Login sudah ditolak; pertahankan, jangan fallback ke 11 |

---

## 12. Definition of Done

- [ ] Tidak ada `tenantId = 1L` / `companyId = 11L` di `src/main/java`
- [ ] Semua native query transaksi memakai `:tenantId` dan `:companyId`
- [ ] Ganti cabang di UI langsung mengubah data yang tampil & company dokumen baru
- [ ] REST dengan JWT company 11 tidak bisa mengakses data company 9
- [ ] Audit log mencatat `user_id`, `tenant_id`, `company_id` untuk setiap mutasi
- [ ] Flyway aktif dan migrasi tervalidasi
- [ ] Test automatis alur P2P/O2C/R2R lolos di CI
- [ ] Role DB bukan superuser dan RLS aktif

---

## 13. File yang disentuh (ringkas)

**Baru**
- `context/RequestContext.java`
- `context/ContextHolder.java`
- `context/ContextFilter.java`
- `context/ContextService.java`
- `context/ScopedQueryHelper.java`
- `auth/CompanyAccessService.java`
- `db/migration/V56__number_range_company.sql`
- `db/migration/V57__app_role_and_rls.sql`

**Diubah**
- `auth/jwt/JwtService.java`
- `auth/jwt/JwtAuthFilter.java`
- `config/WebConfig.java`, `config/SecurityConfig.java`
- `web/ui/UiLoginController.java`, `web/ui/BranchController.java`
- `core/service/NumberRangeService.java`
- `fin/service/FiscalPeriodGuardService.java`, `JournalService.java`
- Seluruh service/controller pada Fase 6.2
- `src/main/resources/application.yml`
- `docker-compose.yml` (mapping `APP_JWT_SECRET`)
