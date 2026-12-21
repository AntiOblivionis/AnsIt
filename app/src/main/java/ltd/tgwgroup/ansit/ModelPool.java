package ltd.tgwgroup.ansit;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 持久化的多供应商 / 多模型配置。每个供应商保存一组 OpenAI 兼容接口地址与 API Key，
 * 以及该供应商下的任意多个模型；每个模型单独标记作答、裁判和被选为识屏模型。
 *
 * <p>存储位置为 {@code model-pool.json}。首次升级时，若只存在上游的单模型
 * {@code api-config.json}，会在内存中迁移为一个供应商一个模型，原始文件不会被改写，
 * 以免破坏上游数据。</p>
 */
final class ModelPool {
    static final String FILE_NAME = "model-pool.json";
    static final int MAX_PROVIDERS = 20;
    static final int MAX_MODELS_PER_PROVIDER = 50;
    static final int MAX_ENABLED = 12;
    static final int MAX_JUDGES = 5;
    static final int MAX_PROVIDER_NAME = 60;
    static final int MAX_MODEL_NAME = 200;
    static final int MAX_POOL_BYTES = 256 * 1024;

    static final class Invalid extends Exception { Invalid(String message) { super(message); } }

    /** 一个模型供应商：一组接口地址、Key 和其下的模型列表。 */
    static final class Provider {
        final String id, preset, name, address, key;
        final List<Model> models;

        Provider(String id, String preset, String name, String address, String key, List<Model> models) throws Invalid {
            this.id = requireId(id);
            this.preset = preset == null || preset.isEmpty() ? "custom" : preset;
            this.name = name == null ? "" : name.trim();
            this.address = address == null ? "" : address.trim();
            this.key = key == null ? "" : key.trim();
            this.models = new ArrayList<>(models == null ? Collections.<Model>emptyList() : models);
            if (this.name.length() > MAX_PROVIDER_NAME || this.name.chars().anyMatch(Character::isISOControl))
                throw new Invalid("供应商名称不能超过 " + MAX_PROVIDER_NAME + " 个字符");
            if (this.address.length() > 2048 || this.key.length() > 4096 || this.key.chars().anyMatch(Character::isISOControl))
                throw new Invalid("请填写有效的 API Key");
            if (this.models.size() > MAX_MODELS_PER_PROVIDER) throw new Invalid("每个供应商最多 " + MAX_MODELS_PER_PROVIDER + " 个模型");
            Set<String> seen = new LinkedHashSet<>();
            for (Model model : this.models) {
                if (model.model.isEmpty() || model.model.length() > MAX_MODEL_NAME || model.model.chars().anyMatch(Character::isISOControl))
                    throw new Invalid("请填写模型名称");
                if (!seen.add(model.model)) throw new Invalid("同一供应商下模型名称不能重复：" + model.model);
            }
        }

        ApiConfig api(Model model) throws Invalid {
            try { return new ApiConfig(address, key, model.model); }
            catch (ApiConfig.Invalid invalid) { throw new Invalid(invalid.getMessage()); }
        }
    }

    /**
     * 一个模型条目。{@code enabled} 表示参与作答，{@code judge} 表示担任汇总裁判，
     * {@code multimodal} 表示支持图片输入（默认 true，老配置缺省时保持多模态行为）。
     */
    static final class Model {
        final String model;
        final boolean enabled, judge, multimodal;

        Model(String model, boolean enabled, boolean judge) { this(model, enabled, judge, true); }

        Model(String model, boolean enabled, boolean judge, boolean multimodal) {
            this.model = model == null ? "" : model.trim();
            this.enabled = enabled;
            this.judge = judge;
            this.multimodal = multimodal;
        }

        Model withEnabled(boolean value) { return new Model(model, value, judge, multimodal); }
        Model withJudge(boolean value) { return new Model(model, enabled, value, multimodal); }
        Model withMultimodal(boolean value) { return new Model(model, enabled, judge, value); }
    }

    /** 解析后的请求目标：供应商凭据 + 模型名称 + 角色标记 + 是否多模态。 */
    static final class Entry {
        final String providerId, providerName, preset, address, key, model;
        final boolean enabled, judge, multimodal;

