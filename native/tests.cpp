#include "core.hpp"
#include "uyvy_layout.hpp"
#include "uyvy.hpp"
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <sstream>
#include <stdexcept>
#include <vector>
static void require(bool value,const char* why) {if(!value) throw std::runtime_error(why);}
struct FloatLut {
    int n=0;double lo[3]={0,0,0},hi[3]={1,1,1};std::vector<double> v;
    explicit FloatLut(const char* file) {
        std::ifstream f(file);std::string line,key;
        while(std::getline(f,line)) {
            std::istringstream s(line);s>>key;
            if(key=="LUT_3D_SIZE") s>>n;
            else if(key=="DOMAIN_MIN") s>>lo[0]>>lo[1]>>lo[2];
            else if(key=="DOMAIN_MAX") s>>hi[0]>>hi[1]>>hi[2];
            else {double r,g,b;std::istringstream t(line);if(t>>r>>g>>b) {v.push_back(r);v.push_back(g);v.push_back(b);}}
        }
        require(n>1 && v.size()==size_t(n)*n*n*3,"reference cube invalid");
    }
    void apply(const uint8_t* rgb,uint8_t* out) const {
        int cell[3],axis[3]={0,1,2};double part[3];
        for(int c=0;c<3;++c) {
            double x=std::max(0.0,std::min(1.0,(rgb[c]/255.0-lo[c])/(hi[c]-lo[c])))*(n-1);
            cell[c]=std::min(n-2,int(std::floor(x)));part[c]=x-cell[c];
        }
        std::sort(axis,axis+3,[&](int a,int b){return part[a]>part[b];});
        double weight[4]={1-part[axis[0]],part[axis[0]]-part[axis[1]],part[axis[1]]-part[axis[2]],part[axis[2]]};
        double value[3]={0,0,0};
        for(int k=0;k<4;++k) {
            if(k) ++cell[axis[k-1]];
            size_t p=size_t((cell[2]*n+cell[1])*n+cell[0])*3;
            for(int c=0;c<3;++c) value[c]+=weight[k]*v[p+c];
        }
        for(int c=0;c<3;++c) out[c]=uint8_t(std::lround(std::max(0.0,std::min(1.0,value[c]))*255));
    }
};
static void deviceLayout(const sl::Lut& identity) {
    const sl::UyvyLayout layout(16,8,8,4,2,1,16,272);
    require(layout.stride==32&&layout.first==52,"Sony layout discarded padding or target offset");
    std::vector<uint8_t> image(272,0xa5), compact(layout.width*layout.height*2);
    unsigned row=layout.width*2;
    for(size_t i=0;i<compact.size();++i) {
        compact[i]=uint8_t(i*37);
        image[layout.first+(i/row)*layout.stride+i%row]=compact[i];
    }
    std::vector<uint8_t> before=image;
    sl::apply_uyvy(identity,compact.data(),layout.width,layout.height,row,1,true);
    sl::apply_uyvy(identity,image.data()+layout.first,layout.width,layout.height,layout.stride,1,true);
    for(size_t i=0;i<compact.size();++i)
        require(compact[i]==image[layout.first+(i/row)*layout.stride+i%row],"padded UYVY target differs from compact reference");
    for(size_t i=0;i<image.size();++i) {
        if(i>=layout.first && (i-layout.first)/layout.stride<layout.height
                && (i-layout.first)%layout.stride<layout.width*2)continue;
        require(image[i]==before[i],"LUT wrote outside the padded UYVY target");
    }
    const unsigned bad[][5]={{7,4,2,1,16},{8,4,1,1,16},{8,4,2,5,16},{8,4,10,1,16},{8,4,2,1,18}};
    for(const auto& g:bad){
        bool rejected=false;
        try{sl::UyvyLayout invalid(16,8,g[0],g[1],g[2],g[3],g[4],272);}
        catch(const std::runtime_error&){rejected=true;}
        require(rejected,"invalid packed UYVY alignment or target bounds");
    }
    bool rejected=false;
    try{sl::UyvyLayout truncated(16,8,8,4,2,1,16,271);}
    catch(const std::runtime_error&){rejected=true;}
    require(rejected,"truncated native span");
    printf("PASS padded UYVY canvas stride, non-zero x/y/data offsets and rejected bounds\n");
}
static void cropAndPreviews(const sl::Lut& lut) {
    const sl::UyvyRegion a7r2=sl::UyvyRegion::centered(5168,3448,5168,2912);
    require(a7r2.x==0&&a7r2.y==268&&a7r2.width==5168&&a7r2.height==2912,"A7R II M wide crop");
    const sl::UyvyRegion guard=a7r2.expanded(5168,3448,16);
    require(guard.y==252&&guard.height==2944,"A7R II M wide safety margin");
    const int ratios[][2]={{16,9},{4,3},{1,1}};
    for(int w:{258,224}){
        const int h=w==258?172:168;
        const sl::UyvyLayout layout(w+16,h+16,w,h,6,5,32,size_t(w+16)*(h+16)*2+32);
        std::vector<uint8_t> original(layout.stride*(h+16)+32);
        unsigned seed=19;
        for(auto& value:original){seed=seed*1664525U+1013904223U;value=seed>>24;}
        auto full=original;
        sl::apply_uyvy(lut,full.data()+layout.first,w,h,layout.stride,1);
        for(const auto& ratio:ratios){
            const auto visible=sl::UyvyRegion::centered(w,h,ratio[0],ratio[1]);
            const auto grade=visible.expanded(w,h,16);
            require(visible.fits(w,h)&&grade.fits(w,h),"even-aligned crop and grade bounds");
            require(std::abs(w-2*visible.x-visible.width)<=2&&std::abs(h-2*visible.y-visible.height)<=1,"centered crop");
            require(grade.x==std::max(0,visible.x-16)&&grade.y==std::max(0,visible.y-16)
                &&grade.x+grade.width==std::min(w,visible.x+visible.width+16)
                &&grade.y+grade.height==std::min(h,visible.y+visible.height+16),"safety margin clamped to valid pixels");

            const sl::UyvyRegion sampled{visible.x-grade.x,visible.y-grade.y,visible.width,visible.height};
            const int pw=39,ph=23;
            const size_t ps=pw*4+12;
            std::vector<uint8_t> expectedSource(ps*ph,0x5c),expectedGraded(ps*ph,0x5c);
            const size_t visibleAt=layout.first+visible.offset(layout.stride);
            sl::preview_uyvy(original.data()+visibleAt,visible.width,visible.height,layout.stride,expectedSource.data(),pw,ph,ps);
            sl::preview_uyvy(full.data()+visibleAt,visible.width,visible.height,layout.stride,expectedGraded.data(),pw,ph,ps);
            for(int workers:{1,4}){
                auto result=original;
                std::vector<uint8_t> src(ps*ph,0x5c),out(ps*ph,0x5c);
                const sl::PreviewTarget source{src.data(),pw,ph,ps},graded{out.data(),pw,ph,ps};
                const size_t gradeAt=layout.first+grade.offset(layout.stride);
                sl::apply_uyvy(lut,result.data()+gradeAt,grade.width,grade.height,layout.stride,workers,true,nullptr,&graded,&source,&sampled);
                require(src==expectedSource&&out==expectedGraded,"fused crop previews match separate previews");
                for(size_t i=0;i<result.size();++i){
                    const bool inside=i>=gradeAt&&(i-gradeAt)/layout.stride<size_t(grade.height)
                        &&(i-gradeAt)%layout.stride<size_t(grade.width)*2;
                    require(result[i]==(inside?full[i]:original[i]),"ROI equals full LUT in visible area and margin; preserves other bytes");
                }
                int bins[128]={},reference[128]={};
                sl::review_histogram(graded,3,bins);
                for(int y=1;y<ph;y+=3)for(int x=1;x<pw;x+=3){
                    const uint8_t* p=expectedGraded.data()+size_t(y)*ps+x*4;
                    const int luma=(p[0]*77+p[1]*150+p[2]*29+128)/256;
                    reference[luma/2]++;
                }
                require(std::equal(bins,bins+128,reference),"native sampled histogram matches RGB preview bins");
            }
        }
    }
    puts("PASS centered 16:9, 4:3 and 1:1 UYVY ROI, margin, full-LUT pixel equivalence and fused previews");
}
int main(int argc,char** argv) {
    try {
        require(argc>=4,"usage tests IDENTITY.cube BAD.cube COLOR.cube ...");
        sl::Lut identity;identity.load(argv[1]);deviceLayout(identity);
        const int width=4096,rows=64;
        std::vector<uint8_t> all(size_t(width)*rows*3); // bounded strips, exhaustive RGB domain
        for(unsigned begin=0;begin<(1u<<24);begin+=width*rows) {
            for(unsigned i=0;i<width*rows;++i) for(int c=0;c<3;++c) all[size_t(i)*3+c]=uint8_t((begin+i)>>(c*8));
            identity.apply(all.data(),size_t(width)*rows);
            for(unsigned i=0;i<width*rows;++i) for(int c=0;c<3;++c)
                require(all[size_t(i)*3+c]==uint8_t((begin+i)>>(c*8)),"identity changed a channel");
        }
        sl::Lut color; color.load(argv[3]); cropAndPreviews(color);
        bool rejected=false;try {identity.load(argv[2]);} catch(const std::exception&) {rejected=true;}
        require(rejected,"invalid LUT accepted");uint8_t black[3]={0,0,0};identity.apply(black,1);
        require(!black[0]&&!black[1]&&!black[2],"load failure changed LUT / black floor introduced");
        unsigned rng=17;int worst=0;
        for(int a=3;a<argc;++a) {
            sl::Lut lut;lut.load(argv[a]);FloatLut ref(argv[a]);
            for(int i=0;i<100000;++i) {
                uint8_t rgb[3],expected[3];for(int c=0;c<3;++c) {rng=rng*1664525u+1013904223u;rgb[c]=uint8_t(rng>>24);}
                ref.apply(rgb,expected);lut.apply(rgb,1);
                for(int c=0;c<3;++c) {int e=std::abs(int(rgb[c])-expected[c]);worst=std::max(worst,e);require(e<=1,"fixed point exceeds 1 code vs independent float");}
            }
            const int w=319,h=133;const size_t stride=w*3+7;
            std::vector<uint8_t> input(stride*h),serial,parallel;
            for(size_t i=0;i<input.size();++i) {rng=rng*1664525u+1013904223u;input[i]=uint8_t(rng>>24);}
            sl::Pool one(1),four(4);
            for(int repeat=0;repeat<24;++repeat) {
                serial=input;parallel=input;one.run(lut,serial.data(),w,h,stride);four.run(lut,parallel.data(),w,h,stride);
                require(serial==parallel,"thread output differs");
                for(int y=0;y<h;++y) for(size_t p=w*3;p<stride;++p)
                    require(parallel[y*stride+p]==input[y*stride+p],"row padding overwritten");
            }
        }
        printf("PASS exhaustive_identity=16777216 float_reference_luts=%d max_error=%d parallel_reuse=24 stride_padding=ok failed_load=preserved\n",argc-3,worst);
    } catch(const std::exception& e) {fprintf(stderr,"FAIL %s\n",e.what());return 1;}
}
