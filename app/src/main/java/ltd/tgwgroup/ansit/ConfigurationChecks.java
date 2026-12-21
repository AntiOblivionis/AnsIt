package ltd.tgwgroup.ansit;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** Real requests are checked before a caller may publish new settings. */
final class ConfigurationChecks {
    interface Probes { VisionProbe create(); }
    interface Publisher { void write(File file, JSONObject value) throws Exception; }
    private final Probes probes;
    private final String searchEndpoint;
    private final Publisher publisher;
    ConfigurationChecks() { this(VisionProbe::create, SearchConfig.ENDPOINT); }
    ConfigurationChecks(Probes probes, String searchEndpoint) { this(probes, searchEndpoint, PrivateSettings::write); }
    ConfigurationChecks(Probes probes, String searchEndpoint, Publisher publisher) {
        this.probes = probes; this.searchEndpoint = searchEndpoint; this.publisher = publisher;
    }

    String saveModel(LlmCall call, ApiConfig config, boolean tools, File target) throws Exception {
        call.limitSeconds(120);
        String result = model(call, config, tools);
        call.check();
        publisher.write(target, config.json());
        return result;
    }
    String saveSearch(LlmCall call, SearchConfig search, ApiConfig savedModel, File target) throws Exception {
        call.limitSeconds(120);
        String result = search(call, search, savedModel);
        call.check();
        publisher.write(target, search.json());
        return result;
    }

    String model(LlmCall call, ApiConfig config, boolean tools) throws Exception {
        call.verifyModel(config, probes.create(), tools);
        return tools ? "图片输入与工具调用检测通过" : "图片输入检测通过";
    }
    String search(LlmCall call, SearchConfig search, ApiConfig savedModel) throws Exception {
        if (!search.enabled) return "搜索已关闭（未发起网络检测）";
        int count = new DeepSeekSearch(call, search.key, searchEndpoint).search("DeepSeek 官方 API 文档", 1).getJSONArray("results").length();
        String result = count > 0 ? "搜索接口检测通过" : "搜索接口响应正常（测试查询暂无匹配结果）";
        if (search.enabled && savedModel != null) {
            call.verifyModel(savedModel, probes.create(), true);
            result += "，主模型图片与工具调用检测通过";
        } else if (search.enabled) result += "；请再检测保存模型配置以确认工具能力";
        return result;
    }

    /**
     * 检测整个模型池：多模态模型发送测试图片校验；纯文本模型只发送文字校验码，不要求识别图片。
     * 全部通过后才写入配置，任一项失败都保留原配置不变。
     */
    PoolResult savePool(LlmCall call, ModelPool pool, boolean tools, File target) throws Exception {
        // 每个参与检测的模型最多两次 35 秒请求（多模态还含工具续答），按模型数动态给总时长并封顶。
        int checked = 0;
        for (ModelPool.Entry entry : pool.entries()) if (entry.enabled || entry.judge) checked++;
        call.limitSeconds(Math.min(600, 60 + 45 * Math.max(1, checked)));
        PoolResult result = validatePool(call, pool, tools);
        call.check();
        publisher.write(target, pool.json());
        return result;
    }

    PoolResult validatePool(LlmCall call, ModelPool pool, boolean tools) throws Exception {
        pool.validateForUse();
        int multimodal = 0, text = 0;
        for (ModelPool.Entry entry : pool.entries()) {
            if (!entry.enabled && !entry.judge) continue;
            call.check();
            ApiConfig config = entry.toApiConfig();
            boolean requireTools = tools && entry.enabled;
            if (entry.multimodal) {
                call.verifyModel(config, probes.create(), requireTools);
                multimodal++;
            } else {
                call.verifyTextModel(config, randomCode(), requireTools);
                text++;
            }
        }
        return new PoolResult(multimodal, text, tools);
    }

    private static String randomCode() {
        return String.format(java.util.Locale.ROOT, "%06d", new java.security.SecureRandom().nextInt(1_000_000));
    }

    static final class PoolResult {
        final int multimodal, text; final boolean tools;
        PoolResult(int multimodal, int text, boolean tools) { this.multimodal = multimodal; this.text = text; this.tools = tools; }
        String message() {
            StringBuilder result = new StringBuilder("已检测 ").append(multimodal + text).append(" 个模型");
            List<String> parts = new ArrayList<>();
            if (multimodal > 0) parts.add("多模态 " + multimodal + " 个（图片输入" + (tools ? "与工具调用" : "") + "）");
            if (text > 0) parts.add("纯文本 " + text + " 个（文字接口" + (tools ? "与工具调用" : "") + "）");
            return result.append("：").append(String.join("、", parts)).toString();
        }
    }
}
