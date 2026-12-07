package com.procuremate;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * ProcureMate 启动类。
 *
 * <p>模块化单体，按业务分包：mdm / pr / sourcing / po / inbound / settlement / kb / assistant，
 * 公共能力在 common 与 platform，AI 横切在 ai（S2 起加入）。
 *
 * <p>双库约定：MySQL 是唯一事实来源；PostgreSQL 只存向量，可 truncate 重建。
 *
 * <p>数据层全部手工装配（见 DatabaseConfig / PgVectorConfig），因此排除以下自动配置，
 * 避免"双 DataSource 导致主库退让"的经典问题：
 */
@SpringBootApplication(exclude = {
        DataSourceAutoConfiguration.class,
        DataSourceTransactionManagerAutoConfiguration.class,
        HibernateJpaAutoConfiguration.class,
        FlywayAutoConfiguration.class
})
@EnableAsync
@EnableScheduling
public class ProcureMateApplication {

    public static void main(String[] args) {
        SpringApplication.run(ProcureMateApplication.class, args);
    }
}
