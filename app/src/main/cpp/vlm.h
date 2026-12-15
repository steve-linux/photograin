// SPDX-License-Identifier: GPL-3.0-or-later
// A conversation about one photo with a small vision language model, run on the device by
// llama.cpp and its multimodal library (mtmd). Plain C++, so it can be tried on a computer
// (tools/vlm/vlm_cli.cpp) before it runs on a phone.
#pragma once

#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <vector>

struct llama_model;
struct llama_context;
struct llama_sampler;
struct llama_batch_ext;
struct mtmd_context;
struct mtmd_bitmap;

namespace pg {

class Vlm {
public:
    /**
     * Loads the language model [model] and its vision projector [mmproj] (GGUF files).
     * Returns null and sets [error] when either cannot be loaded.
     */
    static std::unique_ptr<Vlm> load(const std::string &model, const std::string &mmproj, int threads, std::string *error);
    ~Vlm();

    /**
     * Starts a new conversation with the [system] instructions about a photo of [width] x
     * [height] pixels, [rgb] 3 bytes each. The photo is looked at with the first question.
     */
    void start(const std::string &system, const uint8_t *rgb, int width, int height);

    /**
     * Asks [question] and writes the answer to [answer] as it is generated, a piece of whole
     * UTF-8 characters at a time to [onPiece], which can stop it by returning false.
     * With a [grammar] (GBNF), the answer is held to it and picked greedily.
     * Returns false on an error, with [answer] holding the reason.
     */
    bool ask(const std::string &question, int maxTokens, const std::function<bool(const std::string &)> &onPiece, std::string *answer,
             const std::string &grammar = std::string());

private:
    Vlm() = default;
    bool evalText(const std::string &prompt, bool first);
    int formatted(bool addAssistant, std::string *out) const;

    llama_model *model_ = nullptr;
    llama_context *ctx_ = nullptr;
    llama_sampler *sampler_ = nullptr;
    llama_batch_ext *batch_ = nullptr;
    mtmd_context *mtmd_ = nullptr;
    mtmd_bitmap *image_ = nullptr;
    const char *template_ = nullptr;
    /** Role, then text, of each message so far. */
    std::vector<std::pair<std::string, std::string>> messages_;
    /** How much of the formatted conversation the model has already read. */
    size_t read_ = 0;
    int32_t past_ = 0;
};

/**
 * Loads the CPU backends built as separate libraries from [dir], before the first model:
 * ggml picks the fastest one the processor runs. Not needed where ggml is linked statically.
 */
void loadBackends(const std::string &dir);

/** The longest prefix of [bytes] that ends on a whole UTF-8 character. */
size_t completeUtf8(const std::string &bytes);

}  // namespace pg
