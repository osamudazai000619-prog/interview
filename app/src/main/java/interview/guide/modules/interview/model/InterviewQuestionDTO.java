package interview.guide.modules.interview.model; // 注意保持你的包名

/**
 * 面试问题DTO
 */
public record InterviewQuestionDTO(
    int questionIndex,
    String question,
    QuestionType type,
    String category,      // 问题类别：项目经历、Java基础、集合、并发、MySQL、Redis、Spring、SpringBoot
    String userAnswer,    // 用户回答
    Integer score,        // 单题得分 (0-100)
    String feedback,      // 单题反馈
    boolean isFollowUp,   // 是否为追问
    Integer parentQuestionIndex, // 追问关联的主问题索引
    String acousticFeature // 【新增】用户的声学特征 JSON 字符串
) {
    public enum QuestionType {
        PROJECT, JAVA_BASIC, JAVA_COLLECTION, JAVA_CONCURRENT, MYSQL, REDIS, SPRING, SPRING_BOOT
    }
    
    /**
     * 【原有方法不变】创建新问题（未回答状态）
     */
    public static InterviewQuestionDTO create(int index, String question, QuestionType type, String category) {
        // 新增的字段默认传 null
        return new InterviewQuestionDTO(index, question, type, category, null, null, null, false, null, null);
    }

    /**
     * 【原有方法不变】创建新问题（支持追问标记）
     */
    public static InterviewQuestionDTO create(
            int index, String question, QuestionType type, String category,
            boolean isFollowUp, Integer parentQuestionIndex) {
        // 新增的字段默认传 null
        return new InterviewQuestionDTO(index, question, type, category, null, null, null, isFollowUp, parentQuestionIndex, null);
    }
    
    /**
     * 【原有方法微调】添加用户回答 (支持传入声学特征)
     */
    public InterviewQuestionDTO withAnswer(String answer, String acousticFeature) {
        return new InterviewQuestionDTO(
            questionIndex, question, type, category, answer, score, feedback, isFollowUp, parentQuestionIndex, acousticFeature);
    }
    
    /**
     * 【向下兼容】为了不破坏组员写的代码，保留原来的 withAnswer 方法
     */
    public InterviewQuestionDTO withAnswer(String answer) {
        return new InterviewQuestionDTO(
            questionIndex, question, type, category, answer, score, feedback, isFollowUp, parentQuestionIndex, this.acousticFeature);
    }
    
    /**
     * 添加评分和反馈
     */
    public InterviewQuestionDTO withEvaluation(int score, String feedback) {
        return new InterviewQuestionDTO(
            questionIndex, question, type, category, userAnswer, score, feedback, isFollowUp, parentQuestionIndex, acousticFeature);
    }
}