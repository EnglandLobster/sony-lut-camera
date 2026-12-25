#pragma once
#include "core.hpp"
namespace sl {
class YuvLutTable {
public:
    static const size_t ENTRY_BYTES=sizeof(uint32_t);
    static const size_t KEY_BYTES=256U*ENTRY_BYTES;
    static const size_t TABLE_BYTES=size_t(256)*256*256*ENTRY_BYTES;
    // 2x2 (U,V) tile index: four neighbouring chroma keys share one 4 KiB page.
    // Entries are exact and mark themselves as computed (see pack()).
    static inline unsigned key(unsigned u,unsigned v){
        return ((u&0xFEU)<<8)|((v&0xFEU)<<1)|((u&1U)<<1)|(v&1U);
    }
    static inline unsigned keyU(unsigned uv){return ((uv>>8)&0xFEU)|((uv>>1)&1U);}
    static inline unsigned keyV(unsigned uv){return ((uv>>1)&0xFEU)|(uv&1U);}
    explicit YuvLutTable(size_t budget=32U*1024*1024);
    ~YuvLutTable();
    void init();
    void build(const Lut& lut,int workers);
    void prepare(const Lut& lut,const uint8_t* image,int width,int height,size_t stride,int workers);
    bool ensure(const Lut& lut,unsigned uv,unsigned lumaMask);
    std::vector<uint8_t> snapshot() const{return ready_;}
    const uint32_t* block(unsigned uv) const {return rgb_+size_t(uv)*256;}
    size_t bytes() const{return rgb_?TABLE_BYTES:0;}
    size_t residentBytes() const;
    size_t populatedEntries() const;
    size_t pageBytes() const{return pageBytes_;}
    size_t keysPerPage() const{return keysPerPage_;}
    size_t evictedPages() const{return evictedPages_;}
    size_t sampledPairs() const{return sampledPairs_;}
private:
    YuvLutTable(const YuvLutTable&);
    YuvLutTable& operator=(const YuvLutTable&);
    void populate(const Lut& lut,const std::vector<int>& indices,int workers);
    uint32_t* rgb_;
    std::vector<uint8_t> ready_;
    const size_t pageBytes_,keysPerPage_;
    std::vector<uint8_t> pages_,reserved_;
    size_t usedPages_,limitPages_,reservedPages_,evictedPages_,sampledPairs_;
    pthread_mutex_t locks_[64];
    pthread_mutex_t budgetLock_;
};
// L2-resident 128x128x64 table of graded-minus-source deltas for the opt-in
// "Fast grading" mode. Active chroma keys are allocated sequentially into a
// contiguous slot pool (about 0.3-0.7 MB for a 24MP photo).
class FastYuvTable {
public:
    static const size_t CHROMA_LEVELS=128;
    static const size_t KEYS=CHROMA_LEVELS*CHROMA_LEVELS;
    static const size_t Y_LEVELS=64;
    static const size_t ENTRY_BYTES=sizeof(uint32_t);
    static const size_t KEY_BYTES=Y_LEVELS*ENTRY_BYTES;
    static const size_t POOL_BYTES=KEYS*KEY_BYTES;
    static const int16_t EMPTY=-1;
    static inline int chromaVal(unsigned c7){return int(c7*2U);}
    static inline int lumaVal(unsigned y6){return int(y6*4U);}
    FastYuvTable();
    ~FastYuvTable();
    void init();
    bool ready() const{return pool_!=nullptr;}
    const uint32_t* pool() const{return pool_;}
    void snapshot(int16_t* dst) const;
    int16_t ensureSlot(const Lut& lut,unsigned uv7);
    /** Whether every delta of this LUT fits; measured once per table, before the first slot. */
    bool suits(const Lut& lut);
    bool flatChroma() const{return flatChroma_;}
    size_t populatedKeys() const;
    size_t residentBytes() const{return populatedKeys()*KEY_BYTES;}
    size_t bytes() const{return pool_?POOL_BYTES:0;}
private:
    FastYuvTable(const FastYuvTable&);
    FastYuvTable& operator=(const FastYuvTable&);
    uint32_t* pool_;
    int16_t slot_[KEYS];
    uint16_t nextSlot_;
    int fit_;
    bool flatChroma_;
    mutable pthread_mutex_t lock_;
};
// Full-range JPEG YCbCr, packed U Y0 V Y1; only active pixels are changed.
struct PreviewTarget {uint8_t* rgba;int width,height;size_t stride;};
struct UyvyRegion {
    int x,y,width,height;
    static UyvyRegion centered(int width,int height,int targetWidth,int targetHeight);
    bool fits(int width,int height) const;
    size_t offset(size_t stride) const {return size_t(y)*stride+size_t(x)*2;}
};
struct UyvyProfile {
    double copyInMaxMs,copyInSumMs;
    double gradeMaxMs,gradeSumMs;
    double copyOutMaxMs,copyOutSumMs;
    double previewMaxMs,previewSumMs;
    double workerMaxMs,workerSumMs;
    uint64_t pairs,sameUv;
    // Lossless table only: color blocks (32 entries) computed for this photo,
    // the time that took over all workers (estimated from one in 16), and the
    // pairs computed one by one because the table was full.
    uint64_t fills,uncached;
    double fillSumMs;
    UyvyProfile():copyInMaxMs(0),copyInSumMs(0),gradeMaxMs(0),gradeSumMs(0),
        copyOutMaxMs(0),copyOutSumMs(0),previewMaxMs(0),previewSumMs(0),
        workerMaxMs(0),workerSumMs(0),pairs(0),sameUv(0),fills(0),uncached(0),fillSumMs(0){}
};
struct PreviewHistogram {
    int step;
    int* gradedBins;
    int* sourceBins;
    PreviewHistogram():step(0),gradedBins(nullptr),sourceBins(nullptr){}
    PreviewHistogram(int step,int* gradedBins,int* sourceBins)
        :step(step),gradedBins(gradedBins),sourceBins(sourceBins){}
};
void review_histogram(const PreviewTarget& preview,int step,int (&bins)[128]);
void apply_uyvy(const Lut& lut,uint8_t* data,int width,int height,size_t stride,int workers,bool staged=true,YuvLutTable* table=nullptr,const PreviewTarget* preview=nullptr,
                const PreviewTarget* sourcePreview=nullptr,const UyvyRegion* previewRegion=nullptr,UyvyProfile* profile=nullptr,FastYuvTable* fastTable=nullptr,
                const PreviewHistogram* histogram=nullptr);
void preview_uyvy(const uint8_t* source,int width,int height,size_t stride,uint8_t* rgba,int outWidth,int outHeight,size_t outStride,int workers=1);
void negative_thumbnail_rgba(const uint8_t* src,size_t srcStride,uint8_t* dst,size_t dstStride,int width,int height);
}
