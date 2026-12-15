// SPDX-License-Identifier: GPL-3.0-or-later
#include "vlm.h"

#include <mutex>

#include "ggml-backend.h"
#include "llama.h"
#include "mtmd-helper.h"
#include "mtmd.h"

namespace pg {

namespace {
constexpr uint32_t kContext = 4096;
constexpr uint32_t kBatch = 512;

std::once_flag backendOnce;

/** Every message to the model goes through here: llama.cpp is quiet except for errors. */
void quietLog(ggml_log_level level, const char *text, void *) {
    if (level >= GGML_LOG_LEVEL_ERROR) fputs(text, stderr);
}
}  // namespace

void loadBackends(const std::string &dir) {
    static std::once_flag once;
    std::call_once(once, [&] { ggml_backend_load_all_from_path(dir.c_str()); });
}

size_t completeUtf8(const std::string &bytes) {
    size_t n = bytes.size();
    // Walk back over at most 3 continuation bytes to the lead byte of the last character.
    size_t i = n;
    int back = 0;
    while (i > 0 && back < 4) {
        unsigned char c = static_cast<unsigned char>(bytes[i - 1]);
        if ((c & 0xC0) != 0x80) {
            size_t need = c < 0x80 ? 1 : (c >> 5) == 0x6 ? 2 : (c >> 4) == 0xE ? 3 : (c >> 3) == 0x1E ? 4 : 1;
            return (n - (i - 1)) >= need ? n : i - 1;
        }
        --i;
        ++back;
    }
    return n;
}

std::unique_ptr<Vlm> Vlm::load(const std::string &model, const std::string &mmproj, int threads, std::string *error) {
    std::call_once(backendOnce, [] {
        llama_log_set(quietLog, nullptr);
        mtmd_log_set(quietLog, nullptr);
        llama_backend_init();
    });
    std::unique_ptr<Vlm> vlm(new Vlm());

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    vlm->model_ = llama_model_load_from_file(model.c_str(), mp);
    if (!vlm->model_) {
        if (error) *error = "cannot load the language model";
        return nullptr;
    }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = kContext;
    cp.n_batch = kBatch;
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    vlm->ctx_ = llama_init_from_model(vlm->model_, cp);
    if (!vlm->ctx_) {
        if (error) *error = "cannot create the model's context";
        return nullptr;
    }

    mtmd_context_params mtp = mtmd_context_params_default();
    mtp.use_gpu = false;
    mtp.n_threads = threads;
    mtp.print_timings = false;
    mtp.warmup = false;
    vlm->mtmd_ = mtmd_init_from_file(mmproj.c_str(), vlm->model_, mtp);
    if (!vlm->mtmd_ || !mtmd_support_vision(vlm->mtmd_)) {
        if (error) *error = "cannot load the vision projector";
        return nullptr;
    }

    // Low temperature: advice should be steady, not creative.
    vlm->sampler_ = llama_sampler_chain_init(llama_sampler_chain_default_params());
    const int32_t vocab = llama_vocab_n_tokens(llama_model_get_vocab(vlm->model_));
    llama_sampler_chain_add(vlm->sampler_, llama_sampler_init_penalties(vocab, 64, 1.1f, 0.0f, 0.0f));
    llama_sampler_chain_add(vlm->sampler_, llama_sampler_init_min_p(0.1f, 1));
    llama_sampler_chain_add(vlm->sampler_, llama_sampler_init_temp(0.3f));
    llama_sampler_chain_add(vlm->sampler_, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    vlm->batch_ = llama_batch_ext_init(vlm->ctx_);
    vlm->template_ = llama_model_chat_template(vlm->model_, nullptr);
    return vlm;
}

Vlm::~Vlm() {
    if (image_) mtmd_bitmap_free(image_);
    if (batch_) llama_batch_ext_free(batch_);
    if (sampler_) llama_sampler_free(sampler_);
    if (mtmd_) mtmd_free(mtmd_);
    if (ctx_) llama_free(ctx_);
    if (model_) llama_model_free(model_);
}

void Vlm::start(const std::string &system, const uint8_t *rgb, int width, int height) {
    llama_memory_clear(llama_get_memory(ctx_), true);
    llama_sampler_reset(sampler_);
    if (image_) mtmd_bitmap_free(image_);
    image_ = mtmd_bitmap_init(static_cast<uint32_t>(width), static_cast<uint32_t>(height), rgb);
    messages_.clear();
    if (!system.empty()) messages_.emplace_back("system", system);
    read_ = 0;
    past_ = 0;
}

int Vlm::formatted(bool addAssistant, std::string *out) const {
    std::vector<llama_chat_message> chat;
    chat.reserve(messages_.size());
    for (const auto &m : messages_) chat.push_back({m.first.c_str(), m.second.c_str()});
    int32_t n = llama_chat_apply_template(template_, chat.data(), chat.size(), addAssistant, nullptr, 0);
    if (n < 0) return n;
    out->resize(static_cast<size_t>(n));
    return llama_chat_apply_template(template_, chat.data(), chat.size(), addAssistant, out->data(), n);
}

bool Vlm::ask(const std::string &question, int maxTokens, const std::function<bool(const std::string &)> &onPiece, std::string *answer,
              const std::string &grammar) {
    answer->clear();
    llama_sampler *sampler = sampler_;
    llama_sampler *held = nullptr;
    if (!grammar.empty()) {
        llama_sampler *rules = llama_sampler_init_grammar(llama_model_get_vocab(model_), grammar.c_str(), "root");
        if (!rules) {
            *answer = "invalid grammar";
            return false;
        }
        held = llama_sampler_chain_init(llama_sampler_chain_default_params());
        llama_sampler_chain_add(held, rules);
        llama_sampler_chain_add(held, llama_sampler_init_greedy());
        sampler = held;
    }
    struct Free {
        llama_sampler *s;
        ~Free() { if (s) llama_sampler_free(s); }
    } freeHeld{held};
    const bool first = past_ == 0;
    std::string user = question;
    if (image_ && first) user = std::string(mtmd_get_marker(mtmd_)) + "\n" + question;
    messages_.emplace_back("user", user);

    std::string all;
    if (formatted(true, &all) < 0 || all.size() < read_) {
        messages_.pop_back();
        *answer = "the model has no usable chat template";
        return false;
    }
    std::string prompt = all.substr(read_);

    mtmd_input_text text{prompt.c_str(), prompt.size(), first, true};
    mtmd_input_chunks *chunks = mtmd_input_chunks_init();
    const mtmd_bitmap *bitmaps[] = {image_};
    const bool withImage = image_ && first;
    int32_t res = mtmd_tokenize(mtmd_, chunks, &text, withImage ? bitmaps : nullptr, withImage ? 1 : 0);
    size_t needed = 0;
    for (size_t i = 0; i < mtmd_input_chunks_size(chunks); ++i) {
        needed += mtmd_input_chunk_get_n_tokens(mtmd_input_chunks_get(chunks, i));
    }
    if (res != 0 || past_ + needed + 16 > kContext) {
        mtmd_input_chunks_free(chunks);
        messages_.pop_back();
        *answer = res != 0 ? "cannot read the photo" : "the conversation is too long";
        return false;
    }
    llama_pos newPast = past_;
    res = mtmd_helper_eval_chunks(mtmd_, ctx_, chunks, past_, 0, kBatch, true, &newPast);
    mtmd_input_chunks_free(chunks);
    if (res != 0) {
        messages_.pop_back();
        *answer = "the model failed to read the question";
        return false;
    }
    past_ = newPast;

    const llama_vocab *vocab = llama_model_get_vocab(model_);
    std::string reply;
    std::string pending;
    bool stopped = false;
    for (int n = 0; n < maxTokens && past_ < static_cast<int32_t>(kContext) - 1; ++n) {
        llama_token token = llama_sampler_sample(sampler, ctx_, -1);
        if (llama_vocab_is_eog(vocab, token)) break;
        char buf[256];
        int len = llama_token_to_piece(vocab, token, buf, sizeof(buf), 0, false);
        if (len > 0) {
            pending.append(buf, static_cast<size_t>(len));
            size_t whole = completeUtf8(pending);
            if (whole > 0) {
                std::string piece = pending.substr(0, whole);
                pending.erase(0, whole);
                reply += piece;
                if (onPiece && !onPiece(piece)) stopped = true;
            }
        }
        llama_batch_ext_clear(batch_);
        int32_t idx = llama_batch_ext_add_token(batch_, 0, token);
        llama_pos pos = past_;
        llama_batch_ext_set_pos(batch_, idx, &pos);
        llama_batch_ext_set_output_logits(batch_, idx, true);
        if (llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, batch_) != 0) break;
        ++past_;
        if (stopped) break;
    }
    reply += pending;

    messages_.emplace_back("assistant", reply);
    // The model has read the conversation up to the end of its own reply; the template's
    // closing tokens for it come with the next question. Should the template reword the reply
    // (some trim it), skip ahead to the end instead.
    std::string done;
    if (formatted(false, &done) >= 0) {
        bool verbatim = done.size() >= all.size() + reply.size() && done.compare(0, all.size(), all) == 0 && done.compare(all.size(), reply.size(), reply) == 0;
        read_ = verbatim ? all.size() + reply.size() : done.size();
    }
    *answer = reply;
    return true;
}

}  // namespace pg
