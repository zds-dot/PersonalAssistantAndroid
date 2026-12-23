#include <jni.h>
#include <llama.h>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace {
std::mutex inference_mutex;

std::string bytes(JNIEnv *env, jbyteArray data) {
    std::string output(env->GetArrayLength(data), '\0');
    env->GetByteArrayRegion(data, 0, output.size(), reinterpret_cast<jbyte *>(output.data()));
    return output;
}

void set_tokens(llama_batch_ext *batch, const llama_token *tokens, int count, llama_pos start) {
    llama_batch_ext_clear(batch);
    for (int i = 0; i < count; ++i) {
        const auto index = llama_batch_ext_add_token(batch, 0, tokens[i]);
        const llama_pos position = start + i;
        llama_batch_ext_set_pos(batch, index, &position);
    }
    llama_batch_ext_set_output_logits(batch, count - 1, true);
}

std::string generate(const std::string &model_path, const std::string &prompt, int thread_count) {
    std::lock_guard<std::mutex> lock(inference_mutex);
    static const bool initialized = [] { llama_backend_init(); return true; }();
    (void)initialized;
    auto model_parameters = llama_model_default_params();
    model_parameters.n_gpu_layers = 0;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
        llama_model_load_from_file(model_path.c_str(), model_parameters), llama_model_free);
    if (!model) return {};

    const auto *vocab = llama_model_get_vocab(model.get());
    const int count = -llama_tokenize(vocab, prompt.data(), prompt.size(), nullptr, 0, false, true);
    if (count < 1 || count > 3600) return {};
    std::vector<llama_token> input(count);
    if (llama_tokenize(vocab, prompt.data(), prompt.size(), input.data(), count, false, true) != count) return {};

    auto parameters = llama_context_default_params();
    parameters.n_ctx = 4096;
    parameters.n_batch = 4096;
    parameters.n_ubatch = 256;
    parameters.n_threads = thread_count;
    parameters.n_threads_batch = thread_count;
    std::unique_ptr<llama_context, decltype(&llama_free)> context(
        llama_init_from_model(model.get(), parameters), llama_free);
    if (!context) return {};
    std::unique_ptr<llama_batch_ext, decltype(&llama_batch_ext_free)> batch(
        llama_batch_ext_init(context.get()), llama_batch_ext_free);
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> greedy(
        llama_sampler_init_greedy(), llama_sampler_free);
    static const char *grammar = R"GBNF(
root ::= "{\"platform\":" str ",\"product\":" str ",\"category\":" str "}"
str ::= "\"" [^"\\\x00-\x1f]* "\""
)GBNF";
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> constrained(
        llama_sampler_init_grammar(vocab, grammar, "root"), llama_sampler_free);
    if (!batch || !greedy || !constrained) return {};
    auto chain_parameters = llama_sampler_chain_default_params();
    std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> chain(
        llama_sampler_chain_init(chain_parameters), llama_sampler_free);
    if (!chain) return {};
    llama_sampler_chain_add(chain.get(), constrained.release());
    llama_sampler_chain_add(chain.get(), greedy.release());
    set_tokens(batch.get(), input.data(), count, 0);
    int position = count;
    std::string answer;
    for (int i = 0; i < 180; ++i) {
        if (llama_process(context.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) return {};
        auto token = llama_sampler_sample(chain.get(), context.get(), -1);
        if (llama_vocab_is_eog(vocab, token)) break;
        char piece[256];
        const int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (length < 0) return {};
        answer.append(piece, length);
        if (!answer.empty() && answer.back() == '}') break;
        set_tokens(batch.get(), &token, 1, position++);
    }
    return answer;
}
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_cn_zds_pocketledger_LocalLedgerModel_infer(JNIEnv *env, jobject, jbyteArray path, jbyteArray prompt, jint threads) {
    try {
        const auto result = generate(bytes(env, path), bytes(env, prompt), threads);
        auto output = env->NewByteArray(result.size());
        if (output) env->SetByteArrayRegion(output, 0, result.size(), reinterpret_cast<const jbyte *>(result.data()));
        return output;
    } catch (...) {
        return env->NewByteArray(0);
    }
}
