#include <jni.h>
#include <llama.h>
#include <mtmd-helper.h>
#include <algorithm>
#include <memory>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

namespace {
constexpr int contextSize = 3072;
constexpr int replyLimit = 192;
llama_model *model = nullptr;
using Model = std::unique_ptr<llama_model, decltype(&llama_model_free)>;
using Context = std::unique_ptr<llama_context, decltype(&llama_free)>;
using Projector = std::unique_ptr<mtmd_context, decltype(&mtmd_free)>;
Model visionModel(nullptr, llama_model_free);
Projector visionProjector(nullptr, mtmd_free);

void initializeBackend() {
    static const bool initialized = [] { llama_backend_init(); return true; }();
    (void) initialized;
}

int threadCount() {
    return std::clamp(std::thread::hardware_concurrency(), 1u, 4u);
}

Context createContext(llama_model *activeModel) {
    auto params = llama_context_default_params();
    params.n_ctx = contextSize;
    params.n_batch = 256;
    params.n_ubatch = 256;
    params.n_threads = params.n_threads_batch = threadCount();
    Context context(llama_init_from_model(activeModel, params), llama_free);
    if (!context) throw std::runtime_error("Could not allocate model memory.");
    return context;
}

std::string utf8(JNIEnv *env, jbyteArray bytes) {
    std::string result(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, result.size(), reinterpret_cast<jbyte *>(result.data()));
    return result;
}

std::string sample(llama_context *context, const llama_vocab *vocab, int limit = replyLimit, bool route = false) {
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
        llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
    if (route) {
        const char *grammar = R"(root ::= "battery" | "storage" | "network" | "none")";
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_grammar(vocab, grammar, "root"));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(40));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_p(0.9f, 1));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_temp(0.4f));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }
    std::string result;
    for (int i = 0; i < limit; ++i) {
        auto token = llama_sampler_sample(sampler.get(), context, -1);
        if (llama_vocab_is_eog(vocab, token)) break;
        char piece[512];
        int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (length > 0) result.append(piece, length);
        if (i + 1 < limit && llama_decode(context, llama_batch_get_one(&token, 1)) != 0) {
            throw std::runtime_error("Generation stopped unexpectedly.");
        }
    }
    return result;
}

std::string generate(const std::string &prompt, int limit = replyLimit, bool route = false) {
    if (!model) throw std::runtime_error("The model is not loaded.");
    const auto *vocab = llama_model_get_vocab(model);
    int required = -llama_tokenize(vocab, prompt.data(), prompt.size(), nullptr, 0, false, true);
    if (required <= 0 || required > contextSize - limit) {
        throw std::runtime_error("This message is too long. Try a shorter question or attachment.");
    }
    std::vector<llama_token> tokens(required);
    if (llama_tokenize(vocab, prompt.data(), prompt.size(), tokens.data(), required, false, true) != required) {
        throw std::runtime_error("Could not tokenize the message.");
    }

    auto context = createContext(model);
    for (int start = 0; start < required; start += 256) {
        auto batch = llama_batch_get_one(tokens.data() + start, std::min(256, required - start));
        if (llama_decode(context.get(), batch) != 0) throw std::runtime_error("Could not process the message.");
    }

    return sample(context.get(), vocab, limit, route);
}


void loadVision(const std::string &modelPath, const std::string &projectorPath) {
    if (visionModel && visionProjector) return;
    llama_model_free(model);
    model = nullptr;
    initializeBackend();
    auto params = llama_model_default_params();
    params.n_gpu_layers = 0;
    Model loaded(llama_model_load_from_file(modelPath.c_str(), params), llama_model_free);
    if (!loaded) throw std::runtime_error("Could not load the vision model.");
    auto visionParams = mtmd_context_params_default();
    visionParams.use_gpu = false;
    visionParams.print_timings = false;
    visionParams.n_threads = threadCount();
    Projector projector(mtmd_init_from_file(projectorPath.c_str(), loaded.get(), visionParams), mtmd_free);
    if (!projector || !mtmd_support_vision(projector.get())) {
        throw std::runtime_error("Could not load the image encoder.");
    }
    visionModel = std::move(loaded);
    visionProjector = std::move(projector);
}

