#include "uyvy.hpp"
#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <exception>
#include <cstdio>
#include <cstring>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>
#include <stdexcept>

namespace sl { namespace {
size_t systemPageBytes(){
    long bytes=sysconf(_SC_PAGESIZE);
    if(bytes<4096||bytes>65536||(bytes&(bytes-1)))throw std::runtime_error("unsupported cache page size");
    return size_t(bytes);
}
inline uint64_t monotonicNs(){
    struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);
    return uint64_t(t.tv_sec)*1000000000ULL+uint64_t(t.tv_nsec);
}
inline uint8_t clip(int x){return uint8_t(x<0?0:x>255?255:x);}
// Branchless 1-cycle [0,255] clamp on ARMv7-A (base ISA, zero NEON).
inline uint32_t satU8(int x){
#if defined(__ARM_ARCH_7A__)
    uint32_t r;
    __asm__("usat %0, #8, %1" : "=r"(r) : "r"(x));
    return r;
#else
    return clip(x);
#endif
}
// Bit-exact lossless entry: R8 (0..7) | G8 (8..15) | B8 (16..23) | ~Y8 (24..31).
// The chroma of a pair is an exact integer function of the two graded RGB
// values, so it is summed at lookup instead of being stored with 24-bit terms.
// Black is 0xFF000000 and zero would mean RGB 0 with Y 255, which no colour
// has: an untouched zero page therefore reads as "not computed yet".
inline uint32_t pack(const uint8_t* rgb){
    const int r=rgb[0],g=rgb[1],b=rgb[2];
    const uint32_t y=clip((19595*r+38470*g+7471*b+32768)>>16);
    return uint32_t(r)|(uint32_t(g)<<8)|(uint32_t(b)<<16)|((y^255U)<<24);
}
// FastYuvTable entry: graded minus source, one signed byte per UYVY lane
// (U, Y, V, Y). The delta is added to the source pixel, so detail finer than
// the table grid passes through instead of being quantized away.
inline int32_t clampDelta(int x){return x<-128?-128:x>127?127:x;}
inline uint32_t packDelta(const uint8_t* rgb,int y,int u,int v){
    const int r=rgb[0],g=rgb[1],b=rgb[2];
    const uint32_t dy=uint8_t(clampDelta(clip((19595*r+38470*g+7471*b+32768)>>16)-y));
    const uint32_t du=uint8_t(clampDelta(clip(((-11059*r-21709*g+32768*b+32768)>>16)+128)-u));
    const uint32_t dv=uint8_t(clampDelta(clip(((32768*r-27439*g-5329*b+32768)>>16)+128)-v));
    return du|(dy<<8)|(dv<<16)|(dy<<24);
}
// ARMv6/v7 base integer media instructions (no NEON, zero NEON ELF attributes),
// with bit-exact portable C++ fallbacks for v5TE and host builds.
inline uint32_t uqadd8(uint32_t a,uint32_t b){
#if defined(__ARM_ARCH_7A__)
    uint32_t r;
    __asm__("uqadd8 %0, %1, %2" : "=r"(r) : "r"(a), "r"(b));
    return r;
#else
    unsigned b0=(a&255U)+(b&255U);if(b0>255U)b0=255U;
    unsigned b1=((a>>8)&255U)+((b>>8)&255U);if(b1>255U)b1=255U;
    unsigned b2=((a>>16)&255U)+((b>>16)&255U);if(b2>255U)b2=255U;
    unsigned b3=(a>>24)+(b>>24);if(b3>255U)b3=255U;
    return b0|(b1<<8)|(b2<<16)|(b3<<24);
#endif
}
// Signed halving add per byte (floor).
inline uint32_t shadd8(uint32_t a,uint32_t b){
#if defined(__ARM_ARCH_7A__)
    uint32_t r;
    __asm__("shadd8 %0, %1, %2" : "=r"(r) : "r"(a), "r"(b));
    return r;
#else
    uint32_t r=0;
    for(int k=0;k<32;k+=8){
        const int sum=int(int8_t(a>>k))+int(int8_t(b>>k));
        r|=uint32_t(uint8_t((sum+256)/2-128))<<k;
    }
    return r;
#endif
}
// Unsigned bytes plus signed deltas, clamped to [0,255]: flipping the top bit
// maps the unsigned range onto the signed one that QADD8 saturates.
inline uint32_t addDelta8(uint32_t pixels,uint32_t delta,uint32_t flip){
#if defined(__ARM_ARCH_7A__)
    uint32_t r; // three single-cycle instructions
    __asm__("eor %0, %1, %3\n\tqadd8 %0, %0, %2\n\teor %0, %0, %3" : "=&r"(r) : "r"(pixels), "r"(delta), "r"(flip));
    return r;
#else
    (void)flip;
    uint32_t r=0;
    for(int k=0;k<32;k+=8)r|=uint32_t(clip(int((pixels>>k)&255U)+int(int8_t(delta>>k))))<<k;
    return r;
#endif
}
inline uint32_t uxtb16(uint32_t a){
#if defined(__ARM_ARCH_7A__)
    uint32_t r;
    __asm__("uxtb16 %0, %1" : "=r"(r) : "r"(a));
    return r;
#else
    return a&0x00FF00FFU;
#endif
}
inline unsigned fastUv7(uint32_t d){
#if defined(__ARM_ARCH_7A__)
    uint32_t u,v;
    __asm__("ubfx %0, %2, #1, #7\n\tubfx %1, %2, #17, #7" : "=&r"(u), "=r"(v) : "r"(d));
    return (u<<7)|v;
#else
    return ((d&0xFEU)<<6)|((d>>17)&0x7FU);
#endif
}
// (sum + lo(xy)*lo(k) + hi(xy)*hi(k)) with signed halfword products.
inline int32_t dualMla(uint32_t xy,uint32_t k,int32_t sum){
#if defined(__ARM_ARCH_7A__)
    int32_t r;
    __asm__("smlad %0, %1, %2, %3" : "=r"(r) : "r"(xy), "r"(k), "r"(sum));
    return r;
#else
    return int32_t(xy&0xFFFFU)*int16_t(k&0xFFFFU)+int32_t(xy>>16)*int16_t(k>>16)+sum;
#endif
}
// (sum + lo(x)*lo(k)) and (sum + lo(x)*hi(k)).
inline int32_t mlaLow(uint32_t x,uint32_t k,int32_t sum){
#if defined(__ARM_ARCH_7A__)
    int32_t r;
    __asm__("smlabb %0, %1, %2, %3" : "=r"(r) : "r"(x), "r"(k), "r"(sum));
    return r;
#else
    return int32_t(x)*int16_t(k&0xFFFFU)+sum;
#endif
}
inline int32_t mlaHigh(uint32_t x,uint32_t k,int32_t sum){
#if defined(__ARM_ARCH_7A__)
    int32_t r;
    __asm__("smlabt %0, %1, %2, %3" : "=r"(r) : "r"(x), "r"(k), "r"(sum));
    return r;
#else
    return int32_t(x)*int16_t(k>>16)+sum;
#endif
}
// clamp(x >> 17, 0, 255); callers keep x >> 17 in [-1, 254].
inline uint32_t satShift17(int32_t x){
#if defined(__ARM_ARCH_7A__)
    uint32_t r;
    __asm__("usat %0, #8, %1, asr #17" : "=r"(r) : "r"(x));
    return r;
#else
    return x<0?0U:uint32_t(x)>>17;
#endif
}
// The top bytes of a and b as 0x00bb00aa.
inline uint32_t topBytes(uint32_t a,uint32_t b){
#if defined(__ARM_ARCH_7A__)
    uint32_t r;
    __asm__("pkhtb %0, %2, %1, asr #16\n\tuxtb16 %0, %0, ror #8" : "=r"(r) : "r"(a), "r"(b));
    return r;
#else
    return (a>>24)|((b>>24)<<16);
#endif
}
// Coefficients of 255-U and 255-V over the summed RGB of a pair. Working on
// the complement keeps every coefficient inside a signed halfword and matches
// the stored ~Y, so a single NOT at the end restores all four bytes.
struct PairCoefficients {
    uint32_t u,v,g;
    int32_t round;
    PairCoefficients():u(0x80002B33U),v(0x14D18000U),g((27439U<<16)|21709U),round(0xFEFFFF){
        // Opaque to the optimizer: four registers instead of rebuilding the
        // constants for every pair.
        __asm__("" : "+r"(u), "+r"(v), "+r"(g), "+r"(round));
    }
};
// Other workers may be filling the same block. An entry is one aligned word
// that is either zero or final, so a relaxed load needs no lock or snapshot.
inline uint32_t entryAt(const uint32_t* block,uint32_t y){return __atomic_load_n(block+y,__ATOMIC_RELAXED);}
// Double-buffered 128-byte burst read from uncached Sony DeviceMemory on ARMv7
// VFPv3-D16 (no NEON): back-to-back vldmia {d0-d7} and {d8-d15} keep two 64B AXI
// read bursts in flight before storing to the 64B-aligned L1 staging row.
// Falls back cleanly to memcpy on ARMv5TE, host, unaligned rows, and trailing bytes.
SL_HOT_NOINLINE_ALIGN void copyFromDevice(uint8_t* dst,const uint8_t* src,size_t bytes){
#if defined(__ARM_ARCH_7A__) && defined(__VFP_FP__) && !defined(__SOFTFP__)
    if(bytes>=64){
        const size_t lead=(8U-(reinterpret_cast<uintptr_t>(src)&7U))&7U;
        if(lead){memcpy(dst,src,lead);dst+=lead;src+=lead;bytes-=lead;}
        if((reinterpret_cast<uintptr_t>(dst)&3U)==0&&bytes>=64){
            const uint8_t* s=src;
            uint8_t* d=dst;
            size_t blocks128=bytes>>7;
            if(blocks128){
                bytes&=127U;
                __asm__ __volatile__(
                    "1:\n\t"
                    "vldmia %[s]!, {d0-d7}\n\t"
                    "vldmia %[s]!, {d8-d15}\n\t"
                    "subs %[n], %[n], #1\n\t"
                    "vstmia %[d]!, {d0-d7}\n\t"
                    "vstmia %[d]!, {d8-d15}\n\t"
                    "bne 1b\n\t"
                    : [s] "+r"(s), [d] "+r"(d), [n] "+r"(blocks128)
                    :
                    : "d0","d1","d2","d3","d4","d5","d6","d7",
                      "d8","d9","d10","d11","d12","d13","d14","d15","cc","memory");
            }
            if(bytes>=64){
                bytes-=64;
                __asm__ __volatile__(
                    "vldmia %[s]!, {d0-d7}\n\t"
                    "vstmia %[d]!, {d0-d7}\n\t"
                    : [s] "+r"(s), [d] "+r"(d)
                    :
                    : "d0","d1","d2","d3","d4","d5","d6","d7","memory");
            }
            src=s;dst=d;
        }
    }
    if(bytes)memcpy(dst,src,bytes);
#else
    memcpy(dst,src,bytes);
#endif
}
// 64-byte burst writeback from L1 staging row to uncached Sony DeviceMemory on
// ARMv7 VFPv3-D16 (caller-saved d0-d7 only, zero NEON). Replaces Bionic memcpy
// with aligned 8x64-bit AXI write bursts.
SL_HOT_NOINLINE_ALIGN void copyToDevice(uint8_t* dst,const uint8_t* src,size_t bytes){
#if defined(__ARM_ARCH_7A__) && defined(__VFP_FP__) && !defined(__SOFTFP__)
    if(bytes>=64){
        const size_t lead=(8U-(reinterpret_cast<uintptr_t>(dst)&7U))&7U;
        if(lead){memcpy(dst,src,lead);dst+=lead;src+=lead;bytes-=lead;}
        if((reinterpret_cast<uintptr_t>(src)&3U)==0&&bytes>=64){
            size_t blocks=bytes>>6;
            bytes&=63U;
            const uint8_t* s=src;
            uint8_t* d=dst;
            __asm__ __volatile__(
                "1:\n\t"
                "vldmia %[s]!, {d0-d7}\n\t"
                "subs %[n], %[n], #1\n\t"
                "vstmia %[d]!, {d0-d7}\n\t"
                "bne 1b\n\t"
                : [s] "+r"(s), [d] "+r"(d), [n] "+r"(blocks)
                :
                : "d0","d1","d2","d3","d4","d5","d6","d7","cc","memory");
            src=s;dst=d;
        }
    }
    if(bytes)memcpy(dst,src,bytes);
#else
    memcpy(dst,src,bytes);
#endif
}
struct EntryPair { uint32_t a,b; };
// Keep the rare, arithmetic-heavy fallback out of the ARM lookup loop.
__attribute__((noinline)) EntryPair uncachedPair(const Lut& lut,const uint8_t* p){
    int u=int(p[0])-128,v=int(p[2])-128;
    int r=(91881*v+32768)>>16,g=(-22554*u-46802*v+32768)>>16,blue=(116130*u+32768)>>16;
    uint8_t rgb[6];for(int k=0;k<2;k++){int y=p[k*2+1];rgb[k*3]=clip(y+r);rgb[k*3+1]=clip(y+g);rgb[k*3+2]=clip(y+blue);}
    lut.apply(rgb,2);
    return EntryPair{pack(rgb),pack(rgb+3)};
}
// Work outside the lookup loop, counted per worker in the miss path only, so the
// first photo (which computes most colors) can be told from the later ones.
struct MissStats {
    uint64_t fills,uncached,sampledNs;
    // Two clock reads per fill would show in the result: one fill in 16 is timed.
    static const uint64_t SAMPLE=16;
    MissStats():fills(0),uncached(0),sampledNs(0){}
};
struct CachedRowContext {
    const Lut* lut;
    YuvLutTable* table;
    uint8_t* denied;
    const uint32_t* base;
    MissStats* stats;
};
// Compact 6-instruction ARMv7 equivalent of YuvLutTable::key(rawUv&255, rawUv>>16),
// avoiding constant-pool loads and extra register clobbers in cachedRow.
inline unsigned tileKeyRawUv(uint32_t rawUv){
#if defined(__ARM_ARCH_7A__)
    uint32_t r,t;
    __asm__(
        "lsr %1, %2, #16\n\t"
        "bic %0, %1, #1\n\t"
        "add %0, %0, %1\n\t"
        "and %1, %2, #0xFE\n\t"
        "orr %0, %0, %1, lsl #8\n\t"
        "bfi %0, %2, #1, #1"
        : "=&r"(r), "=&r"(t) : "r"(rawUv)
    );
    return r;
#else
    return YuvLutTable::key(rawUv&255U,rawUv>>16);
#endif
}
inline unsigned lumaMask(uint32_t input){
    return (1U<<((input>>13)&7U))|(1U<<(input>>29));
}
inline uint32_t packCachedPair(const PairCoefficients& k,uint32_t a,uint32_t b){
    // Per-pixel reference: U = (65536 + sum(-11059R - 21709G + 32768B + 0x800000)) >> 17,
    // clamped to 255 (V likewise). 255-U is this sum with the signs flipped.
    const uint32_t rb=uxtb16(a)+uxtb16(b);
    const uint32_t g=((a>>8)&255U)+((b>>8)&255U);
    const uint32_t u=satShift17(dualMla(rb,k.u,mlaLow(g,k.g,k.round)));
    const uint32_t v=satShift17(dualMla(rb,k.v,mlaHigh(g,k.g,k.round)));
    uint32_t output=~(u|(v<<16)|(topBytes(a,b)<<8));
#if __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
    output=__builtin_bswap32(output);
#endif
    return output;
}
// Rare path, out of the lookup loop: compute the missing blocks, or the pair
// itself when the table budget cannot hold them.
__attribute__((noinline)) void missedPairWrite(const CachedRowContext& ctx,uint8_t* p,uint32_t input){
    const unsigned uv=tileKeyRawUv(uxtb16(input));
    const uint32_t* const block=ctx.base+(size_t(uv)<<8);
    EntryPair pair{entryAt(block,(input>>8)&255U),entryAt(block,input>>24)};
    if(!pair.a||!pair.b){
        bool filled=false;
        if(!ctx.denied[uv]){
            const bool timed=ctx.stats->fills%MissStats::SAMPLE==0;
            const uint64_t begin=timed?monotonicNs():0;
            filled=ctx.table->ensure(*ctx.lut,uv,lumaMask(input));
            if(filled){
                ctx.stats->fills++;
                if(timed)ctx.stats->sampledNs+=monotonicNs()-begin;
            }
        }
        if(filled)pair=EntryPair{entryAt(block,(input>>8)&255U),entryAt(block,input>>24)};
        else{
            ctx.denied[uv]=1;ctx.stats->uncached++;
            pair=uncachedPair(*ctx.lut,p);
        }
    }
    const uint32_t out=packCachedPair(PairCoefficients(),pair.a,pair.b);
    memcpy(p,&out,sizeof(out));
}
// Pin the lossless lookup loop to a 64-byte boundary so unrelated link layout
// changes cannot shift its I-cache / branch-target alignment. Two UYVY pairs
// (4 pixels) per iteration; pairs that share their chroma resolve one block.
SL_HOT_NOINLINE_ALIGN void cachedRow(const CachedRowContext& ctx,uint8_t* row,int width,uint64_t& sameUvTotal){
    const uint32_t* const base=ctx.base;
    const PairCoefficients k;
    uint32_t rowSameUv=0U;
    uint8_t* p=row;
    uint8_t* const end2=row+(size_t(width&~3)*2);
    for(;p!=end2;p+=8){
        uint32_t in0,in1;
        memcpy(&in0,p,sizeof(in0));
        memcpy(&in1,p+4,sizeof(in1));
#if __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
        in0=__builtin_bswap32(in0);in1=__builtin_bswap32(in1);
#endif
        const unsigned rawUv0=uxtb16(in0),rawUv1=uxtb16(in1);
        const uint32_t* const blk0=base+(size_t(tileKeyRawUv(rawUv0))<<8);
        const uint32_t* blk1=blk0;
        if(rawUv0==rawUv1)rowSameUv++;
        else{
            blk1=base+(size_t(tileKeyRawUv(rawUv1))<<8);
            __builtin_prefetch(blk1+((in1>>8)&255U),0,0);
        }
        const uint32_t a0=entryAt(blk0,(in0>>8)&255U),b0=entryAt(blk0,in0>>24);
        const uint32_t a1=entryAt(blk1,(in1>>8)&255U),b1=entryAt(blk1,in1>>24);
        if(__builtin_expect(!a0||!b0||!a1||!b1,0)){
            missedPairWrite(ctx,p,in0);
            missedPairWrite(ctx,p+4,in1);
            continue;
        }
        const uint32_t out0=packCachedPair(k,a0,b0);
        memcpy(p,&out0,sizeof(out0));
        const uint32_t out1=packCachedPair(k,a1,b1);
        memcpy(p+4,&out1,sizeof(out1));
    }
    if(width&2){
        uint32_t input;memcpy(&input,p,sizeof(input));
#if __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
        input=__builtin_bswap32(input);
#endif
        const uint32_t* const blk=base+(size_t(tileKeyRawUv(uxtb16(input)))<<8);
        const uint32_t a=entryAt(blk,(input>>8)&255U),b=entryAt(blk,input>>24);
        if(__builtin_expect(a&&b,1)){
            const uint32_t out=packCachedPair(k,a,b);
            memcpy(p,&out,sizeof(out));
        }else missedPairWrite(ctx,p,input);
    }
    sameUvTotal+=rowSameUv;
}
struct FastRowContext {
    const Lut* lut;
    FastYuvTable* table;
};
__attribute__((noinline)) int fastMissD(const FastRowContext& ctx,int16_t* localSlot,uint32_t d){
    const unsigned uv7=fastUv7(d);
    const int16_t idx=ctx.table->ensureSlot(*ctx.lut,uv7);
    localSlot[uv7]=idx;
    return int(idx);
}
__attribute__((noinline)) uint32_t fastMissPair(const FastRowContext& ctx,int16_t* localSlot,uint32_t d0,uint32_t d1){
    const unsigned uv0=fastUv7(d0),uv1=fastUv7(d1);
    int16_t s0=localSlot[uv0];
    if(s0<0){s0=ctx.table->ensureSlot(*ctx.lut,uv0);localSlot[uv0]=s0;}
    int16_t s1=localSlot[uv1];
    if(s1<0){s1=ctx.table->ensureSlot(*ctx.lut,uv1);localSlot[uv1]=s1;}
    return uint32_t(uint16_t(s0))|(uint32_t(uint16_t(s1))<<16);
}
// Two UYVY pairs per iteration, no multiply and no interpolation. The 2x2
// ordered dither only picks the grid point (its mean equals the source value);
// the delta found there is applied to the undithered pixel. FlatChroma tables
// (black and white, single tone) hold deltas from neutral instead, so nothing
// of the source chroma reaches the result.
template<bool FlatChroma>
inline uint32_t fastPair(const uint32_t* block,uint32_t input,uint32_t dithered,uint32_t flip){
    const uint32_t a=block[(dithered>>10)&0x3FU],b=block[dithered>>26];
    const uint32_t delta=uxtb16(shadd8(a,b))|(a&0x0000FF00U)|(b&0xFF000000U);
    if(FlatChroma)input=(input&0xFF00FF00U)|0x00800080U;
    return addDelta8(input,delta,flip);
}
template<bool FlatChroma>
SL_HOT_NOINLINE_ALIGN void fastRow(const FastRowContext& ctx,int16_t* localSlot,
                                   uint8_t* row,int width,int rowIndex){
    const uint32_t* const pool=ctx.table->pool();
    const uint32_t dither0=(rowIndex&1)?0x01000301U:0x02010000U;
    const uint32_t dither1=dither0^0x00010001U;
    uint32_t flip=0x80808080U;
#if defined(__ARM_ARCH_7A__)
    __asm__("" : "+r"(flip)); // keep the constant in one register
#endif
    uint8_t* p=row;
    uint8_t* const end2=row+(size_t(width&~3)*2);
    for(;p!=end2;p+=8){
        uint32_t in0,in1;
        memcpy(&in0,p,sizeof(in0));
        memcpy(&in1,p+4,sizeof(in1));
#if __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
        in0=__builtin_bswap32(in0);in1=__builtin_bswap32(in1);
#endif
        const uint32_t d0=uqadd8(in0,dither0);
        const uint32_t d1=uqadd8(in1,dither1);
        int s0=localSlot[fastUv7(d0)];
        int s1=localSlot[fastUv7(d1)];
        if(__builtin_expect((s0|s1)<0,0)){
            const uint32_t fixed=fastMissPair(ctx,localSlot,d0,d1);
            s0=int(fixed&0xFFFFU);
            s1=int(fixed>>16);
        }
        uint32_t out0=fastPair<FlatChroma>(pool+(size_t(unsigned(s0))<<6),in0,d0,flip);
        uint32_t out1=fastPair<FlatChroma>(pool+(size_t(unsigned(s1))<<6),in1,d1,flip);
#if __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
        out0=__builtin_bswap32(out0);out1=__builtin_bswap32(out1);
#endif
        memcpy(p,&out0,sizeof(out0));
        memcpy(p+4,&out1,sizeof(out1));
    }
    if(width&2){
        uint32_t input;memcpy(&input,p,sizeof(input));
#if __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
        input=__builtin_bswap32(input);
#endif
        const uint32_t d=uqadd8(input,dither0);
        int s=localSlot[fastUv7(d)];
        if(__builtin_expect(s<0,0))s=fastMissD(ctx,localSlot,d);
        uint32_t output=fastPair<FlatChroma>(pool+(size_t(unsigned(s))<<6),input,d,flip);
#if __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
        output=__builtin_bswap32(output);
#endif
        memcpy(p,&output,sizeof(output));
    }
}
// L1-resident (3 KiB) chroma lookup tables for zero-multiply BT.601 YCbCr->RGB.
// Exact integer decomposition of:
//   r = yy + ((91881*(v-128) + 32768) >> 16)
//   g = yy + ((-22554*(u-128) - 46802*(v-128) + 32768) >> 16)
//   b = yy + ((116130*(u-128) + 32768) >> 16)
struct PreviewYuvTables {
    int16_t crToR[256];
    int16_t cbToB[256];
    int32_t cbToG[256];
    int32_t crToG[256];
    PreviewYuvTables(){
        for(int i=0;i<256;i++){
            const int d=i-128;
            crToR[i]=int16_t((91881*d+32768)>>16);
            cbToB[i]=int16_t((116130*d+32768)>>16);
            cbToG[i]=-22554*d;
            crToG[i]=-46802*d+32768;
        }
    }
};
static const PreviewYuvTables kPreviewYuvTables;
// Word-packed zero-multiply BT.601 UYVY->RGBA review sampler (bit-exact with
// bytewise formula): one 32-bit load per UYVY pair, L1 table lookups, branchless
// ARMv7 usat saturation, and one 32-bit RGBA store per preview pixel.
SL_HOT_NOINLINE_ALIGN void previewRow(const uint8_t* row,uint8_t* out,int outWidth,const uint32_t* sourceCode){
    const int16_t* const crToR=kPreviewYuvTables.crToR;
    const int16_t* const cbToB=kPreviewYuvTables.cbToB;
    const int32_t* const cbToG=kPreviewYuvTables.cbToG;
    const int32_t* const crToG=kPreviewYuvTables.crToG;
    for(int x=0;x<outWidth;x++){
        const uint32_t code=sourceCode[x];
        uint32_t pair;memcpy(&pair,row+(code&~1U),sizeof(pair));
#if __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
        pair=__builtin_bswap32(pair);
#endif
        const int yy=int((code&1U)?(pair>>24):((pair>>8)&255U));
        const unsigned u=pair&255U,v=(pair>>16)&255U;
        const uint32_t r=satU8(yy+int(crToR[v]));
        const uint32_t g=satU8(yy+((cbToG[u]+crToG[v])>>16));
        const uint32_t b=satU8(yy+int(cbToB[u]));
        uint32_t pixel=r|(g<<8)|(b<<16)|0xFF000000U;
#if __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
        pixel=__builtin_bswap32(pixel);
#endif
        memcpy(out+size_t(x)*4,&pixel,sizeof(pixel));
    }
}
static inline void histogramRow(const uint8_t* rgba,int width,int step,int (&bins)[128]){
    for(int x=step/2;x<width;x+=step){
        const uint8_t* p=rgba+size_t(x)*4;
        ++bins[(77*p[0]+150*p[1]+29*p[2]+128)>>9];
    }
}
struct Work {
    const Lut* lut;
    uint8_t* data;
    int width,height;
    volatile int* nextRow;
    size_t stride;
    bool staged;
    YuvLutTable* table;
    FastYuvTable* fastTable;
    const int16_t* fastSnapshot;
    const PreviewTarget *preview,*sourcePreview;
    const uint32_t* previewCode;
    sl::UyvyRegion region;
    int histStep;
    bool wantGradedHist,wantSourceHist;
    bool measure;
    uint64_t copyInNs,gradeNs,copyOutNs,previewNs,workerNs;
    uint64_t pairs,sameUv;
    uint64_t fills,uncached,fillNs;
    int gradedBins[128];
    int sourceBins[128];
    char error[160];
};
SL_HOT_ALIGN void* run(void* opaque){Work& w=*static_cast<Work*>(opaque);
    try{std::vector<uint8_t> rgb(w.table||w.fastTable?0:size_t(w.width)*3);
        // 64-byte aligned staging buffer so copyFromDevice always hits the
        // VFPv3-D16 64B burst loop on aligned device rows.
        std::vector<uint8_t> cached(w.staged?size_t(w.width)*2+64:0);
        uint8_t* alignedRow=w.staged
            ?reinterpret_cast<uint8_t*>((reinterpret_cast<uintptr_t>(cached.data())+63U)&~uintptr_t(63U))
            :nullptr;
        std::vector<uint8_t> denied;
        std::vector<int16_t> localSlot;
        if(w.fastTable){localSlot.assign(w.fastSnapshot,w.fastSnapshot+FastYuvTable::KEYS);}
        else if(w.table)denied.assign(65536,0);
        MissStats misses;
        const CachedRowContext cachedCtx{w.lut,w.table,denied.data(),w.table?w.table->block(0):nullptr,&misses};
        const FastRowContext fastCtx{w.lut,w.fastTable};
        const int chunkRows=32;
        uint64_t copyInNs=0,gradeNs=0,copyOutNs=0,previewNs=0,sameUv=0,processedRows=0;
        uint64_t t=w.measure?monotonicNs():0;
        const uint64_t workerStart=t;
        for(;;){
            const int chunkBegin=__sync_fetch_and_add(w.nextRow,chunkRows);
            if(chunkBegin>=w.height)break;
            const int chunkEnd=std::min(chunkBegin+chunkRows,w.height);
            processedRows+=uint64_t(chunkEnd-chunkBegin);
            int previewY=w.preview
                ?int((int64_t(std::max(0,chunkBegin-w.region.y))*w.preview->height+w.region.height-1)/w.region.height)
                :0;
            int nextHistY=-1;
            if(w.preview&&w.histStep>0){
                const int half=w.histStep/2;
                nextHistY=previewY<=half?half:half+((previewY-half+w.histStep-1)/w.histStep)*w.histStep;
            }
            for(int y=chunkBegin;y<chunkEnd;++y){uint8_t* device=w.data+size_t(y)*w.stride;uint8_t* row=w.staged?alignedRow:device;
                if(w.staged){
                    copyFromDevice(row,device,size_t(w.width)*2);
                    if(w.measure){uint64_t now=monotonicNs();copyInNs+=now-t;t=now;}
                }
                const bool samples=w.preview&&previewY<w.preview->height
                    && w.region.y+previewY*w.region.height/w.preview->height==y;
                const bool histRow=samples&&previewY==nextHistY;
                if(samples&&w.sourcePreview){
                    uint8_t* outRow=w.sourcePreview->rgba+size_t(previewY)*w.sourcePreview->stride;
                    previewRow(row+w.region.x*2,outRow,w.preview->width,w.previewCode);
                    if(histRow&&w.wantSourceHist)histogramRow(outRow,w.preview->width,w.histStep,w.sourceBins);
                    if(w.measure){uint64_t now=monotonicNs();previewNs+=now-t;t=now;}
                }
                if(w.fastTable){
                    if(w.fastTable->flatChroma())fastRow<true>(fastCtx,localSlot.data(),row,w.width,y);
                    else fastRow<false>(fastCtx,localSlot.data(),row,w.width,y);
                }
                else if(w.table){cachedRow(cachedCtx,row,w.width,sameUv);}else{
                for(int x=0;x<w.width;x+=2){const uint8_t* p=row+x*2;
                    int u=int(p[0])-128,v=int(p[2])-128;
                    int r=(91881*v+32768)>>16,g=(-22554*u-46802*v+32768)>>16,b=(116130*u+32768)>>16;
                    for(int k=0;k<2;++k){int yy=p[k*2+1];uint8_t* q=rgb.data()+(x+k)*3;q[0]=clip(yy+r);q[1]=clip(yy+g);q[2]=clip(yy+b);}
                }
                w.lut->apply(rgb.data(),w.width);
                for(int x=0;x<w.width;x+=2){uint8_t* p=row+x*2;int us=0,vs=0;
                    for(int k=0;k<2;++k){const uint8_t* q=rgb.data()+(x+k)*3;int r=q[0],g=q[1],b=q[2];
                        p[k*2+1]=clip((19595*r+38470*g+7471*b+32768)>>16);
                        us+=-11059*r-21709*g+32768*b;vs+=32768*r-27439*g-5329*b;
                    }
                    p[0]=clip(((us+65536)>>17)+128);p[2]=clip(((vs+65536)>>17)+128);
                }
                }
                if(w.measure){uint64_t now=monotonicNs();gradeNs+=now-t;t=now;}
                if(samples){
                    uint8_t* outRow=w.preview->rgba+size_t(previewY)*w.preview->stride;
                    previewRow(row+w.region.x*2,outRow,w.preview->width,w.previewCode);
                    if(histRow&&w.wantGradedHist)histogramRow(outRow,w.preview->width,w.histStep,w.gradedBins);
                    previewY++;
                    if(histRow)nextHistY+=w.histStep;
                    if(w.measure){uint64_t now=monotonicNs();previewNs+=now-t;t=now;}
                }
                if(w.staged){
                    copyToDevice(device,row,size_t(w.width)*2);
                    if(w.measure){uint64_t now=monotonicNs();copyOutNs+=now-t;t=now;}
                }
            }
        }
        if(w.measure){
            w.copyInNs=copyInNs;w.gradeNs=gradeNs;w.copyOutNs=copyOutNs;w.previewNs=previewNs;
            w.workerNs=t-workerStart;
            w.pairs=processedRows*uint64_t(w.width/2);
            w.sameUv=sameUv;
            w.fills=misses.fills;w.uncached=misses.uncached;w.fillNs=misses.sampledNs*MissStats::SAMPLE;
        }
    }catch(const std::exception& e){snprintf(w.error,sizeof(w.error),"%s",e.what());}
    catch(...){snprintf(w.error,sizeof(w.error),"UYVY worker failed");}return nullptr;
}
struct Build {const Lut* lut;uint32_t* table;uint8_t* ready;const int* indices;int begin,end;unsigned mask;char error[160];};
SL_HOT_ALIGN void* build(void* opaque){Build& b=*static_cast<Build*>(opaque);try{
    for(int i=b.begin;i<b.end;i++){int uv=b.indices[i];
        int u=int(YuvLutTable::keyU(unsigned(uv)))-128,v=int(YuvLutTable::keyV(unsigned(uv)))-128;
        int r=(91881*v+32768)>>16,g=(-22554*u-46802*v+32768)>>16,blue=(116130*u+32768)>>16;
        uint8_t rgb[32*3];unsigned missing=b.mask&~b.ready[uv];
        for(unsigned bit=0;bit<8;bit++)if(missing&(1U<<bit)){
            int first=bit*32;
            for(int j=0;j<32;j++){int y=first+j;rgb[j*3]=clip(y+r);rgb[j*3+1]=clip(y+g);rgb[j*3+2]=clip(y+blue);}
            b.lut->apply(rgb,32);
            for(int j=0;j<32;j++)__atomic_store_n(b.table+size_t(uv)*256+first+j,pack(rgb+j*3),__ATOMIC_RELAXED);
        }
        b.ready[uv]|=missing;
    }
}catch(const std::exception& e){snprintf(b.error,sizeof(b.error),"%s",e.what());}catch(...){snprintf(b.error,sizeof(b.error),"YUV table build failed");}return nullptr;}
}
const size_t YuvLutTable::ENTRY_BYTES;
const size_t YuvLutTable::KEY_BYTES;
const size_t YuvLutTable::TABLE_BYTES;
const size_t FastYuvTable::CHROMA_LEVELS;
const size_t FastYuvTable::KEYS;
const size_t FastYuvTable::Y_LEVELS;
const size_t FastYuvTable::ENTRY_BYTES;
const size_t FastYuvTable::KEY_BYTES;
const size_t FastYuvTable::POOL_BYTES;
const int16_t FastYuvTable::EMPTY;
FastYuvTable::FastYuvTable():pool_(nullptr),nextSlot_(0),fit_(-1),flatChroma_(false){
    std::fill(slot_,slot_+KEYS,EMPTY);
    pthread_mutex_init(&lock_,nullptr);
}
FastYuvTable::~FastYuvTable(){
    if(pool_)munmap(pool_,POOL_BYTES);
    pthread_mutex_destroy(&lock_);
}
void FastYuvTable::init(){
    if(!pool_){
        void* p=mmap(nullptr,POOL_BYTES,PROT_READ|PROT_WRITE,MAP_PRIVATE|MAP_ANONYMOUS,-1,0);
        if(p==MAP_FAILED)throw std::runtime_error("cannot reserve fast YUV table");
        pool_=static_cast<uint32_t*>(p);
    }
}
bool FastYuvTable::suits(const Lut& lut){
    if(fit_>=0)return fit_!=0;
    if(!lut.size())return false;
    // Sample the whole RGB cube once per LUT. The error of a table read is the
    // slope of what it stores times the grid step: |slope-1| for deltas from the
    // source, |slope| for deltas from neutral, so chroma switches at one half.
    const int limit=143,steps=32;
    int worst[2]={0,0};
    int64_t sourceTravel=0,gradedTravel=0;
    uint8_t in[(steps+1)*3],out[(steps+1)*3];
    for(int b=0;b<=steps;b++)for(int g=0;g<=steps;g++){
        for(int r=0;r<=steps;r++){in[r*3]=uint8_t(r*255/steps);in[r*3+1]=uint8_t(g*255/steps);in[r*3+2]=uint8_t(b*255/steps);}
        memcpy(out,in,sizeof(in));
        lut.apply(out,steps+1);
        int last[4]={0,0,0,0};
        for(int r=0;r<=steps;r++){
            const uint8_t *p=in+r*3,*q=out+r*3;
            const int y0=(19595*p[0]+38470*p[1]+7471*p[2])>>16,y1=(19595*q[0]+38470*q[1]+7471*q[2])>>16;
            const int c[4]={(-11059*p[0]-21709*p[1]+32768*p[2])>>16,(32768*p[0]-27439*p[1]-5329*p[2])>>16,
                (-11059*q[0]-21709*q[1]+32768*q[2])>>16,(32768*q[0]-27439*q[1]-5329*q[2])>>16};
            const int luma=std::abs(y1-y0);
            worst[0]=std::max(worst[0],std::max(luma,std::max(std::abs(c[2]-c[0]),std::abs(c[3]-c[1]))));
            worst[1]=std::max(worst[1],std::max(luma,std::max(std::abs(c[2]),std::abs(c[3]))));
            if(r){sourceTravel+=std::abs(c[0]-last[0])+std::abs(c[1]-last[1]);gradedTravel+=std::abs(c[2]-last[2])+std::abs(c[3]-last[3]);}
            memcpy(last,c,sizeof(last));
        }
    }
    // Deltas are signed bytes. Strong looks pass 127 only in the saturated
    // corners of the cube, where clamping costs at most 16 levels here; a LUT
    // that goes further (an inversion, false colour) is graded losslessly.
    // Only RGB colours are sampled. A YCbCr triple outside the RGB cube (say
    // Y 0 with Cb and Cr 255) can clamp further: up to 67 luma levels over all
    // 2^24 triples and 43 LUTs. Six test photos never came near it (at most 20).
    flatChroma_=gradedTravel*2<sourceTravel;
    fit_=worst[flatChroma_?1:0]<=limit?1:0;
    return fit_!=0;
}
void FastYuvTable::snapshot(int16_t* dst) const{
    pthread_mutex_lock(&lock_);
    memcpy(dst,slot_,sizeof(slot_));
    pthread_mutex_unlock(&lock_);
}
size_t FastYuvTable::populatedKeys() const{
    pthread_mutex_lock(&lock_);
    const size_t count=nextSlot_;
    pthread_mutex_unlock(&lock_);
    return count;
}
int16_t FastYuvTable::ensureSlot(const Lut& lut,unsigned uv7){
    if(uv7>=KEYS||!pool_||!lut.size())throw std::runtime_error("invalid fast YUV key");
    pthread_mutex_lock(&lock_);
    int16_t idx=slot_[uv7];
    if(idx==EMPTY){
        try{
            if(nextSlot_>=KEYS)throw std::runtime_error("fast YUV table overflow");
            idx=int16_t(nextSlot_);
            uint32_t* dst=pool_+size_t(idx)*Y_LEVELS;
            const int u=chromaVal(uv7>>7)-128,v=chromaVal(uv7&127U)-128;
            const int r=(91881*v+32768)>>16;
            const int g=(-22554*u-46802*v+32768)>>16;
            const int blue=(116130*u+32768)>>16;
            uint8_t rgb[Y_LEVELS*3];
            for(unsigned level=0;level<Y_LEVELS;level++){
                const int yy=lumaVal(level);
                rgb[level*3]=clip(yy+r);rgb[level*3+1]=clip(yy+g);rgb[level*3+2]=clip(yy+blue);
            }
            lut.apply(rgb,int(Y_LEVELS));
            for(unsigned level=0;level<Y_LEVELS;level++)dst[level]=packDelta(rgb+level*3,lumaVal(level),flatChroma_?128:u+128,flatChroma_?128:v+128);
            slot_[uv7]=idx;
            nextSlot_=uint16_t(idx+1);
        }catch(...){
            pthread_mutex_unlock(&lock_);
            throw;
        }
    }
    pthread_mutex_unlock(&lock_);
    return idx;
}
YuvLutTable::YuvLutTable(size_t budget):rgb_(nullptr),ready_(65536,0),
    pageBytes_(systemPageBytes()),keysPerPage_(pageBytes_/KEY_BYTES),
    pages_(65536/keysPerPage_,0),reserved_(pages_.size(),0),
    usedPages_(0),limitPages_(std::min(budget/pageBytes_,pages_.size())),
    reservedPages_(0),evictedPages_(0),sampledPairs_(0){
    for(int i=0;i<64;i++)pthread_mutex_init(&locks_[i],nullptr);
    pthread_mutex_init(&budgetLock_,nullptr);
}
YuvLutTable::~YuvLutTable(){if(rgb_)munmap(rgb_,bytes());for(int i=0;i<64;i++)pthread_mutex_destroy(&locks_[i]);pthread_mutex_destroy(&budgetLock_);}
void YuvLutTable::init(){if(!rgb_){void* p=mmap(nullptr,TABLE_BYTES,PROT_READ|PROT_WRITE,MAP_PRIVATE|MAP_ANONYMOUS,-1,0);if(p==MAP_FAILED)throw std::runtime_error("cannot reserve YUV cache");rgb_=static_cast<uint32_t*>(p);}}
size_t YuvLutTable::residentBytes() const{return usedPages_*pageBytes_;}
size_t YuvLutTable::populatedEntries() const{
    size_t blocks=0;for(uint8_t mask:ready_)blocks+=__builtin_popcount(unsigned(mask));return blocks*32;
}
void YuvLutTable::populate(const Lut& lut,const std::vector<int>& indices,int workers){
    if(!lut.size()||workers<1||workers>4)throw std::runtime_error("invalid table build");
    if(indices.empty())return;init();Build tasks[4];pthread_t threads[3];int started=0;
    for(int i=0;i<workers;i++)tasks[i]=Build{&lut,rgb_,ready_.data(),indices.data(),int(indices.size()*i/workers),int(indices.size()*(i+1)/workers),255,{0}};
    for(int i=1;i<workers;i++){if(pthread_create(&threads[started],nullptr,sl::build,&tasks[i])){for(int j=0;j<started;j++)pthread_join(threads[j],nullptr);throw std::runtime_error("table worker creation failed");}started++;}
    sl::build(&tasks[0]);for(int i=0;i<started;i++)pthread_join(threads[i],nullptr);
    for(int i=0;i<workers;i++)if(tasks[i].error[0])throw std::runtime_error(tasks[i].error);
}
// Explicit full-table reference path for host tests, outside the lazy-cache budget.
void YuvLutTable::build(const Lut& lut,int workers){
    std::vector<int> indices;for(int i=0;i<65536;i++)indices.push_back(i);populate(lut,indices,workers);
    std::fill(pages_.begin(),pages_.end(),1);usedPages_=pages_.size();
}
bool YuvLutTable::ensure(const Lut& lut,unsigned uv,unsigned lumaMask){
    if(uv>=65536||!rgb_||!lumaMask||lumaMask>255)throw std::runtime_error("invalid cache key");
    pthread_mutex_t* lock=&locks_[uv%64];pthread_mutex_lock(lock);
    if((ready_[uv]&lumaMask)!=lumaMask){
        pthread_mutex_lock(&budgetLock_);size_t page=uv/keysPerPage_;
        if(!pages_[page]){
            // Preserve slots for the current scene's sampled missing colors;
            // rare early pixels must not consume them before those colors arrive.
            if(usedPages_>=limitPages_||(!reserved_[page]&&limitPages_-usedPages_<=reservedPages_)){
                pthread_mutex_unlock(&budgetLock_);pthread_mutex_unlock(lock);return false;
            }
            pages_[page]=1;usedPages_++;
            if(reserved_[page]){reserved_[page]=0;reservedPages_--;}
        }
        pthread_mutex_unlock(&budgetLock_);
        int index=int(uv);Build task{&lut,rgb_,ready_.data(),&index,0,1,lumaMask,{0}};sl::build(&task);
        if(task.error[0]){pthread_mutex_unlock(lock);throw std::runtime_error(task.error);}}
    pthread_mutex_unlock(lock);return true;
}
void YuvLutTable::prepare(const Lut& lut,const uint8_t* image,int width,int height,size_t stride,int workers){
    if(!image||width<2||width%2||height<1||stride<size_t(width)*2)throw std::runtime_error("invalid YUV cache image");
    if(!lut.size()||workers<1||workers>4)throw std::runtime_error("invalid lazy cache parameters");
    init();evictedPages_=0;sampledPairs_=0;reservedPages_=0;
    std::fill(reserved_.begin(),reserved_.end(),0);
    if(!limitPages_||usedPages_<limitPages_)return;

    // No workers may be reading the table during prepare. Sample only while
    // full, before modifying any image pixels; this is an admission/retention
    // hint, never an approximation to the LUT or a change to its fallback.
    // 32K pairs bound the extra device-memory reads independently of resolution.
    std::vector<unsigned> hits(pages_.size(),0);
    const int columns=std::min(width/2,256),rows=std::min(height,128);
    for(int sy=0;sy<rows;sy++){
        size_t y=(size_t(2*sy+1)*height)/(2*rows);
        const uint8_t* row=image+y*stride;
        for(int sx=0;sx<columns;sx++){
            size_t pair=(size_t(2*sx+1)*(width/2))/(2*columns);
            const uint8_t* p=row+pair*4;
            hits[key(p[0],p[2])/keysPerPage_]++;
        }
    }
    sampledPairs_=size_t(columns)*rows;
    std::vector<size_t> resident,missing;
    for(size_t p=0;p<pages_.size();p++){
        if(pages_[p])resident.push_back(p);
        else if(hits[p])missing.push_back(p);
    }
    // Ties keep the resident page, avoiding churn for equally rare colors.
    std::sort(resident.begin(),resident.end(),[&hits](size_t a,size_t b){return hits[a]!=hits[b]?hits[a]<hits[b]:a<b;});
    std::sort(missing.begin(),missing.end(),[&hits](size_t a,size_t b){return hits[a]!=hits[b]?hits[a]>hits[b]:a<b;});
    for(size_t i=0;i<std::min(resident.size(),missing.size());i++){
        size_t old=resident[i],next=missing[i];
        if(hits[next]<=hits[old])break;
        if(madvise(reinterpret_cast<uint8_t*>(rgb_)+old*pageBytes_,pageBytes_,MADV_DONTNEED))
            throw std::runtime_error("YUV cache page release failed");
        std::fill(ready_.begin()+old*keysPerPage_,ready_.begin()+(old+1)*keysPerPage_,0);
        pages_[old]=0;usedPages_--;evictedPages_++;
        reserved_[next]=1;reservedPages_++;
    }
}
bool UyvyRegion::fits(int w,int h) const {
    return x>=0 && y>=0 && x%2==0 && width>=2 && width%2==0 && height>0
        && width<=w && height<=h && x<=w-width && y<=h-height;
}
UyvyRegion UyvyRegion::centered(int w,int h,int targetWidth,int targetHeight) {
    if(w<2 || w%2 || h<1 || targetWidth<1 || targetHeight<1)
        throw std::runtime_error("invalid centered UYVY geometry");
    int cropWidth=w,cropHeight=h;
    const int64_t across=int64_t(w)*targetHeight, down=int64_t(h)*targetWidth;
    if(across>down) cropWidth=std::max(2,int(down/targetHeight)&~1);
    if(across<down) cropHeight=std::max(1,int(across/targetWidth));
    return UyvyRegion{((w-cropWidth)/2)&~1,(h-cropHeight)/2,cropWidth,cropHeight};
}
void review_histogram(const PreviewTarget& preview,int step,int (&bins)[128]) {
    if(step<1)throw std::runtime_error("invalid histogram step");
    for(int y=step/2;y<preview.height;y+=step){
        const uint8_t* row=preview.rgba+size_t(y)*preview.stride;
        for(int x=step/2;x<preview.width;x+=step){
            const uint8_t* p=row+x*4;
            ++bins[(77*p[0]+150*p[1]+29*p[2]+128)>>9];
        }
    }
}
SL_HOT_ALIGN void apply_uyvy(const Lut& lut,uint8_t* data,int width,int height,size_t stride,int workers,bool staged,
                YuvLutTable* table,const PreviewTarget* preview,const PreviewTarget* sourcePreview,
                const UyvyRegion* previewRegion,UyvyProfile* profile,FastYuvTable* fastTable,
                const PreviewHistogram* histogram){
    if(!data||!lut.size()||width<2||width%2||height<1||stride<size_t(width)*2||workers<1||workers>4)throw std::runtime_error("invalid UYVY image");
    if(fastTable&&!fastTable->ready())throw std::runtime_error("uninitialized fast YUV table");
    if(fastTable&&!fastTable->suits(lut))throw std::runtime_error("LUT does not fit the fast table");
    if(!fastTable&&table&&table->bytes()!=YuvLutTable::TABLE_BYTES)throw std::runtime_error("uninitialized YUV table");
    const UyvyRegion region=previewRegion?*previewRegion:UyvyRegion{0,0,width,height};
    if(!region.fits(width,height))throw std::runtime_error("invalid UYVY preview region");
    if(preview&&(!preview->rgba||preview->width<1||preview->height<1||preview->width>region.width||preview->height>region.height||preview->stride<size_t(preview->width)*4))throw std::runtime_error("invalid fused review geometry");
    if(sourcePreview&&(!preview||!sourcePreview->rgba||sourcePreview->width!=preview->width||
            sourcePreview->height!=preview->height||sourcePreview->stride<size_t(preview->width)*4))
        throw std::runtime_error("invalid fused source review geometry");
    const bool wantGradedHist=histogram&&histogram->gradedBins!=nullptr;
    const bool wantSourceHist=histogram&&histogram->sourceBins!=nullptr;
    const int histStep=(wantGradedHist||wantSourceHist)?histogram->step:0;
    if((wantGradedHist||wantSourceHist)&&histStep<1)throw std::runtime_error("invalid histogram step");
    if(wantGradedHist&&!preview)throw std::runtime_error("invalid fused histogram target");
    if(wantSourceHist&&!sourcePreview)throw std::runtime_error("invalid fused source histogram target");
    Work tasks[4];pthread_t threads[3];int started=0;
    YuvLutTable* activeTable=fastTable?nullptr:table;
    std::vector<int16_t> fastSnap(fastTable?FastYuvTable::KEYS:0);
    if(fastTable)fastTable->snapshot(fastSnap.data());
    std::vector<uint32_t> previewCode(preview?preview->width:0);
    for(size_t x=0;x<previewCode.size();x++){
        const uint32_t sx=uint32_t(int(x)*region.width/preview->width);
        previewCode[x]=((sx&~1U)*2U)|(sx&1U);
    }
    const bool measure=profile!=nullptr;
    volatile int nextRow=0;
    for(int i=0;i<workers;++i)
        tasks[i]=Work{&lut,data,width,height,&nextRow,stride,staged,activeTable,fastTable,fastSnap.data(),
                      preview,sourcePreview,previewCode.data(),region,histStep,wantGradedHist,wantSourceHist,
                      measure,0,0,0,0,0,0,0,0,0,0,{0},{0},{0}};
    for(int i=1;i<workers;++i){if(pthread_create(&threads[started],nullptr,run,&tasks[i])){
        for(int j=0;j<started;++j)pthread_join(threads[j],nullptr);throw std::runtime_error("UYVY worker creation failed");}++started;}
    run(&tasks[0]);for(int i=0;i<started;++i)pthread_join(threads[i],nullptr);
    for(int i=0;i<workers;++i)if(tasks[i].error[0])throw std::runtime_error(tasks[i].error);
    if(wantGradedHist){
        for(int i=0;i<workers;++i)for(int b=0;b<128;++b)histogram->gradedBins[b]+=tasks[i].gradedBins[b];
    }
    if(wantSourceHist){
        for(int i=0;i<workers;++i)for(int b=0;b<128;++b)histogram->sourceBins[b]+=tasks[i].sourceBins[b];
    }
    if(profile){
        UyvyProfile out;
        for(int i=0;i<workers;++i){
            double copyIn=tasks[i].copyInNs/1e6,grade=tasks[i].gradeNs/1e6;
            double copyOut=tasks[i].copyOutNs/1e6,prev=tasks[i].previewNs/1e6,wrk=tasks[i].workerNs/1e6;
            out.copyInMaxMs=std::max(out.copyInMaxMs,copyIn);out.copyInSumMs+=copyIn;
            out.gradeMaxMs=std::max(out.gradeMaxMs,grade);out.gradeSumMs+=grade;
            out.copyOutMaxMs=std::max(out.copyOutMaxMs,copyOut);out.copyOutSumMs+=copyOut;
            out.previewMaxMs=std::max(out.previewMaxMs,prev);out.previewSumMs+=prev;
            out.workerMaxMs=std::max(out.workerMaxMs,wrk);out.workerSumMs+=wrk;
            out.pairs+=tasks[i].pairs;out.sameUv+=tasks[i].sameUv;
            out.fills+=tasks[i].fills;out.uncached+=tasks[i].uncached;out.fillSumMs+=tasks[i].fillNs/1e6;
        }
        *profile=out;
    }
}
struct PreviewWork {
    const uint8_t* source;
    int width,height;
    size_t stride;
    uint8_t* rgba;
    int outWidth,outHeight,begin,end;
    size_t outStride;
    const uint32_t* sourceCode;
    char error[160];
};
SL_HOT_ALIGN void* runPreview(void* opaque){
    PreviewWork& w=*static_cast<PreviewWork*>(opaque);
    try{
        std::vector<uint8_t> storage(size_t(w.width)*2+64);
        uint8_t* row=reinterpret_cast<uint8_t*>((reinterpret_cast<uintptr_t>(storage.data())+63U)&~uintptr_t(63U));
        for(int y=w.begin;y<w.end;y++){
            copyFromDevice(row,w.source+size_t(y*w.height/w.outHeight)*w.stride,size_t(w.width)*2);
            previewRow(row,w.rgba+size_t(y)*w.outStride,w.outWidth,w.sourceCode);
        }
    }catch(const std::exception& e){snprintf(w.error,sizeof(w.error),"%s",e.what());}
    catch(...){snprintf(w.error,sizeof(w.error),"UYVY preview worker failed");}
    return nullptr;
}
void preview_uyvy(const uint8_t* source,int width,int height,size_t stride,uint8_t* rgba,int outWidth,int outHeight,size_t outStride,int workers){
    if(!source||!rgba||width<2||width%2||height<1||outWidth<1||outHeight<1||outWidth>width||outHeight>height
            ||stride<size_t(width)*2||outStride<size_t(outWidth)*4||workers<1||workers>4)
        throw std::runtime_error("invalid UYVY preview geometry");
    std::vector<uint32_t> sourceCode(outWidth);
    for(int x=0;x<outWidth;x++){
        const uint32_t sx=uint32_t(x*width/outWidth);
        sourceCode[x]=((sx&~1U)*2U)|(sx&1U);
    }
    const int active=(workers>1&&outHeight>=workers*8)?workers:1;
    PreviewWork tasks[4];pthread_t threads[3];int started=0;
    for(int i=0;i<active;i++)
        tasks[i]=PreviewWork{source,width,height,stride,rgba,outWidth,outHeight,
            outHeight*i/active,outHeight*(i+1)/active,outStride,sourceCode.data(),{0}};
    for(int i=1;i<active;i++){
        if(pthread_create(&threads[started],nullptr,runPreview,&tasks[i])){
            for(int j=0;j<started;j++)pthread_join(threads[j],nullptr);
            throw std::runtime_error("UYVY preview worker creation failed");
        }
        started++;
    }
    runPreview(&tasks[0]);
    for(int i=0;i<started;i++)pthread_join(threads[i],nullptr);
    for(int i=0;i<active;i++)if(tasks[i].error[0])throw std::runtime_error(tasks[i].error);
}
static const uint8_t kPoolAlpha[256]={
    75,70,68,67,66,65,64,63,62,61,60,59,59,58,57,57,
    56,56,55,55,54,54,53,53,52,52,51,51,50,50,49,49,
    48,48,48,47,47,46,46,46,45,45,45,44,44,44,43,43,
    43,42,42,42,41,41,41,40,40,40,39,39,39,38,38,38,
    38,37,37,37,36,36,36,36,35,35,35,34,34,34,34,33,
    33,33,33,32,32,32,32,31,31,31,31,30,30,30,30,29,
    29,29,29,28,28,28,28,27,27,27,27,27,26,26,26,26,
    25,25,25,25,25,24,24,24,24,23,23,23,23,23,22,22,
    22,22,22,21,21,21,21,21,20,20,20,20,20,19,19,19,
    19,19,18,18,18,18,18,17,17,17,17,17,16,16,16,16,
    16,16,15,15,15,15,15,14,14,14,14,14,14,13,13,13,
    13,13,12,12,12,12,12,12,11,11,11,11,11,11,10,10,
    10,10,10,10, 9, 9, 9, 9, 9, 9, 8, 8, 8, 8, 8, 8,
     7, 7, 7, 7, 7, 7, 6, 6, 6, 6, 6, 6, 5, 5, 5, 5,
     5, 5, 5, 4, 4, 4, 4, 4, 4, 3, 3, 3, 3, 3, 3, 3,
     2, 2, 2, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0
};
// Single-pass native RGBA_8888 negative + dual dark developer pools for
// DevelopingPreview: operates directly on AndroidBitmap_lockPixels buffers
// with zero Java int[] allocation and 32-bit ARMv7 arithmetic (zero NEON).
SL_HOT_NOINLINE_ALIGN void negative_thumbnail_rgba(const uint8_t* src,size_t srcStride,uint8_t* dst,size_t dstStride,int width,int height){
    if(!src||!dst||width<1||height<1||width>4096||height>4096||srcStride<size_t(width)*4||dstStride<size_t(width)*4)
        throw std::runtime_error("invalid negative thumbnail geometry");
    const int cx1=int(std::floor(double(width)*0.8+0.5));
    const int cy1=int(std::floor(double(height)*3.2+0.5));
    const int cx2=int(std::floor(double(width)*3.4+0.5));
    const int cy2=int(std::floor(double(height)*0.6+0.5));
    const double r1=double(width)*2.6,r2=double(width)*2.4;
    const uint32_t r1Sq=uint32_t(std::max<double>(1.0,std::floor(r1*r1+0.5)));
    const uint32_t r2Sq=uint32_t(std::max<double>(1.0,std::floor(r2*r2+0.5)));
    const uint32_t inv1=r1Sq<=1U?0U:uint32_t((256ULL<<24)/r1Sq);
    const uint32_t inv2=r2Sq<=1U?0U:uint32_t((256ULL<<24)/r2Sq);
    for(int y=0;y<height;y++){
        const uint8_t* srow=src+size_t(y)*srcStride;
        uint8_t* drow=dst+size_t(y)*dstStride;
        const int y4=y<<2;
        const int dy1=y4-cy1,dy2=y4-cy2;
        const uint32_t dy1Sq=uint32_t(int32_t(dy1)*int32_t(dy1));
        const uint32_t dy2Sq=uint32_t(int32_t(dy2)*int32_t(dy2));
        int dx1=-cx1,dx2=-cx2;
        for(int x=0;x<width;x++,dx1+=4,dx2+=4){
            uint32_t px;
            memcpy(&px,srow+size_t(x)*4,sizeof(px));
#if __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
            px=__builtin_bswap32(px);
#endif
            const int r=int(px&255U),g=int((px>>8)&255U),b=int((px>>16)&255U);
            uint32_t nr=satU8(245-((218*r+128)>>8));
            uint32_t ng=satU8(205-((218*g+128)>>8));
            uint32_t nb=satU8(155-((192*b+128)>>8));
            const uint32_t d1=uint32_t(int32_t(dx1)*int32_t(dx1))+dy1Sq;
            if(d1<r1Sq){
                uint32_t i1=uint32_t((uint64_t(d1)*inv1)>>24);
                if(i1>255U)i1=255U;
                const uint32_t a1=kPoolAlpha[i1];
                if(a1){
                    const uint32_t keep=256U-a1;
                    nr=(nr*keep+8U*a1)>>8;
                    ng=(ng*keep+13U*a1)>>8;
                    nb=(nb*keep+17U*a1)>>8;
                }
            }
            const uint32_t d2=uint32_t(int32_t(dx2)*int32_t(dx2))+dy2Sq;
            if(d2<r2Sq){
                uint32_t i2=uint32_t((uint64_t(d2)*inv2)>>24);
                if(i2>255U)i2=255U;
                const uint32_t a2=kPoolAlpha[i2];
                if(a2){
                    const uint32_t keep=256U-a2;
                    nr=(nr*keep+8U*a2)>>8;
                    ng=(ng*keep+13U*a2)>>8;
                    nb=(nb*keep+17U*a2)>>8;
                }
            }
            uint32_t out=(px&0xFF000000U)|nr|(ng<<8)|(nb<<16);
#if __BYTE_ORDER__ != __ORDER_LITTLE_ENDIAN__
            out=__builtin_bswap32(out);
#endif
            memcpy(drow+size_t(x)*4,&out,sizeof(out));
        }
    }
}
}
