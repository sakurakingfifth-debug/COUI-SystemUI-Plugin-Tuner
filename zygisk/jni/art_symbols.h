#pragma once

#include <string>
#include <string_view>
#include <unordered_map>

/** libart.so 符号解析（.dynsym 为主，dlsym 兜底），带缓存。 */
class ArtSymbols {
public:
    void *exact(std::string_view name);
    void *prefix(std::string_view prefix);

private:
    std::unordered_map<std::string, void *> exactCache_;
    std::unordered_map<std::string, void *> prefixCache_;
};
