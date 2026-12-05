package id.analisakoe.config;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;

/**
 * Membungkus DataSource aplikasi agar setiap koneksi menyetel variabel RLS
 * sesuai {@code ContextHolder}. BeanPostProcessor dipakai supaya DataSource
 * Hikari dari auto-configuration tetap menjadi sumber koneksi.
 */
@Component
public class RlsDataSourcePostProcessor implements BeanPostProcessor {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof DataSource dataSource && !(bean instanceof RlsDataSource)) {
            return new RlsDataSource(dataSource);
        }
        return bean;
    }
}
