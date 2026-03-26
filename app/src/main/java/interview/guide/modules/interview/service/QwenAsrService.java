package interview.guide.modules.interview.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import interview.guide.common.exception.BusinessException;
import interview.guide.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 【全新文件】通义千问 ASR 语音识别与声学特征提取服务
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QwenAsrService {

    private final RestTemplate restTemplate; // 请确保你的项目里有配置 RestTemplate 的 Bean
    private final ObjectMapper objectMapper;

    @Value("${aliyun.dashscope.api-key:your_api_key_here}")
    private String apiKey;

    // 通义千问 ASR API 地址 (根据官方文档可能需要微调)
    private static final String QWEN_ASR_URL = "https://dashscope.aliyuncs.com/api/v1/services/audio/asr/transcription";

    // 用于返回给前端的聚合对象
    public record AsrResult(String text, String acousticFeatureJson) {}

    /**
     * 处理上传的录音文件，返回识别文本和特征
     */
    public AsrResult recognizeAndExtractFeatures(MultipartFile audioFile) {
        try {
            // 1. 组装发给阿里云的 HTTP 请求
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.MULTIPART_FORM_DATA);
            headers.setBearerAuth(apiKey);
            headers.set("X-DashScope-Async", "false"); // 强制要求同步返回

            MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
            body.add("model", "qwen3-asr-flash"); // 指定我们选中的极速模型
            // 开启 word 级别的时间戳和情绪识别
            body.add("parameters", "{\"enable_words\":true, \"enable_emotion\":true}"); 
            
            // 包装 MultipartFile
            ByteArrayResource fileAsResource = new ByteArrayResource(audioFile.getBytes()) {
                @Override
                public String getFilename() {
                    return audioFile.getOriginalFilename();
                }
            };
            body.add("audio", fileAsResource);

            HttpEntity<MultiValueMap<String, Object>> requestEntity = new HttpEntity<>(body, headers);

            // 2. 发起请求
            log.info("开始调用 Qwen ASR 模型...");
            String responseStr = restTemplate.postForObject(QWEN_ASR_URL, requestEntity, String.class);
            
            // 3. 解析结果并提取声学特征 (Acoustic Features)
            return parseAndExtract(responseStr);

        } catch (Exception e) {
            log.error("语音识别调用失败", e);
            throw new BusinessException(ErrorCode.AI_SERVICE_ERROR, "语音识别失败，请重试");
        }
    }

    /**
     * 【核心算法】将冗长的时间戳转化为精简的“软实力特征”
     */
    private AsrResult parseAndExtract(String jsonResponse) throws Exception {
        JsonNode root = objectMapper.readTree(jsonResponse);
        JsonNode output = root.path("output");
        
        String fullText = output.path("text").asText();
        String mainEmotion = output.path("emotion").asText("neutral");
        JsonNode words = output.path("words");

        int fillerCount = 0; // 语气词次数
        int longPauseCount = 0; // 长停顿次数
        int lastEndTime = 0;

        // 常见的紧张语气词
        List<String> fillerWords = List.of("呃", "啊", "那个", "然后", "就是", "嗯");

        if (words.isArray()) {
            for (JsonNode wordNode : words) {
                String wordText = wordNode.path("text").asText();
                int beginTime = wordNode.path("begin_time").asInt();
                int endTime = wordNode.path("end_time").asInt();

                // 统计语气词
                if (fillerWords.stream().anyMatch(wordText::contains)) {
                    fillerCount++;
                }

                // 统计长停顿 (当前词的开始时间 - 上一个词的结束时间 > 2000毫秒)
                if (lastEndTime > 0 && (beginTime - lastEndTime) > 2000) {
                    longPauseCount++;
                }
                lastEndTime = endTime;
            }
        }

        // 组装精简后的特征 JSON
        String featureJson = String.format(
            "{\"emotion\":\"%s\", \"fillerCount\":%d, \"longPauseCount\":%d}", 
            mainEmotion, fillerCount, longPauseCount
        );
        
        log.info("特征提取完毕: {}", featureJson);
        return new AsrResult(fullText, featureJson);
    }
}