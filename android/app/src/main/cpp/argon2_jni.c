/**
 * ZeroVault 原生 C/JNI RFC 9106 Argon2d / Argon2id（支持 v0x10 与 v0x13）多线程实现：
 * - 零外部库依赖，直接内置 RFC 7693 BLAKE2b、H' 可变长哈希、Argon2 压缩函数 G 与 pthread 多线程并行；
 * - 全部内存块在原生堆分配（彻底摆脱 JVM Heap 限制与 GC 停顿），计算完毕立即执行防编译器优化清零；
 * - 兼容 Android NDK (arm64-v8a / armeabi-v7a / x86 / x86_64) 与主机端 C 向量自测。
 */

#include <stdint.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>

#ifndef ZEROVAULT_HOST_TEST
#include <jni.h>
#include <pthread.h>
#define ZV_EXPORT __attribute__((visibility("default")))
#else
#define ZV_EXPORT
#endif

#define ARGON2_TYPE_D  0
#define ARGON2_TYPE_I  1
#define ARGON2_TYPE_ID 2

#define ARGON2_VERSION_10 0x10
#define ARGON2_VERSION_13 0x13

#define ARGON2_BLOCK_SIZE 1024
#define ARGON2_QWORDS_IN_BLOCK 128
#define ARGON2_SYNC_POINTS 4
#define ARGON2_PREHASH_DIGEST_LENGTH 64
#define ARGON2_PREHASH_SEED_LENGTH 72

static void secure_zero(void *ptr, size_t len) {
    if (!ptr || len == 0) return;
    volatile uint8_t *p = (volatile uint8_t *)ptr;
    while (len--) {
        *p++ = 0;
    }
}

static inline void store32_le(uint8_t *dst, uint32_t w) {
    dst[0] = (uint8_t)(w & 0xff);
    dst[1] = (uint8_t)((w >> 8) & 0xff);
    dst[2] = (uint8_t)((w >> 16) & 0xff);
    dst[3] = (uint8_t)((w >> 24) & 0xff);
}

static inline uint64_t load64_le(const uint8_t *src) {
    return ((uint64_t)src[0]) |
           ((uint64_t)src[1] << 8) |
           ((uint64_t)src[2] << 16) |
           ((uint64_t)src[3] << 24) |
           ((uint64_t)src[4] << 32) |
           ((uint64_t)src[5] << 40) |
           ((uint64_t)src[6] << 48) |
           ((uint64_t)src[7] << 56);
}

static inline void store64_le(uint8_t *dst, uint64_t w) {
    dst[0] = (uint8_t)(w & 0xff);
    dst[1] = (uint8_t)((w >> 8) & 0xff);
    dst[2] = (uint8_t)((w >> 16) & 0xff);
    dst[3] = (uint8_t)((w >> 24) & 0xff);
    dst[4] = (uint8_t)((w >> 32) & 0xff);
    dst[5] = (uint8_t)((w >> 40) & 0xff);
    dst[6] = (uint8_t)((w >> 48) & 0xff);
    dst[7] = (uint8_t)((w >> 56) & 0xff);
}

static inline uint64_t rotr64(uint64_t w, unsigned c) {
    return (w >> c) | (w << (64 - c));
}

/* ==================== RFC 7693 BLAKE2b ==================== */

static const uint64_t BLAKE2B_IV[8] = {
    0x6a09e667f3bcc908ULL, 0xbb67ae8584caa73bULL,
    0x3c6ef372fe94f82bULL, 0xa54ff53a5f1d36f1ULL,
    0x510e527fade682d1ULL, 0x9b05688c2b3e6c1fULL,
    0x1f83d9abfb41bd6bULL, 0x5be0cd19137e2179ULL
};

