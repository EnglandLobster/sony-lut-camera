#pragma once
#include "core.hpp"
namespace sl {
class YuvLutTable {
public:
    static const size_t ENTRY_BYTES=sizeof(uint64_t);
    static const size_t KEY_BYTES=256U*ENTRY_BYTES;
    static const size_t TABLE_BYTES=size_t(256)*256*256*ENTRY_BYTES;
    // 2x2 (U,V) tile index: keeps nearby chroma keys on the same or adjacent
    // 4 KiB physical pages while preserving bit-exact 64-bit entries.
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
    const uint64_t* block(unsigned uv) const {return rgb_+size_t(uv)*256;}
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
    uint64_t* rgb_;
    std::vector<uint8_t> ready_;
    const size_t pageBytes_,keysPerPage_;
    std::vector<uint8_t> pages_,reserved_;
    size_t usedPages_,limitPages_,reservedPages_,evictedPages_,sampledPairs_;
    pthread_mutex_t locks_[64];
    pthread_mutex_t budgetLock_;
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
    uint64_t pairs,samePair,sameUv;
    UyvyProfile():copyInMaxMs(0),copyInSumMs(0),gradeMaxMs(0),gradeSumMs(0),
        copyOutMaxMs(0),copyOutSumMs(0),previewMaxMs(0),previewSumMs(0),
        workerMaxMs(0),workerSumMs(0),pairs(0),samePair(0),sameUv(0){}
};
void review_histogram(const PreviewTarget& preview,int step,int (&bins)[128]);
void apply_uyvy(const Lut& lut,uint8_t* data,int width,int height,size_t stride,int workers,bool staged=true,YuvLutTable* table=nullptr,const PreviewTarget* preview=nullptr,
                const PreviewTarget* sourcePreview=nullptr,const UyvyRegion* previewRegion=nullptr,UyvyProfile* profile=nullptr);
void preview_uyvy(const uint8_t* source,int width,int height,size_t stride,uint8_t* rgba,int outWidth,int outHeight,size_t outStride);
}
