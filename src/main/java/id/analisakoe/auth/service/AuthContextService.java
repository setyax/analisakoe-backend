package id.analisakoe.auth.service;

import id.analisakoe.context.ContextHolder;
import id.analisakoe.context.RequestContext;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Menyiapkan konteks tenant/company untuk alur autentikasi yang belum punya
 * session/JWT (login, refresh, dan lookup user oleh JWT filter).
 *
 * <p>Lookup memakai fungsi SECURITY DEFINER {@code core.auth_find_user*} yang
 * menembus RLS hanya untuk membaca tenant/company user. Setelah itu query
 * biasa berjalan dengan RLS aktif.</p>
 */
@Service
public class AuthContextService {

    @PersistenceContext
    private EntityManager em;

    /**
     * Set {@link ContextHolder} berdasarkan username.
     * Tidak melakukan restore; caller wajib menyimpan dan mengembalikan
     * konteks sebelumnya.
     */
    public RequestContext scopeForUsername(String username) {
        List<?> rows = em.createNativeQuery(
                        "SELECT user_id, tenant_id, default_company_id FROM core.auth_find_user(:username)")
                .setParameter("username", username)
                .getResultList();
        return apply(rows);
    }

    /**
     * Set {@link ContextHolder} berdasarkan user id.
     * Tidak melakukan restore; caller wajib menyimpan dan mengembalikan
     * konteks sebelumnya.
     */
    public RequestContext scopeForUserId(Long userId) {
        List<?> rows = em.createNativeQuery(
                        "SELECT user_id, tenant_id, default_company_id FROM core.auth_find_user_by_id(:userId)")
                .setParameter("userId", userId)
                .getResultList();
        return apply(rows);
    }

    private RequestContext apply(List<?> rows) {
    if (rows.isEmpty()) {
        return null;
    }

    Object[] row = (Object[]) rows.get(0);
    Long userId = ((Number) row[0]).longValue();
    Long tenantId = ((Number) row[1]).longValue();
    Long companyId = row[2] == null ? null : ((Number) row[2]).longValue();

    RequestContext ctx = new RequestContext(tenantId, companyId, userId, "AUTH");
    ContextHolder.set(ctx);

    // === TAMBAHKAN INI ===
    // Sinkronkan ke sesi PostgreSQL agar RLS core.app_user/role lolos.
    // set_config(..., true) = SET LOCAL, berlaku sampai transaksi selesai.
    em.createNativeQuery("SELECT set_config('app.tenant_id', :t, true)")
      .setParameter("t", String.valueOf(tenantId))
      .getResultList();
    if (companyId != null) {
        em.createNativeQuery("SELECT set_config('app.company_id', :c, true)")
          .setParameter("c", String.valueOf(companyId))
          .getResultList();
    }
    // === SELESAI ===

    return ctx;
}
}
