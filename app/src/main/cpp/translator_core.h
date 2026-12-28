// Small wrapper around llama.cpp: one prompt in, one answer out.
#pragma once
#include <atomic>
#include <memory>
#include <string>

struct llama_model;
struct llama_context;

class LocalModel {
public:
    // Returns nullptr and fills `error` if the file cannot be used.
    static std::unique_ptr<LocalModel> load(const std::string & path, int threads, std::string & error);
    ~LocalModel();

    // Returns false and fills `error` on failure or after cancel().
    bool complete(const std::string & prompt, int max_tokens, std::string & answer, std::string & error);
    void cancel() { cancelled = true; }

private:
    LocalModel() = default;
    static bool should_abort(void * self);
    bool format(const std::string & prompt, std::string & out) const;

    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    std::atomic<bool> cancelled{false};
};