static const uint8_t BLAKE2B_SIGMA[12][16] = {
    { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9,10,11,12,13,14,15},
    {14,10, 4, 8, 9,15,13, 6, 1,12, 0, 2,11, 7, 5, 3},
    {11, 8,12, 0, 5, 2,15,13,10,14, 3, 6, 7, 1, 9, 4},
    { 7, 9, 3, 1,13,12,11,14, 2, 6, 5,10, 4, 0,15, 8},
    { 9, 0, 5, 7, 2, 4,10,15,14, 1,11,12, 6, 8, 3,13},
    { 2,12, 6,10, 0,11, 8, 3, 4,13, 7, 5,15,14, 1, 9},
    {12, 5, 1,15,14,13, 4,10, 0, 7, 6, 3, 9, 2, 8,11},
    {13,11, 7,14,12, 1, 3, 9, 5, 0,15, 4, 8, 6, 2,10},
    { 6,15,14, 9,11, 3, 0, 8,12, 2,13, 7, 1, 4,10, 5},
    {10, 2, 8, 4, 7, 6, 1, 5,15,11, 9,14, 3,12,13, 0},
    { 0, 1, 2, 3, 4, 5, 6, 7, 8, 9,10,11,12,13,14,15},
    {14,10, 4, 8, 9,15,13, 6, 1,12, 0, 2,11, 7, 5, 3}
};

typedef struct {
    uint64_t h[8];
    uint64_t t[2];
    uint8_t buf[128];
    size_t buflen;
    size_t outlen;
} blake2b_state;

static void blake2b_compress(blake2b_state *S, const uint8_t block[128], int last) {
    uint64_t m[16];
    uint64_t v[16];
    for (int i = 0; i < 16; ++i) {
        m[i] = load64_le(block + i * 8);
    }
    for (int i = 0; i < 8; ++i) {
        v[i] = S->h[i];
        v[i + 8] = BLAKE2B_IV[i];
    }
    v[12] ^= S->t[0];
    v[13] ^= S->t[1];
    if (last) {
        v[14] = ~v[14];
    }

#define B2_G(r, i, a, b, c, d) do { \
    a = a + b + m[BLAKE2B_SIGMA[r][2 * i + 0]]; \
    d = rotr64(d ^ a, 32); \
    c = c + d; \
    b = rotr64(b ^ c, 24); \
    a = a + b + m[BLAKE2B_SIGMA[r][2 * i + 1]]; \
    d = rotr64(d ^ a, 16); \
    c = c + d; \
    b = rotr64(b ^ c, 63); \
} while (0)

    for (int r = 0; r < 12; ++r) {
        B2_G(r, 0, v[0], v[4], v[8],  v[12]);
        B2_G(r, 1, v[1], v[5], v[9],  v[13]);
        B2_G(r, 2, v[2], v[6], v[10], v[14]);
        B2_G(r, 3, v[3], v[7], v[11], v[15]);
        B2_G(r, 4, v[0], v[5], v[10], v[15]);
        B2_G(r, 5, v[1], v[6], v[11], v[12]);
        B2_G(r, 6, v[2], v[7], v[8],  v[13]);
        B2_G(r, 7, v[3], v[4], v[9],  v[14]);
    }
#undef B2_G

    for (int i = 0; i < 8; ++i) {
        S->h[i] ^= v[i] ^ v[i + 8];
    }
}

static void blake2b_init(blake2b_state *S, size_t outlen) {
    memset(S, 0, sizeof(*S));
    for (int i = 0; i < 8; ++i) {
        S->h[i] = BLAKE2B_IV[i];
    }
    S->h[0] ^= 0x01010000ULL ^ (uint64_t)outlen;
    S->outlen = outlen;
}

static void blake2b_inc_counter(blake2b_state *S, uint64_t inc) {
    S->t[0] += inc;
    if (S->t[0] < inc) {
        S->t[1] += 1;
    }
}

static void blake2b_update(blake2b_state *S, const uint8_t *in, size_t inlen) {
    while (inlen > 0) {
        if (S->buflen == 128) {
            blake2b_inc_counter(S, 128);
            blake2b_compress(S, S->buf, 0);
            S->buflen = 0;
        }
        size_t take = 128 - S->buflen;
        if (take > inlen) take = inlen;
        memcpy(S->buf + S->buflen, in, take);
        S->buflen += take;
        in += take;
        inlen -= take;
    }
}