        Entry(String providerId, String providerName, String preset, String address, String key, String model,
              boolean enabled, boolean judge, boolean multimodal) {
            this.providerId = providerId; this.providerName = providerName; this.preset = preset;
            this.address = address; this.key = key; this.model = model;
            this.enabled = enabled; this.judge = judge; this.multimodal = multimodal;
        }

        String label() {
            String name = providerName.isEmpty() ? providerId : providerName;
            return name + " / " + model;
        }

        ApiConfig toApiConfig() throws Invalid {
            try { return new ApiConfig(address, key, model); }
            catch (ApiConfig.Invalid invalid) { throw new Invalid(invalid.getMessage()); }
        }
    }

    final List<Provider> providers;
    /** 指定的识屏模型：{providerId, model}；为空时自动选择第一个多模态模型。 */
    private final String[] recognitionId;

    ModelPool(List<Provider> providers) throws Invalid {
        this(providers, new String[]{"", ""});
    }

    private ModelPool(List<Provider> providers, String[] recognitionId) throws Invalid {
        List<Provider> copy = providers == null ? Collections.<Provider>emptyList() : new ArrayList<>(providers);
        if (copy.size() > MAX_PROVIDERS) throw new Invalid("最多添加 " + MAX_PROVIDERS + " 个供应商");
        Set<String> ids = new LinkedHashSet<>();
        for (Provider provider : copy) {
            if (!ids.add(provider.id)) throw new Invalid("供应商标识重复：" + provider.id);
        }
        this.providers = copy;
        this.recognitionId = recognitionId == null ? new String[]{"", ""} : recognitionId;
    }

    /** 返回设置了指定识屏模型的新模型池。 */
    ModelPool withRecognition(String providerId, String model) throws Invalid {
        return new ModelPool(providers, new String[]{providerId == null ? "" : providerId, model == null ? "" : model});
    }

    List<Entry> entries() {
        List<Entry> result = new ArrayList<>();
        for (Provider provider : providers) for (Model model : provider.models)
            result.add(new Entry(provider.id, provider.name, provider.preset, provider.address, provider.key,
                model.model, model.enabled, model.judge, model.multimodal));
        return result;
    }

    List<Entry> enabledEntries() {
        List<Entry> result = new ArrayList<>();
        for (Entry entry : entries()) if (entry.enabled) result.add(entry);
        return result;
    }

    List<Entry> judgeEntries() {
        List<Entry> result = new ArrayList<>();
        for (Entry entry : entries()) if (entry.judge) result.add(entry);
        return result;
    }

    /** 是否存在任意一个多模态模型（无论是否被勾选）。纯文本模型需要它来识屏。 */
    boolean hasMultimodal() {
        for (Entry entry : entries()) if (entry.multimodal) return true;
        return false;
    }

    /** 指定负责为纯文本模型识屏（把截图转写成文字）的多模态模型。 */
    Entry recognitionEntry() {
        for (Entry entry : entries()) {
            if (!entry.multimodal) continue;
            if (entry.providerId.equals(recognitionProviderId()) && entry.model.equals(recognitionModel())) return entry;
        }
        // 未指定或指定的模型已不是多模态时，自动选第一个多模态模型，避免配置失效无法答题。
        for (Entry entry : entries()) if (entry.multimodal) return entry;
        return null;
    }

    String recognitionProviderId() { return recognitionId[0]; }
    String recognitionModel() { return recognitionId[1]; }

