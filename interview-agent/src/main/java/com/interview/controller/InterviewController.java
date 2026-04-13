package com.interview.controller;

import com.interview.service.InterviewService;
import com.interview.service.RateLimiterService;
import com.interview.service.ResumeService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@RestController
@RequestMapping("/interview")
@RequiredArgsConstructor
public class InterviewController {

    private final ResumeService resumeService;
    private final InterviewService interviewService;
    private final RateLimiterService rateLimiterService;

    /**
     * 上传简历，开始面试
     * POST /interview/start
     * body: {
     *   "resume": "简历全文（复用 sessionId 时可省略）",
     *   "targetCompany": "字节跳动（可选）",
     *   "jobDescription": "...（可选）",
     *   "sessionId": "已有 session（可选）——传入则尝试复用已有简历，跳过 LLM 解析"
     * }
     * resp: { "sessionId": "uuid", "greeting": "面试官开场白..." }
     */
    @PostMapping("/start")
    public Map<String, String> start(@RequestBody Map<String, String> body) {
        String resume = body.getOrDefault("resume", "");
        String targetCompany = body.getOrDefault("targetCompany", "");
        String jobDescription = body.getOrDefault("jobDescription", "");
        String existingSessionId = body.get("sessionId"); // null 表示全新面试

        if (resume.isBlank() && (existingSessionId == null || existingSessionId.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请提供简历内容或已有 sessionId");
        }

        String sessionId = resumeService.processResume(resume, targetCompany, existingSessionId);
        interviewService.registerJd(sessionId, jobDescription);
        interviewService.registerCompany(sessionId, targetCompany);
        String greeting = interviewService.startInterview(sessionId);

        return Map.of("sessionId", sessionId, "greeting", greeting);
    }

    /**
     * 多轮面试对话（带令牌桶限流：每 sessionId 每分钟最多 10 次）
     * POST /interview/chat
     * body: { "sessionId": "xxx", "message": "用户回答" }
     * resp: { "reply": "面试官追问..." }
     */
    @PostMapping("/chat")
    public Map<String, Object> chat(@RequestBody Map<String, String> body) {
        String sessionId = body.get("sessionId");
        if (!rateLimiterService.tryAcquireGlobal()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "服务繁忙，请稍后再试");
        }
        if (!rateLimiterService.tryAcquire(sessionId)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "请求过于频繁，请稍后再试（每分钟最多 10 次）");
        }
        String message = body.get("message");
        return interviewService.chat(sessionId, message);
    }

    /**
     * 调试接口：查看当前面试状态（phase / turn）
     * GET /interview/status/{sessionId}
     */
    @GetMapping("/status/{sessionId}")
    public Map<String, Object> status(@PathVariable String sessionId) {
        return interviewService.getStatus(sessionId);
    }

    /**
      结束面试，生成评价报告
      POST /interview/end
      body: { "sessionId": "xxx" }
      resp: { "report": "面试报告..." }
     */
    @PostMapping("/end")
    public Map<String, String> end(@RequestBody Map<String, String> body) {
        String sessionId = body.get("sessionId");
        String report = interviewService.generateReport(sessionId);
        interviewService.writeReportToExcel(sessionId, report);
        return Map.of("report", report);
    }
}