static void blake2b_update_u32(blake2b_state *S, uint32_t v) {
    uint8_t tmp[4];
    store32_le(tmp, v);
    blake2b_update(S, tmp, 4);
}

static void blake2b_final(blake2b_state *S, uint8_t *out) {
    blake2b_inc_counter(S, (uint64_t)S->buflen);
    if (S->buflen < 128) {
        memset(S->buf + S->buflen, 0, 128 - S->buflen);
    }
    blake2b_compress(S, S->buf, 1);
    uint8_t buffer[64];
    for (int i = 0; i < 8; ++i) {
        store64_le(buffer + i * 8, S->h[i]);
    }
    memcpy(out, buffer, S->outlen);
    secure_zero(buffer, sizeof(buffer));
    secure_zero(S, sizeof(*S));
}

static void blake2b_long(uint8_t *out, size_t outlen, const uint8_t *in, size_t inlen) {
    uint8_t outlen_bytes[4];
    store32_le(outlen_bytes, (uint32_t)outlen);

    blake2b_state S;
    if (outlen <= 64) {
        blake2b_init(&S, outlen);
        blake2b_update(&S, outlen_bytes, 4);
        blake2b_update(&S, in, inlen);
        blake2b_final(&S, out);
        return;
    }

    uint8_t out_buffer[64];
    uint8_t in_buffer[64];
    blake2b_init(&S, 64);
    blake2b_update(&S, outlen_bytes, 4);
    blake2b_update(&S, in, inlen);
    blake2b_final(&S, out_buffer);

    memcpy(out, out_buffer, 32);
    out += 32;
    size_t toproduce = outlen - 32;

    while (toproduce > 64) {
        memcpy(in_buffer, out_buffer, 64);
        blake2b_init(&S, 64);
        blake2b_update(&S, in_buffer, 64);
        blake2b_final(&S, out_buffer);
        memcpy(out, out_buffer, 32);
        out += 32;
        toproduce -= 32;
    }

    memcpy(in_buffer, out_buffer, 64);
    blake2b_init(&S, toproduce);
    blake2b_update(&S, in_buffer, 64);
    blake2b_final(&S, out);

    secure_zero(out_buffer, sizeof(out_buffer));
    secure_zero(in_buffer, sizeof(in_buffer));
}

/* ==================== RFC 9106 Argon2 Core ==================== */

typedef struct {
    uint64_t v[ARGON2_QWORDS_IN_BLOCK];
} argon2_block;

static inline uint64_t fBlaMka(uint64_t x, uint64_t y) {
    const uint64_t m = 0xffffffffULL;
    const uint64_t xy = (x & m) * (y & m);
    return x + y + 2 * xy;
}

#define ARGON2_G(a, b, c, d) do { \
    a = fBlaMka(a, b); \
    d = rotr64(d ^ a, 32); \
    c = fBlaMka(c, d); \
    b = rotr64(b ^ c, 24); \
    a = fBlaMka(a, b); \
    d = rotr64(d ^ a, 16); \
    c = fBlaMka(c, d); \
    b = rotr64(b ^ c, 63); \
} while (0)

#define BLAKE2_ROUND_NOMSG(v0, v1, v2, v3, v4, v5, v6, v7, v8, v9, v10, v11, v12, v13, v14, v15) do { \
    ARGON2_G(v0, v4, v8,  v12); \
    ARGON2_G(v1, v5, v9,  v13); \
    ARGON2_G(v2, v6, v10, v14); \
    ARGON2_G(v3, v7, v11, v15); \
    ARGON2_G(v0, v5, v10, v15); \
    ARGON2_G(v1, v6, v11, v12); \
    ARGON2_G(v2, v7, v8,  v13); \
    ARGON2_G(v3, v4, v9,  v14); \
} while (0)

