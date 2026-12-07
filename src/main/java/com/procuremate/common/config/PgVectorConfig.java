package com.procuremate.common.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.DatabasePopulatorUtils;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;

/**
 * PostgreSQL 向量派生库配置。
 *
 * <p>与 MySQL 主库完全隔离：
 * <ul>
 *   <li>独立 {@link DataSource}，前缀 {@code pgvector.*}</li>
 *   <li>只暴露 {@link JdbcTemplate}，<b>不建 EntityManagerFactory</b>，不参与 JPA 事务</li>
 *   <li>启动时执行 {@code pg/schema-pg.sql}（幂等）</li>
 * </ul>
 *
 * <p>硬约束：PG 不可用时应用仍须能启动，仅知识库检索功能降级。
 */
@Configuration
public class PgVectorConfig {

    private static final Logger log = LoggerFactory.getLogger(PgVectorConfig.class);

    @Bean("pgDataSourceProperties")
    @ConfigurationProperties("pgvector")
    public DataSourceProperties pgDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean("pgDataSource")
    public DataSource pgDataSource(@Qualifier("pgDataSourceProperties") DataSourceProperties props) {
        return props.initializeDataSourceBuilder().build();
    }

    @Bean("pgJdbcTemplate")
    public JdbcTemplate pgJdbcTemplate(@Qualifier("pgDataSource") DataSource dataSource) {
        JdbcTemplate template = new JdbcTemplate(dataSource);
        template.setQueryTimeout(10);
        return template;
    }

    /**
     * 建表脚本执行器。失败只告警，不阻断启动——PG 是派生库，挂了业务照常。
     */
    @Bean
    public ApplicationRunner pgSchemaInitializer(@Qualifier("pgDataSource") DataSource dataSource,
                                                 @Value("${pgvector.init-on-startup:true}") boolean initOnStartup,
                                                 @Value("${pgvector.schema-location:classpath:pg/schema-pg.sql}") String location) {
        return args -> {
            if (!initOnStartup) {
                log.info("pgvector.init-on-startup=false, skip schema init");
                return;
            }
            try {
                ResourceDatabasePopulator populator = new ResourceDatabasePopulator();
                populator.addScript(new ClassPathResource(location.replace("classpath:", "")));
                populator.setSqlScriptEncoding("UTF-8");
                DatabasePopulatorUtils.execute(populator, dataSource);
                log.info("pg vector schema initialized: {}", location);
            } catch (Exception e) {
                log.warn("pg vector schema init failed, knowledge base search will be unavailable: {}",
                        e.getMessage());
            }
        };
    }
}
