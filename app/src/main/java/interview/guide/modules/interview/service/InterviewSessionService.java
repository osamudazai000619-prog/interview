package interview.guide.modules.interview.service;

import interview.guide.common.exception.BusinessException;
import interview.guide.common.exception.ErrorCode;
import interview.guide.common.model.AsyncTaskStatus;
import interview.guide.infrastructure.redis.InterviewSessionCache;
import interview.guide.infrastructure.redis.InterviewSessionCache.CachedSession;
import interview.guide.modules.interview.listener.EvaluateStreamProducer;
import interview.guide.modules.interview.model.*;
import interview.guide.modules.interview.model.InterviewSessionDTO.SessionStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import interview.guide.modules.interview.model.InterviewQuestionDTO.QuestionType;
import org.springframework.beans.factory.annotation.Value;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 面试会话管理服务
 * 管理面试会话的生命周期，使用 Redis 缓存会话状态
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InterviewSessionService {

    private final InterviewQuestionService questionService;
    private final AnswerEvaluationService evaluationService;
    private final InterviewPersistenceService persistenceService;
    private final InterviewSessionCache sessionCache;
    private final ObjectMapper objectMapper;
    private final EvaluateStreamProducer evaluateStreamProducer;


    @Value("${app.interview.max-follow-up-rounds:3}")
    private int maxFollowUpRounds;

    @Value("${app.interview.max-total-rounds:20}")
    private int maxTotalRounds;

    private static final int MAX_HISTORY_SIZE = 15;

    /**
     * 创建新的面试会话
     */
    public InterviewSessionDTO createSession(CreateInterviewRequest request) {
        if (request.resumeId() != null && !Boolean.TRUE.equals(request.forceCreate())) {
            Optional<InterviewSessionDTO> unfinishedOpt = findUnfinishedSession(request.resumeId());
            if (unfinishedOpt.isPresent()) {
                log.info("检测到未完成的面试会话，返回现有会话: resumeId={}, sessionId={}",
                        request.resumeId(), unfinishedOpt.get().sessionId());
                return unfinishedOpt.get();
            }
        }

        String sessionId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);

        log.info("创建新面试会话: {}, 题目数量: {}, resumeId: {}",
                sessionId, request.questionCount(), request.resumeId());

        List<String> historicalQuestions = null;
        if (request.resumeId() != null) {
            historicalQuestions = persistenceService.getHistoricalQuestionsByResumeId(request.resumeId());
        }

        List<InterviewQuestionDTO> questions = questionService.generateQuestions(
                request.resumeText(),
                request.questionCount(),
                historicalQuestions
        );

        sessionCache.saveSession(
                sessionId,
                request.resumeText(),
                request.resumeId(),
                questions,
                0,
                SessionStatus.CREATED
        );

        if (request.resumeId() != null) {
            try {
                persistenceService.saveSession(sessionId, request.resumeId(),
                        questions.size(), questions);
            } catch (Exception e) {
                log.warn("保存面试会话到数据库失败: {}", e.getMessage());
            }
        }

        return new InterviewSessionDTO(
                sessionId,
                request.resumeText(),
                questions.size(),
                0,
                questions,
                SessionStatus.CREATED
        );
    }

    public InterviewSessionDTO getSession(String sessionId) {
        Optional<CachedSession> cachedOpt = sessionCache.getSession(sessionId);
        if (cachedOpt.isPresent()) {
            return toDTO(cachedOpt.get());
        }

        CachedSession restoredSession = restoreSessionFromDatabase(sessionId);
        if (restoredSession == null) {
            throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        }

        return toDTO(restoredSession);
    }

    public Optional<InterviewSessionDTO> findUnfinishedSession(Long resumeId) {
        try {
            Optional<String> cachedSessionIdOpt = sessionCache.findUnfinishedSessionId(resumeId);
            if (cachedSessionIdOpt.isPresent()) {
                String sessionId = cachedSessionIdOpt.get();
                Optional<CachedSession> cachedOpt = sessionCache.getSession(sessionId);
                if (cachedOpt.isPresent()) {
                    log.debug("从 Redis 缓存找到未完成会话: resumeId={}, sessionId={}", resumeId, sessionId);
                    return Optional.of(toDTO(cachedOpt.get()));
                }
            }

            Optional<InterviewSessionEntity> entityOpt = persistenceService.findUnfinishedSession(resumeId);
            if (entityOpt.isEmpty()) {
                return Optional.empty();
            }

            InterviewSessionEntity entity = entityOpt.get();
            CachedSession restoredSession = restoreSessionFromEntity(entity);
            if (restoredSession != null) {
                return Optional.of(toDTO(restoredSession));
            }
        } catch (Exception e) {
            log.error("恢复未完成会话失败: {}", e.getMessage(), e);
        }
        return Optional.empty();
    }

    public InterviewSessionDTO findUnfinishedSessionOrThrow(Long resumeId) {
        return findUnfinishedSession(resumeId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND, "未找到未完成的面试会话"));
    }

    private CachedSession restoreSessionFromDatabase(String sessionId) {
        try {
            Optional<InterviewSessionEntity> entityOpt = persistenceService.findBySessionId(sessionId);
            return entityOpt.map(this::restoreSessionFromEntity).orElse(null);
        } catch (Exception e) {
            log.error("从数据库恢复会话失败: {}", e.getMessage(), e);
            return null;
        }
    }

    private CachedSession restoreSessionFromEntity(InterviewSessionEntity entity) {
        try {
            List<InterviewQuestionDTO> questions = objectMapper.readValue(
                    entity.getQuestionsJson(),
                    new TypeReference<>() {}
            );

            List<InterviewAnswerEntity> answers = persistenceService.findAnswersBySessionId(entity.getSessionId());
            for (InterviewAnswerEntity answer : answers) {
                int index = answer.getQuestionIndex();
                if (index >= 0 && index < questions.size()) {
                    InterviewQuestionDTO question = questions.get(index);
                    questions.set(index, question.withAnswer(answer.getUserAnswer()));
                }
            }

            SessionStatus status = convertStatus(entity.getStatus());

            sessionCache.saveSession(
                    entity.getSessionId(),
                    entity.getResume().getResumeText(),
                    entity.getResume().getId(),
                    questions,
                    entity.getCurrentQuestionIndex(),
                    status
            );

            log.info("从数据库恢复会话到 Redis: sessionId={}, currentIndex={}, status={}",
                    entity.getSessionId(), entity.getCurrentQuestionIndex(), entity.getStatus());

            return sessionCache.getSession(entity.getSessionId()).orElse(null);
        } catch (Exception e) {
            log.error("恢复会话失败: {}", e.getMessage(), e);
            return null;
        }
    }

    private SessionStatus convertStatus(InterviewSessionEntity.SessionStatus status) {
        return switch (status) {
            case CREATED -> SessionStatus.CREATED;
            case IN_PROGRESS -> SessionStatus.IN_PROGRESS;
            case COMPLETED -> SessionStatus.COMPLETED;
            case EVALUATED -> SessionStatus.EVALUATED;
        };
    }

    public Map<String, Object> getCurrentQuestionResponse(String sessionId) {
        InterviewQuestionDTO question = getCurrentQuestion(sessionId);
        if (question == null) {
            return Map.of(
                    "completed", true,
                    "message", "所有问题已回答完毕"
            );
        }
        return Map.of(
                "completed", false,
                "question", question
        );
    }

    public InterviewQuestionDTO getCurrentQuestion(String sessionId) {
        CachedSession session = getOrRestoreSession(sessionId);
        List<InterviewQuestionDTO> questions = session.getQuestions(objectMapper);

        if (session.getCurrentIndex() >= questions.size()) {
            return null;
        }

        if (session.getStatus() == SessionStatus.CREATED) {
            session.setStatus(SessionStatus.IN_PROGRESS);
            sessionCache.updateSessionStatus(sessionId, SessionStatus.IN_PROGRESS);

            try {
                persistenceService.updateSessionStatus(sessionId,
                        InterviewSessionEntity.SessionStatus.IN_PROGRESS);
            } catch (Exception e) {
                log.warn("更新会话状态失败: {}", e.getMessage());
            }
        }

        return questions.get(session.getCurrentIndex());
    }


    private String extractQuestion(String aiResponse) {
        return aiResponse;
    }

    private String extractTopic(String question) {
        if (question.contains("Redis")) return "Redis";
        if (question.contains("线程") || question.contains("并发")) return "Java并发";
        if (question.contains("索引") || question.contains("SQL")) return "MySQL";
        if (question.contains("项目")) return "项目经验";
        if (question.contains("Spring")) return "Spring";
        return "技术基础";
    }

    private boolean isInterviewEnd(String aiResponse) {
        return aiResponse != null && aiResponse.contains("[结束]：");
    }

    private String extractEndSummary(String aiResponse) {
        if (!isInterviewEnd(aiResponse)) return null;
        int start = aiResponse.indexOf("[结束]：") + 4;
        return aiResponse.substring(start).trim();
    }

    public SubmitAnswerResponse submitAnswer(SubmitAnswerRequest request, Integer currentRound) {
        CachedSession session = getOrRestoreSession(request.sessionId());

        // 1. 检查总轮数限制
        if (currentRound >= maxTotalRounds) {
            log.info("会话 {} 已达到总轮数上限 {}，结束面试", request.sessionId(), maxTotalRounds);
            completeInterview(request.sessionId());
            return new SubmitAnswerResponse(false, null, currentRound, -1);
        }

        recordChatHistory(session, "user", request.answer(), currentRound);

        // 获取当前话题的追问深度
        String currentTopic = session.getCurrentTopic();
        int topicDepth = session.getTopicDepth() != null ? session.getTopicDepth() : 0;

        // 2. 如果话题深度已达到上限，强制切换话题
        if (topicDepth >= maxFollowUpRounds) {
            currentTopic = null;  // 让 AI 切换话题
            session.setTopicDepth(0);
        }

        // 调用 AI 生成回应
        String aiResponse = questionService.generateFollowUp(
                session.getResumeText(),
                session.getChatHistory(),
                request.answer(),
                currentRound,
                topicDepth,
                currentTopic,
                maxTotalRounds  // 新增
        );

        // 检查 AI 是否主动结束
        if (isInterviewEnd(aiResponse)) {
            String summary = extractEndSummary(aiResponse);
            if (summary != null) {
                recordChatHistory(session, "ai_summary", summary, currentRound);
            }
            completeInterview(request.sessionId());
            return new SubmitAnswerResponse(false, null, currentRound + 1, -1);
        }

        // 判断 AI 是否切换了话题（简化：从问题中提取话题）
        String newTopic = extractTopic(aiResponse);
        boolean isSameTopic = newTopic.equals(currentTopic);

        if (isSameTopic) {
            // 同一话题，深度+1
            session.setTopicDepth(topicDepth + 1);
        } else {
            // 切换话题，重置深度
            session.setTopicDepth(1);
        }
        session.setCurrentTopic(newTopic);

        // 正常继续
        recordChatHistory(session, "ai_question", aiResponse, currentRound);
        sessionCache.updateCurrentRound(request.sessionId(), currentRound + 1);
        sessionCache.updateChatHistory(request.sessionId(), session.getChatHistory());
        sessionCache.updateTopicDepth(request.sessionId(), session.getTopicDepth());
        sessionCache.updateCurrentTopic(request.sessionId(), session.getCurrentTopic());

        InterviewQuestionDTO dynamicQuestion = InterviewQuestionDTO.create(
                currentRound,
                aiResponse,
                QuestionType.JAVA_BASIC,
                newTopic,
                false,
                null
        );

        log.info("会话 {} 动态生成追问: 总轮次{}/{}, 话题{}, 深度{}/{}",
                request.sessionId(), currentRound + 1, maxTotalRounds,
                newTopic, session.getTopicDepth(), maxFollowUpRounds);

        return new SubmitAnswerResponse(true, dynamicQuestion, currentRound + 1, -1);
    }

    public void saveAnswer(SubmitAnswerRequest request) {
        CachedSession session = getOrRestoreSession(request.sessionId());
        List<InterviewQuestionDTO> questions = session.getQuestions(objectMapper);

        int index = request.questionIndex();
        if (index < 0 || index >= questions.size()) {
            throw new BusinessException(ErrorCode.INTERVIEW_QUESTION_NOT_FOUND, "无效的问题索引: " + index);
        }

        InterviewQuestionDTO question = questions.get(index);
        InterviewQuestionDTO answeredQuestion = question.withAnswer(request.answer());
        questions.set(index, answeredQuestion);

        sessionCache.updateQuestions(request.sessionId(), questions);

        if (session.getStatus() == SessionStatus.CREATED) {
            sessionCache.updateSessionStatus(request.sessionId(), SessionStatus.IN_PROGRESS);
        }

        try {
            persistenceService.saveAnswer(
                    request.sessionId(), index,
                    question.question(), question.category(),
                    request.answer(), 0, null
            );
            persistenceService.updateSessionStatus(request.sessionId(),
                    InterviewSessionEntity.SessionStatus.IN_PROGRESS);
        } catch (Exception e) {
            log.warn("暂存答案到数据库失败: {}", e.getMessage());
        }

        log.info("会话 {} 暂存答案: 问题{}", request.sessionId(), index);
    }

    public void completeInterview(String sessionId) {
        CachedSession session = getOrRestoreSession(sessionId);

        if (session.getStatus() == SessionStatus.COMPLETED || session.getStatus() == SessionStatus.EVALUATED) {
            throw new BusinessException(ErrorCode.INTERVIEW_ALREADY_COMPLETED);
        }

        sessionCache.updateSessionStatus(sessionId, SessionStatus.COMPLETED);

        try {
            persistenceService.updateSessionStatus(sessionId,
                    InterviewSessionEntity.SessionStatus.COMPLETED);
            persistenceService.updateEvaluateStatus(sessionId, AsyncTaskStatus.PENDING, null);
        } catch (Exception e) {
            log.warn("更新会话状态失败: {}", e.getMessage());
        }

        evaluateStreamProducer.sendEvaluateTask(sessionId);

        log.info("会话 {} 提前交卷，评估任务已入队", sessionId);
    }

    private CachedSession getOrRestoreSession(String sessionId) {
        Optional<CachedSession> cachedOpt = sessionCache.getSession(sessionId);
        if (cachedOpt.isPresent()) {
            sessionCache.refreshSessionTTL(sessionId);
            return cachedOpt.get();
        }

        CachedSession restoredSession = restoreSessionFromDatabase(sessionId);
        if (restoredSession == null) {
            throw new BusinessException(ErrorCode.INTERVIEW_SESSION_NOT_FOUND);
        }

        return restoredSession;
    }

    public InterviewReportDTO generateReport(String sessionId) {
        CachedSession session = getOrRestoreSession(sessionId);

        if (session.getStatus() != SessionStatus.COMPLETED && session.getStatus() != SessionStatus.EVALUATED) {
            throw new BusinessException(ErrorCode.INTERVIEW_NOT_COMPLETED, "面试尚未完成，无法生成报告");
        }

        log.info("生成面试报告: {}", sessionId);

        List<InterviewQuestionDTO> questions = session.getQuestions(objectMapper);

        InterviewReportDTO report = evaluationService.evaluateInterview(
                sessionId,
                session.getResumeText(),
                questions
        );

        sessionCache.updateSessionStatus(sessionId, SessionStatus.EVALUATED);

        try {
            persistenceService.saveReport(sessionId, report);
        } catch (Exception e) {
            log.warn("保存报告到数据库失败: {}", e.getMessage());
        }

        return report;
    }

    private InterviewSessionDTO toDTO(CachedSession session) {
        List<InterviewQuestionDTO> questions = session.getQuestions(objectMapper);
        return new InterviewSessionDTO(
                session.getSessionId(),
                session.getResumeText(),
                questions.size(),
                session.getCurrentIndex(),
                questions,
                session.getStatus()
        );
    }

    private void recordChatHistory(CachedSession session, String role, String content, Integer round) {
        String chatHistory = session.getChatHistory();
        if (chatHistory == null) {
            chatHistory = "[]";
        }

        String newEntry = String.format(
                "{\"role\":\"%s\",\"content\":\"%s\",\"round\":%d,\"timestamp\":%d}",
                role, escapeJson(content), round, System.currentTimeMillis()
        );

        String newHistory = chatHistory.substring(0, chatHistory.length() - 1);
        if (newHistory.equals("[")) {
            newHistory = newHistory + newEntry;
        } else {
            newHistory = newHistory + "," + newEntry;
        }
        newHistory = newHistory + "]";

        // 截断历史，只保留最近 MAX_HISTORY_SIZE 条
        session.setChatHistory(truncateHistory(newHistory, MAX_HISTORY_SIZE));
    }

    private String escapeJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t");
    }

    private String truncateHistory(String historyJson, int maxSize) {
        try {
            // 使用 tools.jackson 解析
            tools.jackson.databind.JsonNode root = objectMapper.readTree(historyJson);
            if (root.isArray() && root.size() > maxSize) {
                tools.jackson.databind.node.ArrayNode trimmed = objectMapper.createArrayNode();
                for (int i = root.size() - maxSize; i < root.size(); i++) {
                    trimmed.add(root.get(i));
                }
                return objectMapper.writeValueAsString(trimmed);
            }
        } catch (Exception e) {
            log.warn("截断历史失败", e);
        }
        return historyJson;
    }
}