static void fill_block(const argon2_block *prev, const argon2_block *ref, argon2_block *next, int with_xor) {
    argon2_block blockR;
    argon2_block block_tmp;

    for (int i = 0; i < ARGON2_QWORDS_IN_BLOCK; ++i) {
        blockR.v[i] = ref->v[i] ^ prev->v[i];
        block_tmp.v[i] = blockR.v[i];
    }
    if (with_xor) {
        for (int i = 0; i < ARGON2_QWORDS_IN_BLOCK; ++i) {
            block_tmp.v[i] ^= next->v[i];
        }
    }

    // 行变换（8 组 × 16 qwords）
    for (int i = 0; i < 8; ++i) {
        BLAKE2_ROUND_NOMSG(
            blockR.v[16 * i + 0],  blockR.v[16 * i + 1],  blockR.v[16 * i + 2],  blockR.v[16 * i + 3],
            blockR.v[16 * i + 4],  blockR.v[16 * i + 5],  blockR.v[16 * i + 6],  blockR.v[16 * i + 7],
            blockR.v[16 * i + 8],  blockR.v[16 * i + 9],  blockR.v[16 * i + 10], blockR.v[16 * i + 11],
            blockR.v[16 * i + 12], blockR.v[16 * i + 13], blockR.v[16 * i + 14], blockR.v[16 * i + 15]
        );
    }

    // 列变换（8 组 × 16 qwords）
    for (int i = 0; i < 8; ++i) {
        BLAKE2_ROUND_NOMSG(
            blockR.v[2 * i + 0],   blockR.v[2 * i + 1],   blockR.v[2 * i + 16],  blockR.v[2 * i + 17],
            blockR.v[2 * i + 32],  blockR.v[2 * i + 33],  blockR.v[2 * i + 48],  blockR.v[2 * i + 49],
            blockR.v[2 * i + 64],  blockR.v[2 * i + 65],  blockR.v[2 * i + 80],  blockR.v[2 * i + 81],
            blockR.v[2 * i + 96],  blockR.v[2 * i + 97],  blockR.v[2 * i + 112], blockR.v[2 * i + 113]
        );
    }

    for (int i = 0; i < ARGON2_QWORDS_IN_BLOCK; ++i) {
        next->v[i] = block_tmp.v[i] ^ blockR.v[i];
    }
}

typedef struct {
    argon2_block *memory;
    uint32_t passes;
    uint32_t memory_blocks;
    uint32_t segment_length;
    uint32_t lane_length;
    uint32_t lanes;
    uint32_t type;
    uint32_t version;
} argon2_instance;

static void next_addresses(argon2_block *address_block, argon2_block *input_block, const argon2_block *zero_block) {
    input_block->v[6] += 1;
    fill_block(zero_block, input_block, address_block, 0);
    fill_block(zero_block, address_block, address_block, 0);
}

static uint32_t index_alpha(
    const argon2_instance *inst,
    uint32_t pass,
    uint32_t slice,
    uint32_t index,
    uint32_t pseudo_rand,
    int same_lane
) {
    uint32_t reference_area_size;
    if (pass == 0) {
        if (slice == 0) {
            reference_area_size = index - 1;
        } else if (same_lane) {
            reference_area_size = slice * inst->segment_length + index - 1;
        } else {
            reference_area_size = slice * inst->segment_length + ((index == 0) ? (-1U) : 0U);
        }
    } else {
        if (same_lane) {
            reference_area_size = inst->lane_length - inst->segment_length + index - 1;
        } else {
            reference_area_size = inst->lane_length - inst->segment_length + ((index == 0) ? (-1U) : 0U);
        }
    }

    uint64_t relative_position = pseudo_rand;
    relative_position = (relative_position * relative_position) >> 32;
    relative_position = reference_area_size - 1 - ((reference_area_size * relative_position) >> 32);

    uint32_t start_position = 0;
    if (pass != 0) {
        start_position = (slice == ARGON2_SYNC_POINTS - 1) ? 0 : (slice + 1) * inst->segment_length;
    }
    return (uint32_t)((start_position + relative_position) % inst->lane_length);
}

