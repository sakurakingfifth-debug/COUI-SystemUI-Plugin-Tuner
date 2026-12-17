// libart 符号解析：LSPlant 需要一个能同时看 .dynsym 和 .symtab 的解析器。
// Android 正式版 libart.so 通常没有 .symtab，所以主导是 .dynsym 精确/前缀查找。
#include <dlfcn.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <elf.h>
#include <link.h>
#include <cstring>
#include <string>
#include <string_view>
#include <vector>

#include <android/log.h>

#include "art_symbols.h"

namespace {

struct ModuleInfo {
    uintptr_t base = 0;
    const ElfW(Phdr) *phdr = nullptr;
    size_t phnum = 0;
    const char *name = nullptr;
};

int findArtCallback(struct dl_phdr_info *info, size_t, void *data) {
    if (info->dlpi_name && strstr(info->dlpi_name, "libart.so")) {
        auto *out = static_cast<ModuleInfo *>(data);
        out->base = info->dlpi_addr;
        out->phdr = info->dlpi_phdr;
        out->phnum = info->dlpi_phnum;
        out->name = info->dlpi_name;
        return 1;
    }
    return 0;
}

bool loadArt(ModuleInfo *out) {
    static bool done = false;
    static ModuleInfo cached;
    if (!done) {
        dlopen("libart.so", RTLD_NOW);
        dl_iterate_phdr(findArtCallback, &cached);
        done = true;
    }
    *out = cached;
    return cached.base != 0 && cached.phdr != nullptr;
}

template<typename T>
const T *at(uintptr_t addr) {
    return reinterpret_cast<const T *>(addr);
}

// 遍历动态段，拿到 dynsym / dynstr / symtab / strtab
struct Tables {
    uintptr_t dynsym = 0, dynstr = 0, symtab = 0, strtab = 0;
    size_t dynsymSz = 0, dynstrSz = 0, symtabSz = 0, strtabSz = 0;
    uintptr_t gnuHash = 0;
};

bool loadTables(const ModuleInfo &m, Tables *t) {
    for (size_t i = 0; i < m.phnum; ++i) {
        const auto &ph = m.phdr[i];
        if (ph.p_type != PT_DYNAMIC) continue;
        auto *dyn = at<ElfW(Dyn)>(m.base + ph.p_vaddr);
        for (; dyn->d_tag != DT_NULL; ++dyn) {
            switch (dyn->d_tag) {
                case DT_SYMTAB: t->dynsym = m.base + dyn->d_un.d_ptr; break;
                case DT_STRTAB: t->dynstr = m.base + dyn->d_un.d_ptr; break;
                case DT_SYMENT: break;
                case DT_HASH: {
                    auto *h = at<uint32_t>(m.base + dyn->d_un.d_ptr);
                    t->dynsymSz = h[1];
                    break;
                }
                case DT_GNU_HASH: t->gnuHash = m.base + dyn->d_un.d_ptr; break;
                default: break;
            }
        }
        if (t->gnuHash) {
            auto *gh = at<uint32_t>(t->gnuHash);
            uint32_t nbuckets = gh[0];
            uint32_t symoffset = gh[1];
            uint32_t bloomSize = gh[2];
            // bloom 之后是 buckets，再之后是 chains
            auto *buckets = reinterpret_cast<const uint32_t *>(
                    t->gnuHash + 16 + (size_t) bloomSize * (sizeof(uintptr_t)));
            auto *chains = buckets + nbuckets;
            uint32_t maxSym = symoffset;
            for (uint32_t i = 0; i < nbuckets; ++i) {
                if (buckets[i] > maxSym) maxSym = buckets[i];
            }
            while (!(chains[maxSym - symoffset] & 1u)) ++maxSym;
            t->dynsymSz = (size_t) maxSym + 1;
        }
        return true;
    }
    return false;
}


struct SymtabFile {
    const ElfW(Sym) *syms = nullptr;
    size_t count = 0;
    const char *strs = nullptr;
};

SymtabFile g_symfile;
bool g_symfileTried = false;

/** 从磁盘上的 libart.so 里读 .symtab —— ColorOS 把内部符号全藏了，只留 .symtab。 */
void ensureSymtabFile() {
    if (g_symfileTried) return;
    g_symfileTried = true;
    ModuleInfo m{};
    if (!loadArt(&m) || !m.name) return;
    int fd = open(m.name, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return;
    struct stat st{};
    if (fstat(fd, &st) != 0 || st.st_size <= 0) {
        close(fd);
        return;
    }
    void *p = mmap(nullptr, static_cast<size_t>(st.st_size), PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (p == MAP_FAILED) return;
    auto *eh = static_cast<const ElfW(Ehdr) *>(p);
    if (eh->e_shoff == 0 || eh->e_shnum == 0) return;
    auto *sh = reinterpret_cast<const ElfW(Shdr) *>(static_cast<const uint8_t *>(p) + eh->e_shoff);
    for (size_t i = 0; i < eh->e_shnum; ++i) {
        if (sh[i].sh_type != SHT_SYMTAB || sh[i].sh_entsize == 0) continue;
        if (sh[i].sh_link >= eh->e_shnum) continue;
        g_symfile.syms = reinterpret_cast<const ElfW(Sym) *>(
                static_cast<const uint8_t *>(p) + sh[i].sh_offset);
        g_symfile.count = sh[i].sh_size / sh[i].sh_entsize;
        g_symfile.strs = reinterpret_cast<const char *>(
                static_cast<const uint8_t *>(p) + sh[sh[i].sh_link].sh_offset);
        __android_log_print(ANDROID_LOG_INFO, "FCT-Z", "symtab loaded, %zu symbols", g_symfile.count);
        break;
    }
}

void *lookupSymtab(std::string_view name, int mode) {
    ensureSymtabFile();
    if (!g_symfile.syms) return nullptr;
    ModuleInfo m{};
    if (!loadArt(&m)) return nullptr;
    for (size_t i = 0; i < g_symfile.count; ++i) {
        const auto &sym = g_symfile.syms[i];
        if (!sym.st_name || !sym.st_value) continue;
        const char *n = g_symfile.strs + sym.st_name;
        bool hit = false;
        if (mode == 0) {
            hit = name == n;
        } else if (mode == 1) {
            hit = strncmp(n, name.data(), name.size()) == 0;
        } else {
            hit = strstr(n, std::string(name).c_str()) != nullptr;
        }
        if (hit) return reinterpret_cast<void *>(m.base + sym.st_value);
    }
    return nullptr;
}

std::string readStr(uintptr_t base, size_t idx) {
    const char *s = at<char>(base + idx);
    return std::string(s);
}

}  // namespace

void *ArtSymbols::exact(std::string_view name) {
    std::string key(name);
    auto it = exactCache_.find(key);
    if (it != exactCache_.end()) return it->second;

    // Android 17 把 SetEntryPointsToInterpreter 改成了 SetEntryPointsForObsoleteMethod，
    // 语义一致（都让方法入口回落到解释器/蹦床），这里做别名。
    static const std::pair<const char *, const char *> kAlias[] = {
            {"_ZNK3art11ClassLinker27SetEntryPointsToInterpreterEPNS_9ArtMethodE",
             "_ZNK3art11ClassLinker31SetEntryPointsForObsoleteMethodEPNS_9ArtMethodE"},
    };
    std::string lookup = key;
    for (const auto &[from, to] : kAlias) {
        if (lookup == from) {
            lookup = to;
            break;
        }
    }

    void *res = nullptr;
    ModuleInfo m{};
    if (loadArt(&m)) {
        Tables t{};
        if (loadTables(m, &t) && t.dynsym && t.dynstr) {
            auto *sym = at<ElfW(Sym)>(t.dynsym);
            for (size_t i = 0; i < t.dynsymSz; ++i, ++sym) {
                if (sym->st_name == 0 || sym->st_shndx == SHN_UNDEF) continue;
                const char *s = at<char>(t.dynstr + sym->st_name);
                if (lookup == s) {
                    res = reinterpret_cast<void *>(m.base + sym->st_value);
                    break;
                }
            }
        }
    }
    if (!res) {
        res = lookupSymtab(lookup, 0);
    }
    if (!res) {
        // 符号名可能带 ABI 标记或局部修饰，退一步做包含匹配
        res = lookupSymtab(name, 2);
    }
    if (!res) {
        // 兜底：libart 已加载，dlsym 对导出符号有效
        void *h = dlopen("libart.so", RTLD_NOW);
        if (h) res = dlsym(h, key.c_str());
    }
    if (!res) {
        __android_log_print(ANDROID_LOG_WARN, "FCT-Z", "sym miss: %s", key.c_str());
    }
    exactCache_[key] = res;
    return res;
}

void *ArtSymbols::prefix(std::string_view prefix) {
    std::string key(prefix);
    auto it = prefixCache_.find(key);
    if (it != prefixCache_.end()) return it->second;

    void *res = nullptr;
    ModuleInfo m{};
    if (loadArt(&m)) {
        Tables t{};
        if (loadTables(m, &t) && t.dynsym && t.dynstr) {
            auto *sym = at<ElfW(Sym)>(t.dynsym);
            for (size_t i = 0; i < t.dynsymSz; ++i, ++sym) {
                if (sym->st_name == 0 || sym->st_value == 0) continue;
                const char *s = at<char>(t.dynstr + sym->st_name);
                if (key.size() <= strlen(s) && strncmp(s, key.c_str(), key.size()) == 0) {
                    res = reinterpret_cast<void *>(m.base + sym->st_value);
                    break;
                }
            }
        }
    }
    if (!res) {
        __android_log_print(ANDROID_LOG_WARN, "FCT-Z", "sym prefix miss: %s", key.c_str());
    }
    if (!res) {
        res = lookupSymtab(key, 1);
    }
    prefixCache_[key] = res;
    return res;
}
