package id.analisakoe.config;

import id.analisakoe.context.ContextHolder;
import id.analisakoe.context.RequestContext;

import javax.sql.DataSource;
import java.io.Closeable;
import java.io.IOException;
import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * DataSource wrapper yang menyetel variabel RLS PostgreSQL
 * ({@code app.tenant_id}, {@code app.company_id}) pada koneksi yang dipakai
 * Hibernate.
 *
 * <p>StatementInspector tidak bisa dipakai untuk prefix
 * {@code SET LOCAL ...;} karena PostgreSQL JDBC tidak mengembalikan result set
 * dari multi-statement seperti itu. Wrapper ini menyetel GUC lewat statement
 * terpisah pada koneksi yang sama, lalu meresetnya saat koneksi dikembalikan
 * ke pool.</p>
 */
public class RlsDataSource implements DataSource, Closeable {

    private final DataSource delegate;

    public RlsDataSource(DataSource delegate) {
        this.delegate = delegate;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrap(delegate.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrap(delegate.getConnection(username, password));
    }

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return delegate.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        delegate.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        delegate.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return delegate.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return delegate.getParentLogger();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        return delegate.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return delegate.isWrapperFor(iface);
    }

    @Override
    public void close() throws IOException {
        if (delegate instanceof Closeable closeable) {
            closeable.close();
        }
    }

    private static Connection wrap(Connection connection) {
        return (Connection) Proxy.newProxyInstance(
                RlsDataSource.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                new RlsConnectionHandler(connection)
        );
    }

    private static final class RlsConnectionHandler implements InvocationHandler {

        private final Connection delegate;
        private boolean initialized;
        private Long lastTenantId;
        private Long lastCompanyId;

        private RlsConnectionHandler(Connection delegate) {
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();

            if (method.getDeclaringClass() == Object.class) {
                return switch (name) {
                    case "equals" -> args != null && args.length == 1
                            && delegate.equals(unwrap(args[0]));
                    case "hashCode" -> delegate.hashCode();
                    case "toString" -> delegate.toString();
                    default -> method.invoke(delegate, args);
                };
            }

            if ("close".equals(name)) {
                try {
                    resetContext();
                } catch (SQLException ignored) {
                    // koneksi mungkin sudah rusak; tetap tutup
                }
                return invokeDelegate(method, args);
            }

            if ("prepareStatement".equals(name)
                    || "prepareCall".equals(name)
                    || "createStatement".equals(name)) {
                applyContext();
            }

            return invokeDelegate(method, args);
        }

        private Object invokeDelegate(Method method, Object[] args) throws Throwable {
            try {
                return method.invoke(delegate, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }

        private void applyContext() throws SQLException {
            RequestContext ctx = ContextHolder.get();
            Long tenantId = ctx == null ? null : ctx.tenantId();
            Long companyId = ctx == null ? null : ctx.companyId();

            if (initialized
                    && Objects.equals(tenantId, lastTenantId)
                    && Objects.equals(companyId, lastCompanyId)) {
                return;
            }

            try (Statement st = delegate.createStatement()) {
                if (tenantId == null) {
                    st.execute("RESET app.tenant_id");
                } else {
                    st.execute("SELECT set_config('app.tenant_id', '" + tenantId + "', false)");
                }
                if (companyId == null) {
                    st.execute("RESET app.company_id");
                } else {
                    st.execute("SELECT set_config('app.company_id', '" + companyId + "', false)");
                }
            }

            initialized = true;
            lastTenantId = tenantId;
            lastCompanyId = companyId;
        }

        private void resetContext() throws SQLException {
            if (!initialized) {
                return;
            }
            try (Statement st = delegate.createStatement()) {
                st.execute("RESET app.tenant_id");
                st.execute("RESET app.company_id");
            } finally {
                initialized = false;
                lastTenantId = null;
                lastCompanyId = null;
            }
        }

        private static Object unwrap(Object candidate) {
            if (candidate != null && Proxy.isProxyClass(candidate.getClass())) {
                InvocationHandler handler = Proxy.getInvocationHandler(candidate);
                if (handler instanceof RlsConnectionHandler rls) {
                    return rls.delegate;
                }
            }
            return candidate;
        }
    }
}