std::string describeImage(const std::string &question, const std::string &jpeg) {
    if (!visionProjector) throw std::runtime_error("Enable photo analysis first.");
    using Bitmap = std::unique_ptr<mtmd_bitmap, decltype(&mtmd_bitmap_free)>;
    Bitmap bitmap(mtmd_helper_bitmap_init_from_buf(visionProjector.get(),
        reinterpret_cast<const unsigned char *>(jpeg.data()), jpeg.size()), mtmd_bitmap_free);
    if (!bitmap) throw std::runtime_error("Could not decode the image for analysis.");
    auto content = std::string(mtmd_default_marker()) + "\n" + question;
    llama_chat_message message {"user", content.c_str()};
    std::vector<char> prompt(content.size() + 256);
    int length = llama_chat_apply_template("smolvlm", &message, 1, true, prompt.data(), prompt.size());
    if (length < 0 || static_cast<size_t>(length) >= prompt.size()) {
        throw std::runtime_error("Could not format the image question.");
    }
    prompt[length] = '\0';
    mtmd_input_text input {prompt.data(), true, true};
    using Chunks = std::unique_ptr<mtmd_input_chunks, decltype(&mtmd_input_chunks_free)>;
    Chunks chunks(mtmd_input_chunks_init(), mtmd_input_chunks_free);
    const mtmd_bitmap *images[] = {bitmap.get()};
    if (mtmd_tokenize(visionProjector.get(), chunks.get(), &input, images, 1) != 0 ||
        mtmd_helper_get_n_tokens(chunks.get()) > contextSize - replyLimit) {
        throw std::runtime_error("Could not prepare the image question.");
    }
    auto context = createContext(visionModel.get());
    llama_pos past = 0;
    if (mtmd_helper_eval_chunks(visionProjector.get(), context.get(), chunks.get(), 0, 0, 256, true, &past) != 0) {
        throw std::runtime_error("Could not process the image.");
    }
    return sample(context.get(), llama_model_get_vocab(visionModel.get()));
}

jbyteArray toBytes(JNIEnv *env, const std::string &result) {
    auto bytes = env->NewByteArray(result.size());
    if (bytes) env->SetByteArrayRegion(bytes, 0, result.size(), reinterpret_cast<const jbyte *>(result.data()));
    return bytes;
}

}

extern "C" JNIEXPORT void JNICALL Java_dev_smolchat_MainActivity_nativeLoad(JNIEnv *env, jclass, jbyteArray path) {
    if (model) return;
    visionProjector.reset();
    visionModel.reset();
    initializeBackend();
    auto params = llama_model_default_params();
    params.n_gpu_layers = 0;
    model = llama_model_load_from_file(utf8(env, path).c_str(), params);
    if (!model) env->ThrowNew(env->FindClass("java/io/IOException"), "Could not load the downloaded model.");
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_dev_smolchat_MainActivity_nativeChat(JNIEnv *env, jclass, jbyteArray prompt) {
    try {
        return toBytes(env, generate(utf8(env, prompt)));
    } catch (const std::exception &error) {
        env->ThrowNew(env->FindClass("java/io/IOException"), error.what());
        return nullptr;
    }
}


extern "C" JNIEXPORT jbyteArray JNICALL Java_dev_smolchat_MainActivity_nativeToolFlow(
        JNIEnv *env, jclass, jbyteArray prompt, jboolean route) {
    try {
        return toBytes(env, generate(utf8(env, prompt), route ? 12 : 64, route));
    } catch (const std::exception &error) {
        env->ThrowNew(env->FindClass("java/io/IOException"), error.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL Java_dev_smolchat_MainActivity_nativeLoadVision(JNIEnv *env, jclass, jbyteArray path, jbyteArray projector) {
    try {
        loadVision(utf8(env, path), utf8(env, projector));
    } catch (const std::exception &error) {
        env->ThrowNew(env->FindClass("java/io/IOException"), error.what());
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_dev_smolchat_MainActivity_nativeImage(JNIEnv *env, jclass, jbyteArray question, jbyteArray image) {
    try {
        return toBytes(env, describeImage(utf8(env, question), utf8(env, image)));
    } catch (const std::exception &error) {
        env->ThrowNew(env->FindClass("java/io/IOException"), error.what());
        return nullptr;
    }
}