static void fill_segment(const argon2_instance *inst, uint32_t pass, uint32_t lane, uint32_t slice) {
    argon2_block address_block;
    argon2_block input_block;
    argon2_block zero_block;

    int data_independent = (inst->type == ARGON2_TYPE_I) ||
                           (inst->type == ARGON2_TYPE_ID && pass == 0 && slice < ARGON2_SYNC_POINTS / 2);

    if (data_independent) {
        memset(&zero_block, 0, sizeof(zero_block));
        memset(&input_block, 0, sizeof(input_block));
        input_block.v[0] = pass;
        input_block.v[1] = lane;
        input_block.v[2] = slice;
        input_block.v[3] = inst->memory_blocks;
        input_block.v[4] = inst->passes;
        input_block.v[5] = inst->type;
    }

    uint32_t starting_index = 0;
    if (pass == 0 && slice == 0) {
        starting_index = 2;
        if (data_independent) {
            next_addresses(&address_block, &input_block, &zero_block);
        }
    }

    uint32_t curr_offset = lane * inst->lane_length + slice * inst->segment_length + starting_index;
    uint32_t prev_offset = (curr_offset % inst->lane_length == 0)
                           ? (curr_offset + inst->lane_length - 1)
                           : (curr_offset - 1);

    for (uint32_t i = starting_index; i < inst->segment_length; ++i, ++curr_offset, ++prev_offset) {
        if (curr_offset % inst->lane_length == 1) {
            prev_offset = curr_offset - 1;
        }

        uint64_t pseudo_rand;
        if (data_independent) {
            if (i % ARGON2_QWORDS_IN_BLOCK == 0) {
                next_addresses(&address_block, &input_block, &zero_block);
            }
            pseudo_rand = address_block.v[i % ARGON2_QWORDS_IN_BLOCK];
        } else {
            pseudo_rand = inst->memory[prev_offset].v[0];
        }

        uint32_t ref_lane = (uint32_t)((pseudo_rand >> 32) % inst->lanes);
        if (pass == 0 && slice == 0) {
            ref_lane = lane;
        }

        uint32_t ref_index = index_alpha(inst, pass, slice, i, (uint32_t)(pseudo_rand & 0xffffffffULL), ref_lane == lane);
        const argon2_block *ref_block = &inst->memory[ref_lane * inst->lane_length + ref_index];
        const argon2_block *prev_block = &inst->memory[prev_offset];
        argon2_block *curr_block = &inst->memory[curr_offset];

        int with_xor = (pass != 0 && inst->version != ARGON2_VERSION_10);
        fill_block(prev_block, ref_block, curr_block, with_xor);
    }
}

#ifndef ZEROVAULT_HOST_TEST
typedef struct {
    const argon2_instance *inst;
    uint32_t pass;
    uint32_t lane;
    uint32_t slice;
} segment_job;

static void *segment_worker(void *arg) {
    segment_job *job = (segment_job *)arg;
    fill_segment(job->inst, job->pass, job->lane, job->slice);
    return NULL;
}
#endif

