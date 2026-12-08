package com.procuremate.platform.dict;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 字典查询（{@code pf_dict}）。用于前端状态/单位等中文展示，业务状态仍以英文落库。
 */
@Service
public class DictService {

    private static final String SELECT = """
            select dict_code, dict_label from pf_dict where dict_type = ? order by sort_no, id
            """;

    private final JdbcTemplate jdbcTemplate;

    public DictService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<Map<String, Object>> listByType(String type) {
        return jdbcTemplate.query(SELECT,
                (rs, i) -> Map.<String, Object>of(
                        "code", rs.getString("dict_code"),
                        "label", rs.getString("dict_label")),
                type);
    }
}