    /**
     * 保存/使用前的完整校验：每个供应商信息完整，至少一个模型参与作答；
     * 多模型作答时至少一个裁判；包含纯文本作答模型时至少有一个多模态模型用于识屏。
     */
    void validateForUse() throws Invalid {
        if (providers.isEmpty()) throw new Invalid("请至少添加一个模型供应商");
        for (Provider provider : providers) {
            String name = provider.name.isEmpty() ? provider.id : provider.name;
            if (provider.name.isEmpty()) throw new Invalid("请填写供应商名称");
            if (provider.models.isEmpty()) throw new Invalid("供应商「" + name + "」尚未添加模型");
            provider.api(provider.models.get(0)); // 校验地址与 API Key 格式
        }
        List<Entry> enabled = enabledEntries();
        if (enabled.isEmpty()) throw new Invalid("请至少勾选一个参与作答的模型");
        if (enabled.size() > MAX_ENABLED) throw new Invalid("最多同时勾选 " + MAX_ENABLED + " 个参与作答的模型");
        int judges = judgeEntries().size();
        if (judges > MAX_JUDGES) throw new Invalid("最多指定 " + MAX_JUDGES + " 个裁判模型");
        if (enabled.size() > 1 && judges == 0) throw new Invalid("已勾选多个参与模型，请至少指定一个裁判模型");
        // 纯文本模型看不到屏幕，必须至少有一个多模态模型负责识屏。
        boolean needsRecognition = false;
        for (Entry entry : enabled) if (!entry.multimodal) { needsRecognition = true; break; }
        if (needsRecognition && !hasMultimodal()) throw new Invalid("纯文本模型无法看图，请至少添加一个多模态模型用于识屏");
    }

    JSONObject json() throws Exception {
        JSONArray providerArray = new JSONArray();
        for (Provider provider : providers) {
            JSONArray modelArray = new JSONArray();
            for (Model model : provider.models)
                modelArray.put(new JSONObject().put("model", model.model).put("enabled", model.enabled)
                    .put("judge", model.judge).put("multimodal", model.multimodal));
            providerArray.put(new JSONObject().put("id", provider.id).put("preset", provider.preset).put("name", provider.name)
                .put("address", provider.address).put("key", provider.key).put("models", modelArray));
        }
        return new JSONObject().put("version", 2).put("providers", providerArray)
            .put("recognition", new JSONObject().put("providerId", recognitionProviderId()).put("model", recognitionModel()));
    }

    static ModelPool read(File file) throws Exception {
        if (!file.isFile()) throw new Invalid("请先添加供应商、API Key 并勾选模型");
        JSONObject json = PrivateSettings.read(file, MAX_POOL_BYTES);
        JSONArray providerArray = json.getJSONArray("providers");
        List<Provider> providers = new ArrayList<>();
        for (int i = 0; i < providerArray.length(); i++) {
            JSONObject p = providerArray.getJSONObject(i);
            JSONArray modelArray = p.getJSONArray("models");
            List<Model> models = new ArrayList<>();
            for (int j = 0; j < modelArray.length(); j++) {
                JSONObject m = modelArray.getJSONObject(j);
                models.add(new Model(m.optString("model", ""), m.optBoolean("enabled", false),
                    m.optBoolean("judge", false), m.optBoolean("multimodal", true)));
            }
            providers.add(new Provider(p.optString("id", ""), p.optString("preset", "custom"), p.optString("name", ""),
                p.optString("address", ""), p.optString("key", ""), models));
        }
        JSONObject recognition = json.optJSONObject("recognition");
        ModelPool pool = new ModelPool(providers, recognition == null ? null
            : new String[]{recognition.optString("providerId", ""), recognition.optString("model", "")});
        pool.validateForUse();
        return pool;
    }

    /**
     * 读取已保存的模型池；只存在上游单模型配置时在内存中迁移为一个供应商一个模型，
     * 以保留原版行为。
     */
    static ModelPool load(File poolFile, File legacyFile) throws Exception {
        if (poolFile.isFile()) return read(poolFile);
        if (legacyFile.isFile()) return fromLegacy(ApiConfig.read(legacyFile));
        throw new Invalid("请先添加供应商、API Key 并勾选模型");
    }

    static ModelPool fromLegacy(ApiConfig legacy) throws Exception {
        Provider provider = new Provider("legacy", "custom", "原模型配置", legacy.address, legacy.key,
            Collections.singletonList(new Model(legacy.model, true, true, true)));
        return new ModelPool(Collections.singletonList(provider), new String[]{"legacy", legacy.model});
    }

    private static String requireId(String id) throws Invalid {
        if (id == null || id.isEmpty() || id.length() > 80 || !id.matches("[A-Za-z0-9_-]+"))
            throw new Invalid("供应商标识无效");
        return id;
    }
}