ZV_EXPORT int zv_argon2_hash(
    uint32_t type,
    uint32_t version,
    uint32_t iterations,
    uint32_t memory_kib,
    uint32_t parallelism,
    const uint8_t *pwd, size_t pwd_len,
    const uint8_t *salt, size_t salt_len,
    uint8_t *out, size_t out_len
) {
    if ((type != ARGON2_TYPE_D && type != ARGON2_TYPE_ID) ||
        (version != ARGON2_VERSION_10 && version != ARGON2_VERSION_13) ||
        iterations < 1 || iterations > 1000 ||
        parallelism < 1 || parallelism > 64 ||
        memory_kib < 8 * parallelism || memory_kib > 512 * 1024 ||
        salt_len < 8 || out_len < 16 || out_len > 1024 ||
        !salt || !out) {
        return -1;
    }

    uint32_t memory_blocks = memory_kib;
    if (memory_blocks < 2 * ARGON2_SYNC_POINTS * parallelism) {
        memory_blocks = 2 * ARGON2_SYNC_POINTS * parallelism;
    }
    uint32_t segment_length = memory_blocks / (parallelism * ARGON2_SYNC_POINTS);
    memory_blocks = segment_length * (parallelism * ARGON2_SYNC_POINTS);
    uint32_t lane_length = segment_length * ARGON2_SYNC_POINTS;

    argon2_block *memory = (argon2_block *)calloc(memory_blocks, sizeof(argon2_block));
    if (!memory) {
        return -2;
    }

    // 计算初始 H0 (64 bytes)
    uint8_t blockhash[ARGON2_PREHASH_SEED_LENGTH];
    blake2b_state S;
    blake2b_init(&S, ARGON2_PREHASH_DIGEST_LENGTH);
    blake2b_update_u32(&S, parallelism);
    blake2b_update_u32(&S, (uint32_t)out_len);
    blake2b_update_u32(&S, memory_kib);
    blake2b_update_u32(&S, iterations);
    blake2b_update_u32(&S, version);
    blake2b_update_u32(&S, type);
    blake2b_update_u32(&S, (uint32_t)pwd_len);
    if (pwd && pwd_len > 0) blake2b_update(&S, pwd, pwd_len);
    blake2b_update_u32(&S, (uint32_t)salt_len);
    blake2b_update(&S, salt, salt_len);
    blake2b_update_u32(&S, 0); // secret len = 0
    blake2b_update_u32(&S, 0); // ad len = 0
    blake2b_final(&S, blockhash);

    // 初始化每条 lane 的第 0、1 号块
    uint8_t blockhash_bytes[ARGON2_BLOCK_SIZE];
    for (uint32_t l = 0; l < parallelism; ++l) {
        store32_le(blockhash + ARGON2_PREHASH_DIGEST_LENGTH, 0);
        store32_le(blockhash + ARGON2_PREHASH_DIGEST_LENGTH + 4, l);
        blake2b_long(blockhash_bytes, ARGON2_BLOCK_SIZE, blockhash, ARGON2_PREHASH_SEED_LENGTH);
        for (int i = 0; i < ARGON2_QWORDS_IN_BLOCK; ++i) {
            memory[l * lane_length + 0].v[i] = load64_le(blockhash_bytes + i * 8);
        }

        store32_le(blockhash + ARGON2_PREHASH_DIGEST_LENGTH, 1);
        store32_le(blockhash + ARGON2_PREHASH_DIGEST_LENGTH + 4, l);
        blake2b_long(blockhash_bytes, ARGON2_BLOCK_SIZE, blockhash, ARGON2_PREHASH_SEED_LENGTH);
        for (int i = 0; i < ARGON2_QWORDS_IN_BLOCK; ++i) {
            memory[l * lane_length + 1].v[i] = load64_le(blockhash_bytes + i * 8);
        }
    }
    secure_zero(blockhash, sizeof(blockhash));

    argon2_instance inst;
    inst.memory = memory;
    inst.passes = iterations;
    inst.memory_blocks = memory_blocks;
    inst.segment_length = segment_length;
    inst.lane_length = lane_length;
    inst.lanes = parallelism;
    inst.type = type;
    inst.version = version;

    // 按 pass -> slice 同步推进，同 slice 内多条 lane 通过 pthread 真正并行计算
    for (uint32_t pass = 0; pass < iterations; ++pass) {
        for (uint32_t slice = 0; slice < ARGON2_SYNC_POINTS; ++slice) {
#ifndef ZEROVAULT_HOST_TEST
            if (parallelism > 1) {
                pthread_t threads[64];
                segment_job jobs[64];
                uint32_t spawned = 0;
                for (uint32_t l = 0; l < parallelism; ++l) {
                    jobs[l].inst = &inst;
                    jobs[l].pass = pass;
                    jobs[l].lane = l;
                    jobs[l].slice = slice;
                    if (pthread_create(&threads[l], NULL, segment_worker, &jobs[l]) == 0) {
                        spawned++;
                    } else {
                        // 线程创建失败则直接在当前线程回退执行
                        fill_segment(&inst, pass, l, slice);
                        threads[l] = 0;
                    }
                }
                for (uint32_t l = 0; l < parallelism; ++l) {
                    if (spawned > 0 && threads[l] != 0) {
                        pthread_join(threads[l], NULL);
                    }
                }
            } else {
                fill_segment(&inst, pass, 0, slice);
            }
#else
            for (uint32_t l = 0; l < parallelism; ++l) {
                fill_segment(&inst, pass, l, slice);
            }
#endif
        }
    }

    // 汇总全部 lane 末尾块 XOR
    argon2_block final_block = memory[lane_length - 1];
    for (uint32_t l = 1; l < parallelism; ++l) {
        const argon2_block *last_in_lane = &memory[l * lane_length + lane_length - 1];
        for (int i = 0; i < ARGON2_QWORDS_IN_BLOCK; ++i) {
            final_block.v[i] ^= last_in_lane->v[i];
        }
    }

    for (int i = 0; i < ARGON2_QWORDS_IN_BLOCK; ++i) {
        store64_le(blockhash_bytes + i * 8, final_block.v[i]);
    }
    blake2b_long(out, out_len, blockhash_bytes, ARGON2_BLOCK_SIZE);

    secure_zero(blockhash_bytes, sizeof(blockhash_bytes));
    secure_zero(&final_block, sizeof(final_block));
    secure_zero(memory, (size_t)memory_blocks * sizeof(argon2_block));
    free(memory);
    return 0;
}

