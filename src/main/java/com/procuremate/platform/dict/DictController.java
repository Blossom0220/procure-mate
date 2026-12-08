package com.procuremate.platform.dict;

import com.procuremate.common.api.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 字典只读接口。前端用于状态/单位中文展示。
 */
@RestController
@RequestMapping("/api/v1/dict")
public class DictController {

    private final DictService dictService;

    public DictController(DictService dictService) {
        this.dictService = dictService;
    }

    @GetMapping("/{type}")
    public Result<List<Map<String, Object>>> list(@PathVariable String type) {
        return Result.ok(dictService.listByType(type));
    }
}
