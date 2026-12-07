package com.procuremate.common.config;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManagerFactory;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.Database;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;

/**
 * MySQL 业务主库配置（全手工装配，不依赖 Boot 自动配置的条件判断）。
 *
 * <p>为什么手工装配：项目同时存在 MySQL 与 PostgreSQL 两个 {@link DataSource}，
 * Boot 的 {@code DataSourceAutoConfiguration} 会因"已存在 DataSource Bean"而整体退让，
 * 导致主库缺失。因此显式定义全部 Bean，行为完全可预期。
 *
 * <p>MySQL 为 {@code @Primary}，JPA、Flyway、事务管理器、JdbcTemplate 全部指向它。
 * PostgreSQL 见 {@link PgVectorConfig}，不参与 JPA 与事务。
 */
@Configuration
@EnableTransactionManagement
public class DatabaseConfig {

    // ------------------------------------------------------------------ 数据源

    @Bean
    @Primary
    @ConfigurationProperties("spring.datasource")
    public DataSourceProperties mysqlDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean
    @Primary
    public DataSource mysqlDataSource(
            @Qualifier("mysqlDataSourceProperties") DataSourceProperties properties) {
        HikariDataSource dataSource = properties.initializeDataSourceBuilder()
                .type(HikariDataSource.class)
                .build();
        dataSource.setMaximumPoolSize(12);
        dataSource.setMinimumIdle(2);
        dataSource.setConnectionTimeout(3000);
        dataSource.setPoolName("mysql-pool");
        return dataSource;
    }

    // ------------------------------------------------------------------ JPA

    @Bean
    public LocalContainerEntityManagerFactoryBean entityManagerFactory(
            @Qualifier("mysqlDataSource") DataSource dataSource) {
        HibernateJpaVendorAdapter adapter = new HibernateJpaVendorAdapter();
        adapter.setDatabase(Database.MYSQL);
        adapter.setShowSql(false);
        adapter.setGenerateDdl(false);

        Map<String, Object> props = new HashMap<>();
        props.put("hibernate.hbm2ddl.auto", "validate");
        props.put("hibernate.dialect", "org.hibernate.dialect.MySQLDialect");
        props.put("hibernate.jdbc.time_zone", "Asia/Shanghai");
        props.put("hibernate.format_sql", "false");

        LocalContainerEntityManagerFactoryBean emf = new LocalContainerEntityManagerFactoryBean();
        emf.setDataSource(dataSource);
        emf.setPackagesToScan("com.procuremate");
        emf.setJpaVendorAdapter(adapter);
        emf.setJpaPropertyMap(props);
        return emf;
    }

    @Bean
    @Primary
    public PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
        return new JpaTransactionManager(entityManagerFactory);
    }

    // ------------------------------------------------------------------ Flyway

    @Bean(initMethod = "migrate")
    public Flyway flyway(@Qualifier("mysqlDataSource") DataSource dataSource) {
        return Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .validateOnMigrate(true)
                .load();
    }

    // ------------------------------------------------------------------ Jdbc

    @Bean
    @Primary
    public JdbcTemplate jdbcTemplate(@Qualifier("mysqlDataSource") DataSource dataSource) {
        JdbcTemplate template = new JdbcTemplate(dataSource);
        template.setQueryTimeout(10);
        return template;
    }
}
