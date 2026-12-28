#include "translator_core.h"

#include <llama.h>

#include <cstdio>
#include <mutex>
#include <vector>

namespace {
constexpr int kContext = 1536;
std::once_flag backend_once;

struct SamplerDeleter { void operator()(llama_sampler * s) const { llama_sampler_free(s); } };
struct BatchDeleter { void operator()(llama_batch_ext * b) const { llama_batch_ext_free(b); } };

// Puts tokens at consecutive positions; only the last one needs a prediction.
bool batch_fill(llama_batch_ext * batch, const llama_token * tokens, int count, int position) {
    llama_batch_ext_clear(batch);
    for (int i = 0; i < count; i++) {
        const int index = llama_batch_ext_add_token(batch, 0, tokens[i]);
        if (index < 0) return false;
        const llama_pos pos = position + i;
        llama_batch_ext_set_pos(batch, index, &pos);
    }
    return llama_batch_ext_set_output_logits(batch, count - 1, true);
}
}  // namespace

std::unique_ptr<LocalModel> LocalModel::load(const std::string & path, int threads, std::string & error) {
    std::call_once(backend_once, [] {
        llama_log_set([](ggml_log_level level, const char * text, void *) {
            if (level == GGML_LOG_LEVEL_ERROR) fputs(text, stderr);
        }, nullptr);
        llama_backend_init();
    });

    std::unique_ptr<LocalModel> self(new LocalModel());
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    self->model = llama_model_load_from_file(path.c_str(), mp);
    if (!self->model) { error = "model file cannot be loaded"; return nullptr; }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = kContext;
    cp.n_batch = kContext;
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    self->ctx = llama_init_from_model(self->model, cp);
    if (!self->ctx) { error = "not enough memory"; return nullptr; }
    llama_set_abort_callback(self->ctx, should_abort, self.get());
    return self;
}

LocalModel::~LocalModel() {
    if (ctx) llama_free(ctx);
    if (model) llama_model_free(model);
}

bool LocalModel::should_abort(void * self) { return static_cast<LocalModel *>(self)->cancelled; }

// Uses the chat format stored in the model file.
bool LocalModel::format(const std::string & prompt, std::string & out) const {
    const char * tmpl = llama_model_chat_template(model, nullptr);
    if (!tmpl) { out = prompt; return true; }
    llama_chat_message message{"user", prompt.c_str()};
    std::vector<char> buffer(prompt.size() * 2 + 512);
    int n = llama_chat_apply_template(tmpl, &message, 1, true, buffer.data(), (int) buffer.size());
    if (n > (int) buffer.size()) {
        buffer.resize(n);
        n = llama_chat_apply_template(tmpl, &message, 1, true, buffer.data(), (int) buffer.size());
    }
    if (n < 0) return false;
    out.assign(buffer.data(), n);
    return true;
}

bool LocalModel::complete(const std::string & prompt, int max_tokens, std::string & answer, std::string & error) {
    cancelled = false;
    answer.clear();
    std::string text;
    if (!format(prompt, text)) { error = "unknown chat format"; return false; }

    const llama_vocab * vocab = llama_model_get_vocab(model);
    const int needed = -llama_tokenize(vocab, text.c_str(), (int) text.size(), nullptr, 0, true, true);
    if (needed <= 0 || needed + max_tokens > kContext) { error = "text too long"; return false; }
    std::vector<llama_token> tokens(needed);
    llama_tokenize(vocab, text.c_str(), (int) text.size(), tokens.data(), needed, true, true);

    llama_memory_clear(llama_get_memory(ctx), true);  // every sentence starts fresh

    // Values recommended in the Hy-MT3 readme; the fixed seed keeps results repeatable.
    std::unique_ptr<llama_sampler, SamplerDeleter> sampler(
        llama_sampler_chain_init(llama_sampler_chain_default_params()));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, 1.05f, 0.0f, 0.0f));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(20));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_p(0.6f, 1));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(42));

    std::unique_ptr<llama_batch_ext, BatchDeleter> batch(llama_batch_ext_init(ctx));
    const llama_token * next = tokens.data();
    int count = needed;
    int position = 0;
    llama_token token = 0;
    for (int i = 0; i < max_tokens; i++) {
        if (!batch_fill(batch.get(), next, count, position)) { error = "batch full"; return false; }
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
            error = cancelled ? "cancelled" : "decoding failed";
            return false;
        }
        position += count;
        token = llama_sampler_sample(sampler.get(), ctx, -1);
        if (llama_vocab_is_eog(vocab, token)) return true;
        char piece[256];
        const int n = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (n > 0) answer.append(piece, n);
        next = &token;
        count = 1;
        if (cancelled) { error = "cancelled"; return false; }
    }
    error = "answer too long";
    return false;
}
