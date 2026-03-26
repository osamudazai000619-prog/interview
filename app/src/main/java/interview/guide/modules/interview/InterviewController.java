package interview.guide.modules.interview;

import interview.guide.common.annotation.RateLimit;
import interview.guide.common.result.Result;
import interview.guide.modules.interview.model.*;
import interview.guide.modules.interview.service.InterviewHistoryService;
import interview.guide.modules.interview.service.InterviewPersistenceService;
import interview.guide.modules.interview.service.InterviewSessionService;
import interview.guide.modules.interview.service.QwenAsrService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 面试控制器
 * 提供模拟面试相关的API接口
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class InterviewController {
    
    private final InterviewSessionService sessionService;
    private final InterviewHistoryService historyService;
    private final InterviewPersistenceService persistenceService;
    private final QwenAsrService qwenAsrService;

    /**
     * 创建面试会话
     */
    @PostMapping("/api/interview/sessions")
    @RateLimit(dimensions = {RateLimit.Dimension.GLOBAL, RateLimit.Dimension.IP}, count = 5)
    public Result<InterviewSessionDTO> createSession(@RequestBody CreateInterviewRequest request) {
        log.info("创建面试会话，题目数量: {}", request.questionCount());
        InterviewSessionDTO session = sessionService.createSession(request);
        return Result.success(session);
    }
    
    /**
     * 获取会话信息
     */
    @GetMapping("/api/interview/sessions/{sessionId}")
    public Result<InterviewSessionDTO> getSession(@PathVariable String sessionId) {
        InterviewSessionDTO session = sessionService.getSession(sessionId);
        return Result.success(session);
    }
    
    /**
     * 获取当前问题
     */
    @GetMapping("/api/interview/sessions/{sessionId}/question")
    public Result<Map<String, Object>> getCurrentQuestion(@PathVariable String sessionId) {
        return Result.success(sessionService.getCurrentQuestionResponse(sessionId));
    }
    
   /**
     * 提交答案
     */
    @PostMapping("/api/interview/sessions/{sessionId}/answers")
    @RateLimit(dimensions = {RateLimit.Dimension.GLOBAL}, count = 10)
    public Result<SubmitAnswerResponse> submitAnswer(
            @PathVariable String sessionId,
            @RequestBody Map<String, Object> body) {
        Integer questionIndex = (Integer) body.get("questionIndex");
        String answer = (String) body.get("answer");
        Integer currentRound = (Integer) body.getOrDefault("currentRound", 0);
        
        // 【新增】尝试从前端 JSON 获取声学特征（纯文本时为 null，不影响）
        String acousticFeature = (String) body.get("acousticFeature"); 
        
        log.info("提交答案: 会话{}, 问题{}, 轮次{}", sessionId, questionIndex, currentRound);
        
        // 【修改】构造函数多加一个 acousticFeature 参数
        SubmitAnswerRequest request = new SubmitAnswerRequest(sessionId, questionIndex, answer, acousticFeature);
        SubmitAnswerResponse response = sessionService.submitAnswer(request, currentRound); 
        return Result.success(response);
    }
    
    /**
     * 生成面试报告
     */
    @GetMapping("/api/interview/sessions/{sessionId}/report")
    public Result<InterviewReportDTO> getReport(@PathVariable String sessionId) {
        log.info("生成面试报告: {}", sessionId);
        InterviewReportDTO report = sessionService.generateReport(sessionId);
        return Result.success(report);
    }
    
    /**
     * 查找未完成的面试会话
     * GET /api/interview/sessions/unfinished/{resumeId}
     */
    @GetMapping("/api/interview/sessions/unfinished/{resumeId}")
    public Result<InterviewSessionDTO> findUnfinishedSession(@PathVariable Long resumeId) {
        return Result.success(sessionService.findUnfinishedSessionOrThrow(resumeId));
    }
    
    /**
     * 暂存答案（不进入下一题）
     */
    @PutMapping("/api/interview/sessions/{sessionId}/answers")
    public Result<Void> saveAnswer(
            @PathVariable String sessionId,
            @RequestBody Map<String, Object> body) {
        Integer questionIndex = (Integer) body.get("questionIndex");
        String answer = (String) body.get("answer");
        
        // 【新增】
        String acousticFeature = (String) body.get("acousticFeature");
        
        log.info("暂存答案: 会话{}, 问题{}", sessionId, questionIndex);
        
        // 【修改】
        SubmitAnswerRequest request = new SubmitAnswerRequest(sessionId, questionIndex, answer, acousticFeature);
        sessionService.saveAnswer(request);
        return Result.success(null);
    }
    /**
     * 提前交卷
     */
    @PostMapping("/api/interview/sessions/{sessionId}/complete")
    public Result<Void> completeInterview(@PathVariable String sessionId) {
        log.info("提前交卷: {}", sessionId);
        sessionService.completeInterview(sessionId);
        return Result.success(null);
    }
    
    /**
     * 获取面试会话详情
     * GET /api/interview/sessions/{sessionId}/details
     */
    @GetMapping("/api/interview/sessions/{sessionId}/details")
    public Result<InterviewDetailDTO> getInterviewDetail(@PathVariable String sessionId) {
        InterviewDetailDTO detail = historyService.getInterviewDetail(sessionId);
        return Result.success(detail);
    }
    
    /**
     * 导出面试报告为PDF
     */
    @GetMapping("/api/interview/sessions/{sessionId}/export")
    public ResponseEntity<byte[]> exportInterviewPdf(@PathVariable String sessionId) {
        try {
            byte[] pdfBytes = historyService.exportInterviewPdf(sessionId);
            String filename = URLEncoder.encode("模拟面试报告_" + sessionId + ".pdf", 
                StandardCharsets.UTF_8);
            
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + filename)
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdfBytes);
        } catch (Exception e) {
            log.error("导出PDF失败", e);
            return ResponseEntity.internalServerError().build();
        }
    }
    
    /**
     * 删除面试会话
     */
    @DeleteMapping("/api/interview/sessions/{sessionId}")
    public Result<Void> deleteInterview(@PathVariable String sessionId) {
        log.info("删除面试会话: {}", sessionId);
        persistenceService.deleteSessionBySessionId(sessionId);
        return Result.success(null);
    }
    // =================================================================
    // 【新增】以下为语音转文字与特征提取模块
    // =================================================================

    // 【新增】注入刚刚写好的 ASR 服务
    // 注意：如果你是在现有的 Controller 里加这行，请确保类上有 @RequiredArgsConstructor，
    // 或者在原有的依赖注入里加上它。由于我们不好改你顶部的代码，建议你手动在顶部加上：
    // private final interview.guide.modules.interview.service.QwenAsrService qwenAsrService;

    /**
     * 【新增接口】处理前端上传的录音文件，同步返回识别文本和软实力特征
     */
  /**
     * 【新增接口】处理前端上传的录音文件，同步返回识别文本和软实力特征
     */
    @PostMapping(value = "/api/interview/audio/recognize", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<Map<String, String>> recognizeAudio(@RequestPart("file") org.springframework.web.multipart.MultipartFile file) {
        log.info("接收到语音识别请求，文件大小: {} bytes", file.getSize());
        
        // 1. 调用 ASR 服务处理真实语音
        QwenAsrService.AsrResult result = qwenAsrService.recognizeAndExtractFeatures(file);
        
        // 2. 组装真实的返回结果
        Map<String, String> responseData = Map.of(
            "text", result.text(), 
            "acousticFeature", result.acousticFeatureJson()
        );
        
        return Result.success(responseData);

    }
}
