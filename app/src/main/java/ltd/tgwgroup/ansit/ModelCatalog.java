package ltd.tgwgroup.ansit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 内置的 OpenAI 兼容供应商预设，以及云端模型列表查询与模型类型（多模态 / 纯文本）推断。
 */
final class ModelCatalog {
    static final class Preset {
        final String id, name, address, keyHint, modelHint;
        Preset(String id, String name, String address, String keyHint, String modelHint) {
            this.id = id; this.name = name; this.address = address; this.keyHint = keyHint; this.modelHint = modelHint;
        }
    }

    private static final List<Preset> PRESETS = Collections.unmodifiableList(Arrays.asList(
        new Preset("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "DeepSeek 平台 API Key", "deepseek-chat"),
        new Preset("dashscope", "通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1", "阿里云百炼 API Key", "qwen-vl-max"),
        new Preset("zhipu", "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "智谱开放平台 API Key", "glm-4v-plus"),
        new Preset("moonshot", "Kimi", "https://api.moonshot.cn/v1", "Moonshot API Key", "moonshot-v1-8k-vision-preview"),
        new Preset("ark", "豆包", "https://ark.cn-beijing.volces.com/api/v3", "火山方舟 API Key", "doubao-1.5-vision-pro"),
        new Preset("siliconflow", "硅基流动", "https://api.siliconflow.cn/v1", "硅基流动 API Key", "Qwen/Qwen2.5-VL-72B-Instruct"),
        new Preset("minimax", "MiniMax", "https://api.minimaxi.com/v1", "MiniMax API Key", "MiniMax-Text-01"),
        new Preset("hunyuan", "腾讯混元", "https://api.hunyuan.cloud.tencent.com/v1", "腾讯云 API Key", "hunyuan-vision"),
        new Preset("openai", "OpenAI", "https://api.openai.com/v1", "OpenAI API Key", "gpt-4o"),
        new Preset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "OpenRouter API Key", "openai/gpt-4o"),
        new Preset("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "Gemini API Key", "gemini-2.5-flash"),
        new Preset("xai", "xAI Grok", "https://api.x.ai/v1", "xAI API Key", "grok-2-vision-latest"),
        new Preset("custom", "自定义供应商", "", "填写服务商提供的 API Key", "填写支持视觉输入的模型 ID")
    ));

    static List<Preset> presets() { return PRESETS; }

    static Preset preset(String id) {
        if (id != null) for (Preset preset : PRESETS) if (preset.id.equals(id)) return preset;
        return PRESETS.get(PRESETS.size() - 1);
    }

    /** 云端返回的一个模型条目：ID 与类型提示（true=多模态，false=纯文本，null=未知）。 */
    static final class CloudModel {
        final String id;
        final Boolean multimodal;
        CloudModel(String id, Boolean multimodal) { this.id = id; this.multimodal = multimodal; }
    }

    /** 云端列表未给出类型信息时，按模型名称关键词推断是否为多模态。 */
    static boolean guessMultimodal(String model) {
        if (model == null) return false;
        String value = model.toLowerCase(Locale.ROOT);
        String[] markers = {"vision", "-vl", "_vl", "/vl", "vl-", "vl_", "4o", "4v", "4.1", "4.5", "gemini",
            "claude-3", "claude-4", "claude-sonnet", "claude-opus", "claude-haiku", "gpt-5", "o1", "o3", "o4",
            "omni", "grok-2-vision", "grok-3", "grok-4", "glm-4v", "glm-4.5v", "glm-4.6v", "qwen-vl", "qwen2-vl",
            "qwen2.5-vl", "qvq", "internvl", "llava", "pixtral", "minicpm-v", "doubao-vision", "doubao-seed",
            "hunyuan-vision", "yi-vision", "phi-3.5-vision", "phi-4", "kimi-vl", "kimi-k2", "step-1v", "step-1o",
            "ernie-4.5-vl", "deepseek-vl", "deepseek-ocr", "dots", "mistral-large", "mistral-medium", "cogvlm", "glm-4o"};
        for (String marker : markers) if (value.contains(marker)) return true;
        return false;
    }

    /**
     * 查询 OpenAI 兼容的 {@code GET /models} 列表，并尽可能从返回字段中解析模型类型。
     * 常见字段：{@code architecture.modality.input/output}、{@code modality}、{@code input_modalities}、
     * {@code capabilities.vision}、{@code vision}；解析不到时返回 null，由 {@link #guessMultimodal} 兜底。
     */
    static List<CloudModel> fetchModels(LlmCall call, String address, String key) throws Exception {
        ApiConfig probe = new ApiConfig(address, key, "model-list");
        String base = probe.endpoint.substring(0, probe.endpoint.length() - "/chat/completions".length());
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Authorization", "Bearer " + probe.key);
        call.limitSeconds(25);
        JSONObject response = call.get(base + "/models", headers, "模型列表接口", 20_000);
        JSONArray data = response.optJSONArray("data");
        if (data == null) throw new LlmCall.Failure("模型列表返回格式异常，请手动填写模型名称");
        Map<String, CloudModel> found = new LinkedHashMap<>();
        for (int i = 0; i < data.length() && found.size() < 500; i++) {
            JSONObject item = data.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("id", "").trim();
            if (id.isEmpty() || id.length() > ModelPool.MAX_MODEL_NAME || id.chars().anyMatch(Character::isISOControl)) continue;
            found.put(id, new CloudModel(id, detectType(item)));
        }
        List<CloudModel> result = new ArrayList<>(found.values());
        result.sort((a, b) -> a.id.compareToIgnoreCase(b.id));
        return result;
    }

    /** 从云端返回的单个模型对象中解析是否支持图片输入；无法判断返回 null。 */
    static Boolean detectType(JSONObject item) {
        try {
            JSONObject architecture = item.optJSONObject("architecture");
            if (architecture != null) {
                JSONArray input = architecture.optJSONArray("input_modalities");
                if (input != null) return containsText(input, "image");
                String modality = architecture.optString("modality", "");
                if (!modality.isEmpty()) return modality.toLowerCase(Locale.ROOT).contains("image");
            }
            JSONObject capabilities = item.optJSONObject("capabilities");
            if (capabilities != null) {
                if (capabilities.has("vision")) return capabilities.optBoolean("vision");
                if (capabilities.has("image_input")) return capabilities.optBoolean("image_input");
            }
            JSONArray inputs = item.optJSONArray("input_modalities");
            if (inputs != null) return containsText(inputs, "image");
            if (item.has("vision")) return item.optBoolean("vision");
            String modality = item.optString("modality", item.optString("type", ""));
            if (modality.toLowerCase(Locale.ROOT).contains("multimodal")) return true;
            if (modality.toLowerCase(Locale.ROOT).contains("text") && !modality.toLowerCase(Locale.ROOT).contains("image")) return false;
        } catch (Exception ignored) { }
        return null;
    }

    private static boolean containsText(JSONArray array, String needle) {
        for (int i = 0; i < array.length(); i++) {
            String value = array.optString(i, "");
            if (value.toLowerCase(Locale.ROOT).contains(needle)) return true;
        }
        return false;
    }

    private ModelCatalog() { }
}
