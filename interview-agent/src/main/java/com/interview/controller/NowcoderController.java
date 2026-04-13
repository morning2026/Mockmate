package com.interview.controller;

import com.interview.service.NowcoderService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/nowcoder")
@RequiredArgsConstructor
public class NowcoderController {

    private final NowcoderService nowcoderService;

    /**
     * 一次性拉取指定公司面经写入向量库
     * POST /nowcoder/fetch
     * body: { "company": "字节跳动", "overwrite": true }
     * resp: { "stored": 42 }
     */
    @PostMapping("/fetch")
    public Map<String, Object> fetch(@RequestBody Map<String, Object> body) {
        String company = (String) body.get("company");
        boolean overwrite = Boolean.TRUE.equals(body.get("overwrite"));
        int stored = nowcoderService.fetchAndStore(company, overwrite);
        return Map.of("stored", stored, "company", company);
    }
}
