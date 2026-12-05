package id.analisakoe.security;

import id.analisakoe.auth.service.AuthContextService;
import id.analisakoe.context.ContextHolder;
import id.analisakoe.context.RequestContext;
import id.analisakoe.core.repository.AppUserRepository;
import org.springframework.security.core.userdetails.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserDetailsServiceImpl implements UserDetailsService {

    private final AppUserRepository userRepository;
    private final AuthContextService authContextService;

    public UserDetailsServiceImpl(AppUserRepository userRepository,
                                  AuthContextService authContextService) {
        this.userRepository = userRepository;
        this.authContextService = authContextService;
    }

    @Override
    @Transactional(readOnly = true)
    public UserDetails loadUserByUsername(String username) throws UsernameNotFoundException {
        RequestContext previous = ContextHolder.get();
        boolean scoped = false;
        try {
            // Jalur JWT filter berjalan sebelum ContextFilter, jadi belum ada
            // tenant/company. Lookup user butuh konteks agar RLS core.app_user
            // dan core.role tidak memblokir baris.
            if (previous == null || previous.tenantId() == null) {
                authContextService.scopeForUsername(username);
                scoped = true;
            }
            return userRepository.findByUsername(username)
                    .map(UserPrincipal::new)
                    .orElseThrow(() -> new UsernameNotFoundException("User tidak ditemukan: " + username));
        } finally {
            if (scoped) {
                ContextHolder.set(previous);
            }
        }
    }
}