#ifndef ZEROVAULT_HOST_TEST
JNIEXPORT jbyteArray JNICALL
Java_com_zerovault_app_crypto_NativeArgon2_nativeDerive(
    JNIEnv *env,
    jobject thiz,
    jint type,
    jint version,
    jint iterations,
    jint memoryKiB,
    jint parallelism,
    jbyteArray passwordArr,
    jbyteArray saltArr,
    jint hashLength
) {
    (void)thiz;
    if (!passwordArr || !saltArr || hashLength < 16 || hashLength > 1024) {
        return NULL;
    }

    jsize pwd_len = (*env)->GetArrayLength(env, passwordArr);
    jsize salt_len = (*env)->GetArrayLength(env, saltArr);
    jbyte *pwd_bytes = (*env)->GetByteArrayElements(env, passwordArr, NULL);
    jbyte *salt_bytes = (*env)->GetByteArrayElements(env, saltArr, NULL);
    uint8_t *out = (uint8_t *)malloc((size_t)hashLength);

    jbyteArray result = NULL;
    if (pwd_bytes && salt_bytes && out) {
        int rc = zv_argon2_hash(
            (uint32_t)type,
            (uint32_t)version,
            (uint32_t)iterations,
            (uint32_t)memoryKiB,
            (uint32_t)parallelism,
            (const uint8_t *)pwd_bytes, (size_t)pwd_len,
            (const uint8_t *)salt_bytes, (size_t)salt_len,
            out, (size_t)hashLength
        );
        if (rc == 0) {
            result = (*env)->NewByteArray(env, hashLength);
            if (result) {
                (*env)->SetByteArrayRegion(env, result, 0, hashLength, (const jbyte *)out);
            }
        }
    }

    if (out) {
        secure_zero(out, (size_t)hashLength);
        free(out);
    }
    if (pwd_bytes) (*env)->ReleaseByteArrayElements(env, passwordArr, pwd_bytes, JNI_ABORT);
    if (salt_bytes) (*env)->ReleaseByteArrayElements(env, saltArr, salt_bytes, JNI_ABORT);
    return result;
}
#endif
