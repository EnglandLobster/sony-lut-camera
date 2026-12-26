#include "uyvy.hpp"
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <stdexcept>
#include <vector>

static void require(bool ok,const char* why){if(!ok)throw std::runtime_error(why);}
static std::vector<uint8_t> scene(const std::vector<unsigned>& pages,size_t keys,int width,int height,size_t stride){
    std::vector<uint8_t> image(stride*height+64,0xa7);
    for(int y=0;y<height;y++)for(int x=0;x<width;x+=2){
        unsigned uv=pages[(x/2+y)%pages.size()]*keys+1;
        uint8_t* p=image.data()+size_t(y)*stride+x*2;
        p[0]=uint8_t(sl::YuvLutTable::keyU(uv));p[2]=uint8_t(sl::YuvLutTable::keyV(uv));
        p[1]=uint8_t(x+y);p[3]=uint8_t(x*3+y*5);
    }
    return image;
}

int main(int argc,char** argv){try{
    if(argc!=3)throw std::runtime_error("usage: cache-tests IDENTITY.cube COLOR.cube");
    const int width=64,height=32;const size_t stride=width*2+17;
    sl::YuvLutTable geometry;const size_t page=geometry.pageBytes(),keys=geometry.keysPerPage();
    require(keys==page/2048,"keys per page mismatch for 8-byte bit-exact entries");
    for(int file=1;file<argc;file++){
        sl::Lut lut;lut.load(argv[file]);sl::YuvLutTable cache(page*4);cache.init();
        for(unsigned i=0;i<4;i++)require(cache.ensure(lut,i*keys+1,255),"could not fill fixture cache");
        require(cache.residentBytes()==page*4,"fixture did not reach memory cap");
        const auto before=cache.snapshot();auto pixels=scene({0,4},keys,width,height,stride),saved=pixels;
        cache.prepare(lut,pixels.data(),width,height,stride,4);
        require(pixels==saved,"prepare changed source pixels or guards");
        require(cache.evictedPages()==1&&cache.residentBytes()==page*3,"did not evict exactly one unused page");
        auto after=cache.snapshot();require(after[1]==before[1],"evicted a hot page");
        for(size_t uv=keys;uv<keys*2;uv++)require(!after[uv],"evicted page retained stale validity bits");
        require(!cache.ensure(lut,99*keys+1,1),"rare early color consumed reserved scene slot");
        require(cache.ensure(lut,4*keys+1,1),"reserved scene color could not enter cache");
        require(cache.residentBytes()==page*4,"admission exceeded or lost budget");
        auto expected=pixels;sl::apply_uyvy(lut,expected.data(),width,height,stride,1);
        sl::apply_uyvy(lut,pixels.data(),width,height,stride,4,true,&cache);
        require(pixels==expected,"partial eviction changed pixels or guards");
        size_t entries=cache.populatedEntries();
        cache.prepare(lut,saved.data(),width,height,stride,4);
        require(cache.evictedPages()==0&&cache.populatedEntries()==entries,"same scene at full capacity lost warm entries");

        // Full scene changes must adapt immediately. Revisit an old palette to
        // catch stale masks after decommit; alternate 1/4 workers and odd strides.
        for(int shot=0;shot<8;shot++){
            unsigned start=shot%2?16:32;
            auto source=scene({start,start+1,start+2,start+3},keys,width,height,stride);
            auto reference=source;
            sl::apply_uyvy(lut,reference.data(),width,height,stride,1);
            cache.prepare(lut,source.data(),width,height,stride,4);
            require(cache.evictedPages()==4,"changed scene did not replace obsolete pages");
            sl::apply_uyvy(lut,source.data(),width,height,stride,shot%2?1:4,true,&cache);
            require(source==reference,"scene change changed pixels or padding");
            require(cache.residentBytes()==page*4,"scene change exceeded memory budget");
        }

        // Uniform demand ties should retain resident pages, with exact fallback
        // for the missing page rather than churn on every identical image.
        sl::YuvLutTable ties(page);ties.init();require(ties.ensure(lut,keys+1,255),"tie fixture failed");
        auto tie=scene({1,2},keys,width,height,stride),tieReference=tie;
        sl::apply_uyvy(lut,tieReference.data(),width,height,stride,1);
        ties.prepare(lut,tie.data(),width,height,stride,4);
        require(ties.evictedPages()==0,"equal-demand pages churned");
        sl::apply_uyvy(lut,tie.data(),width,height,stride,4,true,&ties);
        require(tie==tieReference,"tie fallback changed pixels");
        sl::YuvLutTable none(0);auto noCache=saved;
        none.prepare(lut,noCache.data(),width,height,stride,4);
        sl::apply_uyvy(lut,noCache.data(),width,height,stride,4,true,&none);
        require(noCache==expected&&none.residentBytes()==0,"zero-budget fallback differed from reference");
        // Verify 2-pair cachedRow cold/denied/odd-pair-tail fallback on widths 6 and 14
        // (same-chroma denied pair, diff-chroma mixed hit/denied pair, trailing single pair).
        for(int ow : {6,14}){
            const int oh=4;const size_t ostride=size_t(ow)*2+10;
            std::vector<uint8_t> odd(size_t(oh)*ostride+32,0xb4);
            for(int y=0;y<oh;y++)for(int x=0;x<ow;x+=2){
                unsigned uv=((y==0)?1U:((x/2+y)&1U?2U:1U))*keys+1;
                uint8_t* p=odd.data()+size_t(y)*ostride+size_t(x)*2;
                p[0]=uint8_t(sl::YuvLutTable::keyU(uv));p[2]=uint8_t(sl::YuvLutTable::keyV(uv));
                p[1]=uint8_t((x*17+y*41)&255);p[3]=uint8_t((x*31+y*67+128)&255);
            }
            auto oddRef=odd;
            sl::apply_uyvy(lut,oddRef.data(),ow,oh,ostride,1);
            sl::YuvLutTable onePage(page);onePage.init();
            require(onePage.ensure(lut,keys+1,1),"single-page fixture failed");
            sl::apply_uyvy(lut,odd.data(),ow,oh,ostride,4,true,&onePage);
            require(odd==oddRef,"2-pair cachedRow mixed hit/denied odd-pair width diverged");
        }
        printf("PASS %s: hot retention, selective eviction, reserved admission, 8 scene changes, bit-exact tiled cache, 2-pair denied/odd-width, bounds, zero budget; page_bytes=%zu\n",argv[file],page);
    }
    return 0;
}catch(const std::exception& e){fprintf(stderr,"FAIL: %s\n",e.what());return 1;}}
