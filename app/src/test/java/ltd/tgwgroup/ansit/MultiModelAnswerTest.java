package ltd.tgwgroup.ansit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class MultiModelAnswerTest {
    private static String reply(String text) throws Exception { return LlmSearchTest.reply(text); }

    /** 按请求体中的模型名分发到不同假响应，模拟多个模型。 */
    private static final class Router extends Dispatcher {
        interface Handler { MockResponse handle(String model, JSONObject body) throws Exception; }
        private final Handler handler;
        Router(Handler handler) { this.handler = handler; }
        @Override public MockResponse dispatch(RecordedRequest request) {
            try {
                JSONObject body = new JSONObject(request.getBody().readUtf8());
                return handler.handle(body.optString("model"), body);
            } catch (Exception failure) { return new MockResponse().setResponseCode(500); }
        }
    }

    private static ModelPool pool(List<ModelPool.Provider> providers) throws Exception { return new ModelPool(providers); }

    /** 每个模型按 (名称, 作答, 裁判, 多模态) 四元组描述。 */
    private static ModelPool.Provider provider(String id, String name, String address, String key, Object... models) throws Exception {
        List<ModelPool.Model> list = new ArrayList<>();
        for (int i = 0; i < models.length; i += 4)
            list.add(new ModelPool.Model((String)models[i], (Boolean)models[i + 1], (Boolean)models[i + 2], (Boolean)models[i + 3]));
        return new ModelPool.Provider(id, "custom", name, address, key, list);
    }

    private static String run(LlmCall parent, ModelPool pool, String base64Png) throws Exception {
        return MultiModelAnswer.answer(parent, pool, SearchConfig.disabled(), base64Png,
            Collections.emptyList(), Collections.emptyList(), AnswerPromptConfig.DEFAULT);
    }

    private static boolean containsImage(JSONObject request) {
        return request.toString().contains("image_url");
    }

    @Test public void singleMultimodalModelKeepsUpstreamBehaviourWithoutFooterOrJudge() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setBody(reply("单模型答案")));
            server.start();
            ModelPool pool = pool(List.of(provider("p1", "P1", server.url("/v1").toString(), "k1",
                "vision-a", true, true, true)));
            assertEquals("单模型答案", run(new LlmCall(), pool, "frame"));
            assertEquals(1, server.getRequestCount());
        }
    }

    @Test public void multipleModelsWithIdenticalAnswersSkipJudgeAndReturnSharedAnswer() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Router((model, body) -> new MockResponse().setBody(reply("42"))));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(
                provider("p1", "P1", url, "k1", "m-a", true, false, true, "m-b", true, false, true, "m-j", false, true, true)));
            String answer = run(new LlmCall(), pool, "frame");
            assertTrue(answer.startsWith("42"));
            assertTrue(answer.contains("成功 2/2"));
            assertTrue(answer.contains("2 个模型答案一致"));
            assertEquals(2, server.getRequestCount());
        }
    }

    @Test public void disagreeingModelsAreSentToJudgeWithAnonymousCandidates() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Router((model, body) -> switch (model) {
                case "m-a" -> new MockResponse().setBody(reply("答案 A"));
                case "m-b" -> new MockResponse().setBody(reply("答案 B"));
                default -> {
                    String serialized = body.toString();
                    assertTrue(serialized.contains("候选答案 1"));
                    assertTrue(serialized.contains("候选答案 2"));
                    assertTrue(containsImage(body));
                    assertFalse(body.has("tools"));
                    yield new MockResponse().setBody(reply("最终判定：A"));
                }
            }));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "m-a", true, false, true, "m-b", true, false, true, "m-j", false, true, true)));
            String answer = run(new LlmCall(), pool, "frame");
            assertTrue(answer.startsWith("最终判定：A"));
            assertTrue(answer.contains("1 个裁判模型完成汇总"));
            assertEquals(3, server.getRequestCount());
        }
    }

    @Test public void failedModelIsIgnoredAndNamedInFooter() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Router((model, body) -> switch (model) {
                case "m-a" -> new MockResponse().setBody(reply("可用答案"));
                default -> new MockResponse().setResponseCode(401).setBody("bad key");
            }));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "m-a", true, false, true, "m-b", true, false, true, "m-j", false, true, true)));
            String answer = run(new LlmCall(), pool, "frame");
            assertTrue(answer.startsWith("可用答案"));
            assertTrue(answer.contains("成功 1/2"));
            assertTrue(answer.contains("请求失败：P1 / m-b"));
            assertTrue(answer.contains("401"));
            assertEquals(2, server.getRequestCount());
        }
    }

    @Test public void allModelsFailingSurfacesAFailure() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Router((model, body) -> new MockResponse().setResponseCode(500)));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "m-a", true, false, true, "m-b", true, false, true, "m-j", false, true, true)));
            LlmCall.Failure failure = assertThrows(LlmCall.Failure.class, () -> run(new LlmCall(), pool, "frame"));
            assertTrue(failure.getMessage().contains("所有模型均请求失败"));
        }
    }

    @Test public void multipleJudgesUseMajorityVote() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Router((model, body) -> switch (model) {
                case "m-a" -> new MockResponse().setBody(reply("候选甲"));
                case "m-b" -> new MockResponse().setBody(reply("候选乙"));
                case "j-1" -> new MockResponse().setBody(reply("判定 X"));
                case "j-2" -> new MockResponse().setBody(reply("判定 Y"));
                case "j-3" -> new MockResponse().setBody(reply("判定 X"));
                default -> new MockResponse().setResponseCode(500);
            }));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "m-a", true, false, true, "m-b", true, false, true,
                "j-1", false, true, true, "j-2", false, true, true, "j-3", false, true, true)));
            String answer = run(new LlmCall(), pool, "frame");
            assertTrue(answer.startsWith("判定 X"));
            assertTrue(answer.contains("3 个裁判中 2 个结果一致"));
        }
    }

    @Test public void judgeFailureFallsBackToMostCentralCandidate() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Router((model, body) -> switch (model) {
                case "m-a" -> new MockResponse().setBody(reply("答案：42（甲）"));
                case "m-b" -> new MockResponse().setBody(reply("答案：42（乙）"));
                case "m-c" -> new MockResponse().setBody(reply("完全无关的内容"));
                default -> new MockResponse().setResponseCode(503);
            }));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "m-a", true, false, true, "m-b", true, false, true, "m-c", true, false, true, "judge-x", false, true, true)));
            String answer = run(new LlmCall(), pool, "frame");
            assertTrue(answer.contains("裁判模型均请求失败"));
            assertTrue(answer.startsWith("答案：42"));
        }
    }

    @Test public void validationRequiresJudgeOnlyWhenSeveralModelsAnswer() throws Exception {
        ModelPool single = pool(List.of(provider("p1", "P1", "https://example.com/v1", "k1",
            "m-a", true, false, true)));
        single.validateForUse();
        ModelPool multi = pool(List.of(provider("p1", "P1", "https://example.com/v1", "k1",
            "m-a", true, false, true, "m-b", true, false, true)));
        ModelPool.Invalid invalid = assertThrows(ModelPool.Invalid.class, multi::validateForUse);
        assertTrue(invalid.getMessage().contains("裁判模型"));
    }

    @Test public void pureTextAnswerModelRequiresAMultimodalModelForRecognition() throws Exception {
        ModelPool onlyText = pool(List.of(provider("p1", "P1", "https://example.com/v1", "k1",
            "text-a", true, true, false)));
        ModelPool.Invalid invalid = assertThrows(ModelPool.Invalid.class, onlyText::validateForUse);
        assertTrue(invalid.getMessage().contains("多模态"));

        ModelPool withVision = pool(List.of(provider("p1", "P1", "https://example.com/v1", "k1",
            "vision-a", false, false, true, "text-a", true, true, false)));
        withVision.validateForUse();
    }

    @Test public void poolRoundTripsThroughJsonAndMigratesLegacyFile() throws Exception {
        ModelPool original = pool(List.of(
            provider("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "sk-1", "deepseek-chat", true, true, true),
            provider("qwen", "通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "sk-2",
                "qwen-vl-max", true, false, true, "qwen-plus", false, true, false)));
        ModelPool withRecognition = original.withRecognition("qwen", "qwen-vl-max");
        java.io.File file = java.nio.file.Files.createTempFile("pool", ".json").toFile();
        java.nio.file.Files.write(file.toPath(), withRecognition.json().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ModelPool restored = ModelPool.read(file);
        assertEquals(2, restored.providers.size());
        assertEquals(3, restored.entries().size());
        assertEquals(2, restored.enabledEntries().size());
        assertEquals(2, restored.judgeEntries().size());
        assertEquals("qwen", restored.recognitionProviderId());
        assertEquals("qwen-vl-max", restored.recognitionModel());
        assertTrue(restored.hasMultimodal());
        assertTrue(file.delete());

        ModelPool legacy = ModelPool.fromLegacy(new ApiConfig("https://example.com/v1", "sk-old", "old-model"));
        assertEquals(1, legacy.enabledEntries().size());
        assertTrue(legacy.enabledEntries().get(0).multimodal);
        assertEquals("old-model", legacy.enabledEntries().get(0).model);
        assertEquals("old-model", legacy.recognitionModel());
    }

    @Test public void modelCatalogFetchesSortsAndDetectsTypes() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            JSONArray data = new JSONArray()
                .put(new JSONObject().put("id", "vision-b"))
                .put(new JSONObject().put("id", "text-a"))
                .put(new JSONObject().put("id", "arch-vision").put("architecture",
                    new JSONObject().put("input_modalities", new JSONArray().put("text").put("image"))))
                .put(new JSONObject().put("id", "arch-text").put("architecture",
                    new JSONObject().put("input_modalities", new JSONArray().put("text"))))
                .put(new JSONObject().put("id", "cap-vision").put("capabilities", new JSONObject().put("vision", true)));
            server.enqueue(new MockResponse().setBody(new JSONObject().put("data", data).toString()));
            server.start();
            List<ModelCatalog.CloudModel> models = ModelCatalog.fetchModels(new LlmCall(), server.url("/v1").toString(), "sk-test");
            assertEquals(List.of("arch-text", "arch-vision", "cap-vision", "text-a", "vision-b"),
                models.stream().map(m -> m.id).toList());
            assertEquals(Boolean.TRUE, models.get(1).multimodal);
            assertEquals(Boolean.FALSE, models.get(0).multimodal);
            assertEquals(Boolean.TRUE, models.get(2).multimodal);
            assertNull(models.get(3).multimodal);
            assertEquals("/v1/models", server.takeRequest(2, TimeUnit.SECONDS).getPath());
        }
    }

    @Test public void modelTypeIsGuessedFromNameWhenCloudGivesNoHint() {
        assertTrue(ModelCatalog.guessMultimodal("qwen2.5-vl-72b-instruct"));
        assertTrue(ModelCatalog.guessMultimodal("gpt-4o-mini"));
        assertTrue(ModelCatalog.guessMultimodal("gemini-2.5-flash"));
        assertTrue(ModelCatalog.guessMultimodal("glm-4v-plus"));
        assertFalse(ModelCatalog.guessMultimodal("deepseek-chat"));
        assertFalse(ModelCatalog.guessMultimodal("qwen-plus"));
        assertFalse(ModelCatalog.guessMultimodal("moonshot-v1-8k"));
        // 收紧关键词后，通用子串不再把纯文本模型误判为多模态。
        assertFalse(ModelCatalog.guessMultimodal("glm-4.5"));
        assertFalse(ModelCatalog.guessMultimodal("o1-mini"));
        assertFalse(ModelCatalog.guessMultimodal("mistral-large-latest"));
        assertFalse(ModelCatalog.guessMultimodal("kimi-k2-0711-preview"));
    }

    @Test public void allModelsContextFullSurfacesContextFullInsteadOfGenericFailure() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Router((model, body) -> new MockResponse().setResponseCode(400)
                .setBody("{\"error\":{\"message\":\"This model's maximum context length is 8192 tokens\"}}")));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "m-a", true, false, true, "m-b", true, false, true, "m-j", false, true, true)));
            assertThrows(LlmCall.ContextFull.class, () -> run(new LlmCall(), pool, "frame"));
        }
    }

    @Test public void contextFullFromOnlySomeModelsStillUsesRemainingAnswer() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Router((model, body) -> switch (model) {
                case "m-a" -> new MockResponse().setBody(reply("可用答案"));
                default -> new MockResponse().setResponseCode(400)
                    .setBody("{\"error\":{\"message\":\"maximum context length exceeded\"}}");
            }));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "m-a", true, false, true, "m-b", true, false, true, "m-j", false, true, true)));
            String answer = run(new LlmCall(), pool, "frame");
            assertTrue(answer.startsWith("可用答案"));
            assertTrue(answer.contains("成功 1/2"));
        }
    }

    @Test public void resultBodyExcludesFooterWhileDisplayTextIncludesIt() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Router((model, body) -> new MockResponse().setBody(reply("42"))));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "m-a", true, false, true, "m-b", true, false, true, "m-j", false, true, true)));
            MultiModelAnswer.Result result = MultiModelAnswer.turn(new LlmCall(), pool, SearchConfig.disabled(),
                "frame", Collections.emptyList(), Collections.emptyList(), AnswerPromptConfig.DEFAULT);
            assertEquals("42", result.body);
            assertFalse(result.body.contains("汇总"));
            assertTrue(result.text.startsWith("42\n\n—— 汇总：成功 2/2"));
        }
    }

    @Test public void sharedRecognitionFailureIsMergedInFooter() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Router((model, body) -> {
                String system = body.getJSONArray("messages").getJSONObject(0).optString("content", "");
                if (system.startsWith("你是识屏转写助手")) return new MockResponse().setResponseCode(503);
                return new MockResponse().setBody(reply("答案"));
            }));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "vision-a", true, false, true, "text-a", true, false, false, "text-b", true, false, false,
                "m-j", false, true, true)));
            String answer = run(new LlmCall(), pool, "frame");
            // 两个纯文本模型都因同一份识屏失败而失败，尾注只保留一条识屏失败说明。
            assertTrue(answer.startsWith("答案"));
            assertTrue(answer.contains("成功 1/3"));
            int first = answer.indexOf("识屏失败");
            assertTrue(first > 0);
            assertEquals(first, answer.lastIndexOf("识屏失败"));
        }
    }

    @Test public void pureTextModelAnswersFromTranscriptWithoutReceivingAnyImage() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            List<JSONObject> seen = Collections.synchronizedList(new ArrayList<>());
            server.setDispatcher(new Router((model, body) -> {
                seen.add(body);
                String system = body.getJSONArray("messages").getJSONObject(0).optString("content", "");
                if (system.startsWith("你是识屏转写助手")) return new MockResponse().setBody(reply("截图题干：1+1=？"));
                return new MockResponse().setBody(reply("2"));
            }));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "vision-a", true, false, true, "text-a", true, false, false, "m-j", false, true, true)));
            String answer = run(new LlmCall(), pool, "frame");
            assertTrue(answer.startsWith("2"));
            assertTrue(answer.contains("成功 2/2"));
            assertTrue(answer.contains("2 个模型答案一致"));
            JSONObject transcriptRequest = null, textRequest = null;
            for (JSONObject body : seen) {
                StringBuilder all = new StringBuilder();
                JSONArray messages = body.getJSONArray("messages");
                for (int i = 0; i < messages.length(); i++) all.append(messages.getJSONObject(i));
                String model = body.getString("model");
                if (model.equals("text-a")) textRequest = body;
                if (model.equals("vision-a") && all.toString().contains("转写")) transcriptRequest = body;
            }
            assertNotNull("识屏模型应收到转写请求", transcriptRequest);
            assertNotNull("纯文本模型应收到转写文字作答请求", textRequest);
            assertFalse("纯文本模型请求不得包含图片", containsImage(textRequest));
            assertTrue(textRequest.toString().contains("截图题干：1+1=？"));
        }
    }

    @Test public void singlePureTextModelUsesRecognitionThenAnswersWithoutFooter() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            List<JSONObject> seen = Collections.synchronizedList(new ArrayList<>());
            server.setDispatcher(new Router((model, body) -> {
                seen.add(body);
                if (model.equals("vision-a")) return new MockResponse().setBody(reply("题目：中国的首都是？A 上海 B 北京"));
                return new MockResponse().setBody(reply("B 北京"));
            }));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "vision-a", false, false, true, "text-a", true, true, false)));
            String answer = run(new LlmCall(), pool, "frame");
            assertEquals("B 北京", answer);
            assertEquals(2, seen.size());
            JSONObject textRequest = seen.stream().filter(b -> "text-a".equals(b.optString("model"))).findFirst().orElseThrow();
            assertFalse(containsImage(textRequest));
            assertTrue(textRequest.toString().contains("中国的首都是"));
        }
    }

    @Test public void recognitionFallsBackToAnotherMultimodalModelWhenPreferredFails() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Router((model, body) -> {
                String system = body.getJSONArray("messages").getJSONObject(0).optString("content", "");
                boolean isRecognition = system.startsWith("你是识屏转写助手");
                if (model.equals("vision-primary")) return new MockResponse().setResponseCode(503);
                if (isRecognition && model.equals("vision-backup")) return new MockResponse().setBody(reply("备用识屏结果：题目文字"));
                return new MockResponse().setBody(reply("答案"));
            }));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "vision-primary", false, false, true, "vision-backup", true, false, true,
                "text-a", true, false, false, "m-j", false, true, true))).withRecognition("p1", "vision-primary");
            String answer = run(new LlmCall(), pool, "frame");
            assertTrue(answer.startsWith("答案"));
            assertTrue(answer.contains("成功 2/2"));
        }
    }

    @Test public void pureTextJudgeNeverReceivesImageWhileMultimodalJudgeDoes() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            List<JSONObject> judgeRequests = Collections.synchronizedList(new ArrayList<>());
            server.setDispatcher(new Router((model, body) -> switch (model) {
                case "m-a" -> new MockResponse().setBody(reply("候选甲"));
                case "m-b" -> new MockResponse().setBody(reply("候选乙"));
                case "j-vision" -> {
                    judgeRequests.add(new JSONObject().put("model", model).put("image", containsImage(body)));
                    yield new MockResponse().setBody(reply("判定 V"));
                }
                case "j-text" -> {
                    judgeRequests.add(new JSONObject().put("model", model).put("image", containsImage(body))
                        .put("text", body.toString()));
                    yield new MockResponse().setBody(reply("判定 V"));
                }
                default -> new MockResponse().setResponseCode(500);
            }));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = pool(List.of(provider("p1", "P1", url, "k1",
                "m-a", true, false, true, "m-b", true, false, true,
                "j-vision", false, true, true, "j-text", false, true, false)));
            String answer = run(new LlmCall(), pool, "frame");
            assertTrue(answer.startsWith("判定 V"));
            assertTrue(answer.contains("2 个裁判中 2 个结果一致"));
            assertEquals(2, judgeRequests.size());
            JSONObject visionJudge = null, textJudge = null;
            for (JSONObject judge : judgeRequests) {
                if ("j-vision".equals(judge.optString("model"))) visionJudge = judge;
                if ("j-text".equals(judge.optString("model"))) textJudge = judge;
            }
            assertNotNull(visionJudge);
            assertNotNull(textJudge);
            assertTrue(visionJudge.getBoolean("image"));
            assertFalse(textJudge.getBoolean("image"));
            assertTrue(textJudge.getString("text").contains("候选答案"));
        }
    }

    @Test public void pureTextModelVerificationUsesTextOnlyChallenge() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setBody(reply("728391")));
            server.start();
            ApiConfig config = new ApiConfig(server.url("/v1").toString(), "sk-text", "text-model");
            new LlmCall().verifyTextModel(config, "728391", false);
            RecordedRequest request = server.takeRequest(2, TimeUnit.SECONDS);
            JSONObject body = new JSONObject(request.getBody().readUtf8());
            assertFalse("纯文本检测不得包含图片", containsImage(body));
            assertTrue(body.toString().contains("728391"));
        }
    }

    @Test public void configurationChecksValidateMultimodalAndTextModelsSeparately() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(new Router((model, body) -> switch (model) {
                // 多模态模型：按图片校验码回显任意六位数字（测试只验证分支与请求形态）。
                case "vision" -> new MockResponse().setBody(reply("728391"));
                case "text" -> {
                    assertFalse(containsImage(body));
                    String serialized = body.toString();
                    java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("(\\d{6})").matcher(serialized);
                    yield new MockResponse().setBody(reply(matcher.find() ? matcher.group(1) : "000000"));
                }
                default -> new MockResponse().setResponseCode(400);
            }));
            server.start();
            String url = server.url("/v1").toString();
            ModelPool pool = new ModelPool(List.of(provider("p1", "P1", url, "k1",
                "vision", true, false, true, "text", true, true, false)));
            ConfigurationChecks checks = new ConfigurationChecks(() -> new VisionProbe("728391", "probe-image"),
                "https://unused.invalid", (file, value) -> { });
            ConfigurationChecks.PoolResult result = checks.validatePool(new LlmCall(), pool, false);
            assertTrue(result.message().contains("多模态 1 个"));
            assertTrue(result.message().contains("纯文本 1 个"));
        }
    }
}
