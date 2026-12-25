#include "uyvy.hpp"
#include <cmath>
#include <cstdio>
#include <stdexcept>
#include <vector>
#include <algorithm>
#include <cstring>
static int clamp(double x){return std::max(0,std::min(255,int(std::floor(x+0.5))));}
static void require(bool ok,const char* message){if(!ok)throw std::runtime_error(message);}
int main(){try{
    {
        std::vector<uint8_t> seen(65536,0);
        for(unsigned u=0;u<256;u++)for(unsigned v=0;v<256;v++){
            unsigned uv=sl::YuvLutTable::key(u,v);
            require(uv<65536&&!seen[uv],"2x2 tile key is not a bijection");
            seen[uv]=1;
            require(sl::YuvLutTable::keyU(uv)==u&&sl::YuvLutTable::keyV(uv)==v,"2x2 tile key inverse mismatch");
        }
        for(unsigned u=0;u<256;u+=2)for(unsigned v=0;v<256;v+=2){
            unsigned t0=sl::YuvLutTable::key(u,v)/4;
            require(sl::YuvLutTable::key(u,v+1)/4==t0&&sl::YuvLutTable::key(u+1,v)/4==t0
                    &&sl::YuvLutTable::key(u+1,v+1)/4==t0,"2x2 chroma tile not contiguous");
        }
    }
    const int width=512,height=128,stride=width*2+32;unsigned seed=17;
    std::vector<uint8_t> original(stride*height+64,0xa7);
    for(int y=0;y<height;y++)for(int x=0;x<width*2;x++){seed=seed*1664525U+1013904223U;original[y*stride+x]=seed>>24;}
    const int pw=73,ph=37,ps=pw*4+16;std::vector<uint8_t> preview(ps*ph+64,0x5c);
    auto untouched=original;sl::preview_uyvy(original.data(),width,height,stride,preview.data(),pw,ph,ps);
    require(original==untouched,"review modified full-resolution image");
    for(int y=0;y<ph;y++){
        for(int x=0;x<pw;x++){
            int sx=x*width/pw,sy=y*height/ph;const uint8_t* p=original.data()+sy*stride+(sx&~1)*2;
            int yy=p[(sx&1)*2+1],u=int(p[0])-128,v=int(p[2])-128;
            int expected[]={clamp(yy+1.402*v),clamp(yy-0.344136*u-0.714136*v),clamp(yy+1.772*u),255};
            for(int k=0;k<4;k++)require(std::abs(expected[k]-int(preview[y*ps+x*4+k]))<=1,"review channel or sample mismatch");
        }
        for(int x=pw*4;x<ps;x++)require(preview[y*ps+x]==0x5c,"review modified row padding");
    }
    for(size_t i=ps*ph;i<preview.size();i++)require(preview[i]==0x5c,"review modified buffer guard");
    puts("PASS direct review sampling, RGBA channels, source preservation and bounds");
    for(const char* name:{"out/tests/ID33.CUB","out/tests/COLOR17.CUB"}){
        sl::Lut lut;lut.load(name);auto one=original,four=original,direct=original;
        sl::YuvLutTable geometry;const size_t pageBytes=geometry.pageBytes(),pageKeys=geometry.keysPerPage();
        require(pageKeys==pageBytes/1024,"keys per page mismatch for 4-byte bit-exact entries");
        sl::YuvLutTable incremental(pageBytes);incremental.init();
        require(incremental.bytes()==size_t(256)*256*256*4,"table virtual reservation should be 64 MiB");
        require(incremental.ensure(lut,0,1)&&incremental.populatedEntries()==32,"first luma range not built exactly");
        require(incremental.ensure(lut,0,129)&&incremental.populatedEntries()==64,"luma ranges overwritten or rebuilt");
        require(incremental.ensure(lut,1,2)&&incremental.populatedEntries()==96,"shared page budget rejected valid range");
        require(!incremental.ensure(lut,pageKeys,1)&&incremental.snapshot()[pageKeys]==0,"denied page published uninitialized range");
        sl::apply_uyvy(lut,one.data(),width,height,stride,1);sl::apply_uyvy(lut,four.data(),width,height,stride,4);
        sl::apply_uyvy(lut,direct.data(),width,height,stride,4,false);require(direct==four,"staged and direct results differ");
        sl::YuvLutTable table;table.build(lut,4);auto cached=original;
        sl::UyvyProfile profile;
        sl::apply_uyvy(lut,cached.data(),width,height,stride,4,true,&table,nullptr,nullptr,nullptr,&profile);
        require(cached==four,"precomputed lossless YUV lookup is not bit-exact");
        require(profile.pairs==uint64_t(width/2)*height,"profile pair count mismatch");
        require(profile.copyInMaxMs>=0&&profile.gradeMaxMs>=0&&profile.copyOutMaxMs>=0&&profile.workerMaxMs>=0,"negative profile timing");
        // Word loads must also work without staging, with an unaligned base
        // and odd row stride. Include untouched prefix, padding and tail bytes.
        std::vector<uint8_t> unaligned(size_t(stride+1)*height+65,0xa7);
        for(int y=0;y<height;y++)memcpy(unaligned.data()+1+size_t(y)*(stride+1),original.data()+size_t(y)*stride,width*2);
        auto unalignedExpected=unaligned;
        sl::apply_uyvy(lut,unalignedExpected.data()+1,width,height,stride+1,1,false);
        sl::apply_uyvy(lut,unaligned.data()+1,width,height,stride+1,4,false,&table);
        require(unaligned==unalignedExpected,"packed lossless lookup changed unaligned rows or guards");
        sl::YuvLutTable sparse;sparse.prepare(lut,original.data(),width,height,stride,4);auto lazy=original;
        sl::apply_uyvy(lut,lazy.data(),width,height,stride,4,true,&sparse);
        require(lazy==four,"sparse lossless YUV lookup differed from reference");
        // Reuse the exact production cache across shots; preparation must keep
        // valid entries under budget and every photo must stay bit-exact.
        sl::YuvLutTable session;auto scene=original;
        for(int y=0;y<height;y++)for(int x=0;x<width;x+=2){
            scene[y*stride+x*2]=uint8_t(120+y%8);scene[y*stride+x*2+2]=uint8_t(125+(x/8)%8);
            if((x/2)%4==1){scene[y*stride+x*2+1]=scene[y*stride+(x-2)*2+1];scene[y*stride+x*2+3]=scene[y*stride+(x-2)*2+3];}
        }
        auto reference=scene;sl::apply_uyvy(lut,reference.data(),width,height,stride,1);
        size_t entries=0;
        for(int shot=0;shot<5;shot++){
            session.prepare(lut,scene.data(),width,height,stride,4);
            if(shot)require(session.populatedEntries()==entries,"warm session discarded valid cache");
            auto result=scene;sl::UyvyProfile shotProfile;
            sl::apply_uyvy(lut,result.data(),width,height,stride,4,true,&session,nullptr,nullptr,nullptr,&shotProfile);
            require(result==reference,"cross-photo lossless cache reuse changed pixels or guards");
            require(shotProfile.sameUv>0,"same-UV fast path did not trigger on coherent scene");
            if(shot)require(session.populatedEntries()==entries,"same scene rebuilt cached colors");
            entries=session.populatedEntries();require(entries>0,"cache remained empty");
        }
        std::vector<uint8_t> separate(ps*ph+64,0x5c);sl::preview_uyvy(four.data(),width,height,stride,separate.data(),pw,ph,ps);
        for(int workers:{1,4}){
            auto fused=original;std::vector<uint8_t> fusedReview(ps*ph+64,0x5c);
            sl::PreviewTarget target{fusedReview.data(),pw,ph,ps};
            sl::apply_uyvy(lut,fused.data(),width,height,stride,workers,true,&sparse,&target);
            require(fused==four,"fused review changed full-resolution output");
            require(fusedReview==separate,"fused review differs from separate pass or changed bounds");
        }
        sl::YuvLutTable bounded(pageBytes);bounded.prepare(lut,original.data(),width,height,stride,4);auto limited=original;
        sl::apply_uyvy(lut,limited.data(),width,height,stride,4,true,&bounded);
        require(limited==four,"cache budget fallback differed from reference");require(bounded.residentBytes()<=pageBytes,"cache budget exceeded");
        bounded.prepare(lut,original.data(),width,height,stride,4);
        limited=original;sl::apply_uyvy(lut,limited.data(),width,height,stride,4,true,&bounded);
        require(limited==four&&bounded.residentBytes()<=pageBytes,"bounded cache reuse changed pixels or exceeded budget");
        require(one==four,"thread outputs differ");int maxError=0;
        for(int y=0;y<height;y++){
            for(int x=0;x<width;x+=2){const uint8_t* p=original.data()+y*stride+x*2;uint8_t rgb[6];
                for(int k=0;k<2;k++){double yy=p[k*2+1],u=int(p[0])-128,v=int(p[2])-128;
                    rgb[k*3]=clamp(yy+1.402*v);rgb[k*3+1]=clamp(yy-0.344136*u-0.714136*v);rgb[k*3+2]=clamp(yy+1.772*u);}
                lut.apply(rgb,2);double u=0,v=0;int expected[4];
                for(int k=0;k<2;k++){double r=rgb[k*3],g=rgb[k*3+1],b=rgb[k*3+2];expected[k*2+1]=clamp(0.299*r+0.587*g+0.114*b);u+=-0.168736*r-0.331264*g+0.5*b;v+=0.5*r-0.418688*g-0.081312*b;}
                expected[0]=clamp(128+u/2);expected[2]=clamp(128+v/2);
                for(int k=0;k<4;k++)maxError=std::max(maxError,std::abs(expected[k]-int(one[y*stride+x*2+k])));
            }
            for(int k=width*2;k<stride;k++)require(one[y*stride+k]==0xa7,"modified row padding");
        }
        for(size_t i=stride*height;i<one.size();i++)require(one[i]==0xa7,"modified image guard");
        require(maxError<=1,"fixed-point conversion differs from floating reference");
        // FastYuvTable (opt-in L2 128x128x64 delta pool, 2x2 ordered dither on the grid point):
        // verify lazy contiguous allocation, thread determinism, bounds/padding,
        // fused review, warm reuse across shots, and smooth accuracy.
        sl::FastYuvTable fastTable;
        require(!fastTable.ready()&&fastTable.bytes()==0&&fastTable.populatedKeys()==0,"fast table should start uninitialized");
        fastTable.init();
        require(fastTable.ready()&&fastTable.bytes()==sl::FastYuvTable::POOL_BYTES,"fast table pool size mismatch");
        auto fast1=scene,fast4=scene;sl::UyvyProfile fastProfile;
        sl::FastYuvTable fastTable1;fastTable1.init();
        sl::apply_uyvy(lut,fast1.data(),width,height,stride,1,true,nullptr,nullptr,nullptr,nullptr,nullptr,&fastTable1);
        sl::apply_uyvy(lut,fast4.data(),width,height,stride,4,true,nullptr,nullptr,nullptr,nullptr,&fastProfile,&fastTable);
        require(fast1==fast4,"fast table thread outputs differ");
        require(fastProfile.pairs==uint64_t(width/2)*height,"fast table profile pair count mismatch");
        const size_t fastKeys=fastTable.populatedKeys();
        require(fastKeys>0&&fastKeys<=sl::FastYuvTable::KEYS&&fastTable.residentBytes()==fastKeys*256U,"fast table slot count mismatch");
        // Second shot on the same scene must reuse all warm slots without allocating new ones.
        auto fastWarm=scene;
        sl::apply_uyvy(lut,fastWarm.data(),width,height,stride,4,true,nullptr,nullptr,nullptr,nullptr,nullptr,&fastTable);
        require(fastWarm==fast4&&fastTable.populatedKeys()==fastKeys,"fast table warm reuse changed pixels or leaked slots");
        double sumAbs=0,sumSq=0;int fastMax=0;size_t channels=0;
        for(int y=0;y<height;y++){
            for(int x=0;x<width*2;x++){
                int d=std::abs(int(fast4[y*stride+x])-int(reference[y*stride+x]));
                fastMax=std::max(fastMax,d);sumAbs+=d;sumSq+=double(d)*d;channels++;
            }
            for(int x=width*2;x<stride;x++)require(fast4[y*stride+x]==0xa7,"fast table modified row padding");
        }
        for(size_t i=stride*height;i<fast4.size();i++)require(fast4[i]==0xa7,"fast table modified image guard");
        double meanAbs=sumAbs/double(channels);
        double psnr=sumSq>0?10.0*std::log10(255.0*255.0*double(channels)/sumSq):99.0;
        require(fastMax<=6&&meanAbs<1.5&&psnr>42.0,"fast table accuracy regressed");
        // 2x2 block-averaged PSNR on the dithered output should be even tighter.
        double blkSq=0;size_t blkCount=0;
        for(int y=0;y+1<height;y+=2){
            for(int x=0;x+3<width;x+=4){
                for(int ch=0;ch<4;ch++){
                    double a0=0,b0=0;
                    for(int dy=0;dy<2;dy++){
                        const size_t r=size_t(y+dy)*stride+size_t(x)*2;
                        a0+=fast4[r+ch]+fast4[r+4+ch];
                        b0+=reference[r+ch]+reference[r+4+ch];
                    }
                    double diff=(a0-b0)*0.25;
                    blkSq+=diff*diff;blkCount++;
                }
            }
        }
        double blkPsnr=blkSq>0?10.0*std::log10(255.0*255.0*double(blkCount)/blkSq):99.0;
        require(blkPsnr>50.0,"fast table 2x2 dithered PSNR regressed");
        std::vector<uint8_t> fastSeparate(ps*ph+64,0x5c),fastSeparate4(ps*ph+64,0x5c),fastFusedReview(ps*ph+64,0x5c);
        sl::preview_uyvy(fast4.data(),width,height,stride,fastSeparate.data(),pw,ph,ps,1);
        sl::preview_uyvy(fast4.data(),width,height,stride,fastSeparate4.data(),pw,ph,ps,4);
        require(fastSeparate4==fastSeparate,"4-worker preview_uyvy differed from 1-worker preview_uyvy");
        auto fastFused=scene;sl::PreviewTarget fastTarget{fastFusedReview.data(),pw,ph,ps};
        sl::apply_uyvy(lut,fastFused.data(),width,height,stride,4,true,nullptr,&fastTarget,nullptr,nullptr,nullptr,&fastTable);
        require(fastFused==fast4&&fastFusedReview==fastSeparate,"fast table fused review mismatch");
        printf("PASS %s: bit-exact lossless (max float err %d/255), fast_delta128x128x64 (keys %zu, mean %.2f LSB, max %d, PSNR %.1f dB, 2x2 PSNR %.1f dB)\n",
               name,maxError,fastKeys,meanAbs,fastMax,psnr,blkPsnr);
    }
    // Verify native RGBA_8888 negative_thumbnail_rgba: warm inversion, white clamp,
    // alpha preservation, dual dark developer pools, and row-stride guard bytes.
    {
        const int nw=300,nh=200;const size_t nstride=size_t(nw)*4+16;
        std::vector<uint8_t> nsrc(size_t(nh)*nstride,0),ndst(size_t(nh)*nstride,0x6b);
        for(int y=0;y<nh;y++)for(int x=0;x<nw;x++)nsrc[size_t(y)*nstride+size_t(x)*4+3]=0xff;
        sl::negative_thumbnail_rgba(nsrc.data(),nstride,ndst.data(),nstride,nw,nh);
        const uint8_t* p1=ndst.data()+size_t(160)*nstride+size_t(60)*4;
        const uint8_t* p2=ndst.data()+size_t(30)*nstride+size_t(255)*4;
        const uint8_t* cor=ndst.data();
        require(p1[3]==0xff&&p2[3]==0xff&&cor[3]==0xff,"negative_thumbnail_rgba alpha not preserved");
        require(p1[0]<cor[0]&&p2[0]<cor[0]&&p1[0]>=165&&p1[0]<=185&&p2[0]>=165&&p2[0]<=185,"negative_thumbnail_rgba pool darkening wrong");
        for(int y=0;y<nh;y++)for(size_t x=size_t(nw)*4;x<nstride;x++)
            require(ndst[size_t(y)*nstride+x]==0x6b,"negative_thumbnail_rgba overwrote stride guard");
        const int pw=133,ph=200;const size_t pstride=size_t(pw)*4+8;
        std::vector<uint8_t> psrc(size_t(ph)*pstride,0),pdst(size_t(ph)*pstride,0x5a);
        for(int y=0;y<ph;y++)for(int x=0;x<pw;x++){
            uint8_t* q=psrc.data()+size_t(y)*pstride+size_t(x)*4;q[0]=q[1]=q[2]=0;q[3]=0xff;
        }
        sl::negative_thumbnail_rgba(psrc.data(),pstride,pdst.data(),pstride,pw,ph);
        require(pdst[0]==245&&pdst[1]==205&&pdst[2]==155&&pdst[3]==0xff,"negative_thumbnail_rgba un-vignetted black mismatch");
        for(int y=0;y<ph;y++)for(int x=0;x<pw;x++){
            uint8_t* q=psrc.data()+size_t(y)*pstride+size_t(x)*4;q[0]=q[1]=q[2]=255;q[3]=0x80;
        }
        sl::negative_thumbnail_rgba(psrc.data(),pstride,pdst.data(),pstride,pw,ph);
        require(pdst[0]==28&&pdst[1]==0&&pdst[2]==0&&pdst[3]==0x80,"negative_thumbnail_rgba white clamp/alpha mismatch");
    }
    sl::Lut identity;identity.load("out/tests/ID33.CUB");std::vector<uint8_t> gray(1024);
    for(int i=0;i<256;i++){gray[i*4]=128;gray[i*4+1]=i;gray[i*4+2]=128;gray[i*4+3]=i;}auto saved=gray;
    sl::apply_uyvy(identity,gray.data(),512,1,1024,4);require(gray==saved,"neutral identity changed");
    sl::YuvLutTable idTable;idTable.init();sl::apply_uyvy(identity,gray.data(),512,1,1024,4,true,&idTable);
    require(gray==saved,"cached neutral identity changed");
    // Pure saturated blue/red extremes verify lossless satShift17 clamping at 256->255.
    std::vector<uint8_t> extremes(16);
    const uint8_t extPairs[16]={255,29,107,29, 85,76,255,76, 0,255,0,255, 255,0,255,0};
    memcpy(extremes.data(),extPairs,sizeof(extPairs));
    auto extRef=extremes;
    sl::apply_uyvy(identity,extRef.data(),8,1,16,1);
    sl::apply_uyvy(identity,extremes.data(),8,1,16,2,true,&idTable);
    require(extremes==extRef,"lossless cachedRow chroma saturation differed at extremes");
    sl::FastYuvTable idFast;idFast.init();
    sl::apply_uyvy(identity,gray.data(),512,1,1024,4,true,nullptr,nullptr,nullptr,nullptr,nullptr,&idFast);
    require(idFast.populatedKeys()==1,"neutral gray ramp should populate exactly 1 chroma slot");
    require(gray==saved,"fast_delta128x128x64 changed a gray ramp under the identity LUT");
    // The whole gamut under the identity LUT: only the YUV->RGB->YUV rounding may remain.
    {
        std::vector<uint8_t> all;
        for(int r=0;r<256;r+=15)for(int g=0;g<256;g+=15)for(int b=0;b<256;b+=15){
            const int y=clamp(0.299*r+0.587*g+0.114*b);
            all.push_back(uint8_t(clamp(-0.168736*r-0.331264*g+0.5*b+128)));all.push_back(uint8_t(y));
            all.push_back(uint8_t(clamp(0.5*r-0.418688*g-0.081312*b+128)));all.push_back(uint8_t(y));
        }
        auto src=all;const int pairs=int(all.size()/4);
        require(idFast.suits(identity),"identity LUT refused by the fast table");
        sl::apply_uyvy(identity,all.data(),pairs*2,1,all.size(),1,true,nullptr,nullptr,nullptr,nullptr,nullptr,&idFast);
        int worst=0;for(size_t i=0;i<all.size();i++)worst=std::max(worst,std::abs(int(all[i])-int(src[i])));
        require(worst<=4,"fast_delta128x128x64 identity drifted across the gamut");
    }
    // A black and white LUT must come out exactly neutral, whatever the source chroma.
    {
        const char* path="out/tests/MONO_FAST.CUB";
        FILE* f=fopen(path,"wb");require(f!=nullptr,"cannot write the black and white fixture");
        fputs("LUT_3D_SIZE 2\n",f);
        for(int i=0;i<8;i++){const double y=0.299*(i&1)+0.587*((i>>1)&1)+0.114*((i>>2)&1);fprintf(f,"%.6f %.6f %.6f\n",y,y,y);}
        fclose(f);
        sl::Lut mono;mono.load(path);remove(path);
        sl::FastYuvTable flat;flat.init();
        require(flat.suits(mono)&&flat.flatChroma()&&!idFast.flatChroma(),"black and white LUT not recognised");
        std::vector<uint8_t> all;
        for(int u=0;u<256;u+=5)for(int v=0;v<256;v+=5){all.push_back(uint8_t(u));all.push_back(uint8_t(u+v));all.push_back(uint8_t(v));all.push_back(uint8_t(u*3+v));}
        const int width2=int(all.size()/2);
        sl::apply_uyvy(mono,all.data(),width2,1,all.size(),1,true,nullptr,nullptr,nullptr,nullptr,nullptr,&flat);
        for(size_t i=0;i<all.size();i+=2)require(all[i]==128,"fast black and white output is tinted");
    }
    // Deltas are signed bytes: an inverting LUT must be refused, not clamped.
    {
        const char* path="out/tests/INVERT_FAST.CUB";
        FILE* f=fopen(path,"wb");require(f!=nullptr,"cannot write the inverting fixture");
        fputs("LUT_3D_SIZE 2\n",f);
        for(int i=0;i<8;i++)fprintf(f,"%d %d %d\n",!(i&1),!(i&2),!(i&4));
        fclose(f);
        sl::Lut invert;invert.load(path);remove(path);
        sl::FastYuvTable refused;refused.init();
        require(!refused.suits(invert)&&!refused.suits(invert),"inverting LUT accepted by the fast table");
    }
    // Every eighth chroma level times every luma: colours inside the RGB cube stay
    // close to the lossless result; outside it a clamped delta may be further off,
    // but it saturates and never wraps around.
    {
        sl::Lut look;look.load("android-assets/GR3XNEG.CUB"); // the built-in look that clamps most
        sl::FastYuvTable table;table.init();
        require(table.suits(look),"built-in look refused by the fast table");
        const int w=512;int inside=0,outside=0;
        std::vector<uint8_t> row(w*2),exact;
        for(int u=0;u<256;u+=8)for(int v=0;v<256;v+=8){
            for(int y=0;y<256;y++){row[y*4]=uint8_t(u);row[y*4+1]=row[y*4+3]=uint8_t(y);row[y*4+2]=uint8_t(v);}
            exact=row;auto fast=row;
            sl::apply_uyvy(look,exact.data(),w,1,w*2,1,true);
            sl::apply_uyvy(look,fast.data(),w,1,w*2,1,true,nullptr,nullptr,nullptr,nullptr,nullptr,&table);
            for(int y=0;y<256;y++){
                const double r=y+1.402*(v-128),g=y-0.344136*(u-128)-0.714136*(v-128),b=y+1.772*(u-128);
                const bool rgb=r>=0&&r<=255&&g>=0&&g<=255&&b>=0&&b<=255;
                for(int k=0;k<4;k++){int& worst=rgb?inside:outside;worst=std::max(worst,std::abs(int(fast[y*4+k])-int(exact[y*4+k])));}
            }
        }
        printf("fast_delta128x128x64 worst error: %d inside the RGB cube, %d outside\n",inside,outside);
        require(inside<=16&&outside>16&&outside<=64,"fast table error out of range");
    }
    // Boundary values (0, 1, 127, 128, 254, 255) on all channels must never overflow or corrupt guards.
    std::vector<uint8_t> edges(64+16,0xa7);
    const uint8_t vals[]={0,1,127,128,247,248,254,255};
    for(int i=0;i<8;i++){edges[i*4]=vals[i];edges[i*4+1]=vals[7-i];edges[i*4+2]=vals[(i+3)&7];edges[i*4+3]=vals[i];}
    sl::apply_uyvy(identity,edges.data(),16,1,32,2,true,nullptr,nullptr,nullptr,nullptr,nullptr,&idFast);
    for(size_t i=32;i<edges.size();i++)require(edges[i]==0xa7,"fast_delta128x128x64 edge test overwrote guard");
    // Verify 32-row dynamic atomic chunk scheduling produces bit-exact UYVY, preview, and sourcePreview
    // across non-multiple-of-32 heights, small heights (< 32), and cropped preview regions.
    sl::Lut dynLut;dynLut.load("out/tests/COLOR17.CUB");
    const int dynHeights[]={13,32,77};
    for(size_t hi=0;hi<3;hi++){
        const int dw=40,dh=dynHeights[hi],dstride=dw*2+8;
        std::vector<uint8_t> d1(size_t(dh)*dstride,0x55),d4;
        for(int y=0;y<dh;y++)for(int x=0;x<dw;x+=2){
            uint8_t* p=d1.data()+size_t(y)*dstride+x*2;
            p[0]=uint8_t((x*7+y*5)&255);p[1]=uint8_t((x*3+y*11)&255);
            p[2]=uint8_t((x*13+y*3+40)&255);p[3]=uint8_t((x*5+y*9+17)&255);
        }
        d4=d1;
        std::vector<uint8_t> again=d1,full=d1;
        const sl::UyvyRegion dreg={4,dh>16?5:2,dw-8,dh>16?dh-10:dh-4};
        const int pw=16,ph=dh>16?11:5;
        std::vector<uint8_t> p1(size_t(ph)*pw*4,0),p4(size_t(ph)*pw*4,0);
        std::vector<uint8_t> s1(size_t(ph)*pw*4,0),s4(size_t(ph)*pw*4,0);
        sl::PreviewTarget tp1{p1.data(),pw,ph,size_t(pw)*4},tp4{p4.data(),pw,ph,size_t(pw)*4};
        sl::PreviewTarget ts1{s1.data(),pw,ph,size_t(pw)*4},ts4{s4.data(),pw,ph,size_t(pw)*4};
        sl::UyvyProfile dp1,dp4;
        sl::YuvLutTable dt1,dt4;dt1.init();dt4.init();
        sl::apply_uyvy(dynLut,d1.data(),dw,dh,dstride,1,true,&dt1,&tp1,&ts1,&dreg,&dp1);
        sl::apply_uyvy(dynLut,d4.data(),dw,dh,dstride,4,true,&dt4,&tp4,&ts4,&dreg,&dp4);
        require(d1==d4,"dynamic 32-row lossless UYVY output diverged between 1 and 4 workers");
        require(p1==p4,"dynamic 32-row lossless fused preview diverged between 1 and 4 workers");
        require(s1==s4,"dynamic 32-row lossless fused sourcePreview diverged between 1 and 4 workers");
        require(dp4.pairs==uint64_t(dh)*uint64_t(dw/2),"dynamic 32-row pairs count mismatch");
        // What the journal tells apart: the first photo computes blocks, the same
        // photo again computes none, and a full table computes pair by pair.
        require(dp1.fills>0&&dp1.uncached==0&&dp1.fillSumMs>0,"first photo did not report its computed blocks");
        sl::UyvyProfile da,df;
        sl::apply_uyvy(dynLut,again.data(),dw,dh,dstride,4,true,&dt4,nullptr,nullptr,nullptr,&da);
        require(again==d1&&da.fills==0&&da.uncached==0&&da.fillSumMs==0,"known colors were computed again");
        sl::YuvLutTable none(0);none.init();
        sl::apply_uyvy(dynLut,full.data(),dw,dh,dstride,4,true,&none,nullptr,nullptr,nullptr,&df);
        require(full==d1&&df.fills==0&&df.uncached==df.pairs,"a full table did not report the pairs computed one by one");
    }
    // Verify copyFromDevice (128B+64B+tail) and copyToDevice (64B+tail) across aligned and
    // unaligned base addresses and row byte widths exercising 0, 1, and multiple 128B/64B bursts.
    const int copyWidths[]={28,32,64,96,102,160};
    for(size_t wi=0;wi<6;wi++){
        const int cw=copyWidths[wi],ch=4;
        for(size_t off=0;off<16;off+=2){
            const size_t cstride=size_t(cw)*2+((off&2)?2:8);
            std::vector<uint8_t> buf(off+size_t(ch)*cstride+32,0xc3);
            for(int y=0;y<ch;y++)for(int x=0;x<cw*2;x++)
                buf[off+size_t(y)*cstride+x]=uint8_t((x*17+y*31+off*7)&255);
            auto ref=buf;
            sl::apply_uyvy(dynLut,ref.data()+off,cw,ch,cstride,1,false);
            sl::apply_uyvy(dynLut,buf.data()+off,cw,ch,cstride,2,true);
            require(buf==ref,"staged VFP copyFromDevice/copyToDevice diverged or clobbered guard bytes");
        }
    }
    // Verify 2-pair unrolled fastRow (including width%4==2 trailing pair and even/odd Bayer rows)
    // matches across 1 vs 4 workers and preserves guard bytes without drift.
    for(int fw : {2,6,14,34}){
        const int fh=5;const size_t fstride=size_t(fw)*2+8;
        std::vector<uint8_t> f1(size_t(fh)*fstride+16,0x9e);
        for(int y=0;y<fh;y++)for(int x=0;x<fw*2;x++)
            f1[size_t(y)*fstride+x]=uint8_t((x*29+y*43+11)&255);
        auto f4=f1;
        sl::FastYuvTable ft1,ft4;ft1.init();ft4.init();
        sl::apply_uyvy(dynLut,f1.data(),fw,fh,fstride,1,true,nullptr,nullptr,nullptr,nullptr,nullptr,&ft1);
        sl::apply_uyvy(dynLut,f4.data(),fw,fh,fstride,4,true,nullptr,nullptr,nullptr,nullptr,nullptr,&ft4);
        require(f1==f4,"2-pair unrolled fastRow diverged between 1 and 4 workers on odd-pair width");
        for(int y=0;y<fh;y++)for(int x=fw*2;x<int(fstride);x++)
            require(f1[size_t(y)*fstride+x]==0x9e,"2-pair unrolled fastRow overwrote row guard");
    }
    // Verify 2-pair unrolled lossless cachedRow across widths 2, 4, 6, 8, 10, 14 covering
    // same-chroma runs, alternating-chroma runs, partial luma-mask misses, cold/warm passes,
    // and odd-pair tail (width%4==2) matches exact uncached reference bit-for-bit.
    for(int lw : {2,4,6,8,10,14}){
        const int lh=6;const size_t lstride=size_t(lw)*2+8;
        std::vector<uint8_t> src(size_t(lh)*lstride+16,0x6d);
        for(int y=0;y<lh;y++)for(int x=0;x<lw;x+=2){
            uint8_t* p=src.data()+size_t(y)*lstride+size_t(x)*2;
            const bool sameRun=(y%3==0);
            const bool altRun=(y%3==1);
            const uint8_t u=sameRun?uint8_t(96+y*5):(altRun?uint8_t((x&2)?180:64):uint8_t((x*11+y*17)&255));
            const uint8_t v=sameRun?uint8_t(144-y*3):(altRun?uint8_t((x&2)?72:192):uint8_t((x*19+y*7+33)&255));
            // Exercise different 32-luma buckets within the same chroma run (partial-mask miss).
            p[0]=u;p[1]=uint8_t(((x*19)+(y*37))&255);
            p[2]=v;p[3]=uint8_t(((x*23)+(y*53)+97)&255);
        }
        auto ref=src,cold=src,warm=src;
        sl::apply_uyvy(dynLut,ref.data(),lw,lh,lstride,1);
        sl::YuvLutTable lt;lt.init();
        sl::UyvyProfile cp,wp;
        sl::apply_uyvy(dynLut,cold.data(),lw,lh,lstride,4,true,&lt,nullptr,nullptr,nullptr,&cp);
        sl::apply_uyvy(dynLut,warm.data(),lw,lh,lstride,4,true,&lt,nullptr,nullptr,nullptr,&wp);
        require(cold==ref,"2-pair lossless cachedRow cold pass diverged from reference");
        require(warm==ref,"2-pair lossless cachedRow warm pass diverged from reference");
        if(lw>=4)require(wp.sameUv>=uint64_t(lw/4)*2U,"2-pair lossless cachedRow sameUv count missed same-chroma rows");
        for(int y=0;y<lh;y++)for(int x=lw*2;x<int(lstride);x++)
            require(cold[size_t(y)*lstride+x]==0x6d&&warm[size_t(y)*lstride+x]==0x6d,"2-pair lossless cachedRow overwrote row guard");
    }
    // Verify zero-multiply L1-table previewRow matches exact integer BT.601 formula
    // across full 0..255 chroma/luma sweep and fused parallel PreviewHistogram matches
    // standalone sl::review_histogram bit-for-bit across steps 1, 2, 3, 5.
    {
        std::vector<uint8_t> sweep(256*2*2);
        for(int i=0;i<256;i++){
            sweep[i*4+0]=uint8_t(i);
            sweep[i*4+1]=uint8_t((i*3)&255);
            sweep[i*4+2]=uint8_t(255-i);
            sweep[i*4+3]=uint8_t((255-i*5)&255);
        }
        std::vector<uint8_t> rgba(512*4,0);
        sl::preview_uyvy(sweep.data(),512,1,1024,rgba.data(),512,1,512*4,1);
        for(int i=0;i<256;i++){
            const int u=int(sweep[i*4+0])-128,v=int(sweep[i*4+2])-128;
            for(int k=0;k<2;k++){
                const int yy=int(sweep[i*4+k*2+1]);
                const int rr=yy+((91881*v+32768)>>16);
                const int gg=yy+((-22554*u-46802*v+32768)>>16);
                const int bb=yy+((116130*u+32768)>>16);
                const uint8_t er=uint8_t(rr<0?0:(rr>255?255:rr));
                const uint8_t eg=uint8_t(gg<0?0:(gg>255?255:gg));
                const uint8_t eb=uint8_t(bb<0?0:(bb>255?255:bb));
                const uint8_t* p=rgba.data()+size_t(i*2+k)*4;
                require(p[0]==er&&p[1]==eg&&p[2]==eb&&p[3]==255,"table-driven previewRow diverged from BT.601 formula");
            }
        }
        const int hw=64,hh=79;const size_t hstride=size_t(hw)*2+8;
        const sl::UyvyRegion hreg={4,5,hw-8,hh-10};
        const int hpw=33,hph=27;
        for(int hstep : {1,2,3,5}){
            std::vector<uint8_t> himg(size_t(hh)*hstride,0);
            for(int y=0;y<hh;y++)for(int x=0;x<hw*2;x++)himg[size_t(y)*hstride+x]=uint8_t((x*13+y*29+hstep*7)&255);
            std::vector<uint8_t> hp(size_t(hph)*hpw*4,0),hs(size_t(hph)*hpw*4,0);
            sl::PreviewTarget tp{hp.data(),hpw,hph,size_t(hpw)*4},ts{hs.data(),hpw,hph,size_t(hpw)*4};
            int fg[128]={0},fs[128]={0},rg[128]={0},rs[128]={0};
            sl::PreviewHistogram phist(hstep,fg,fs);
            sl::YuvLutTable ht;ht.init();
            sl::apply_uyvy(dynLut,himg.data(),hw,hh,hstride,4,true,&ht,&tp,&ts,&hreg,nullptr,nullptr,&phist);
            sl::review_histogram(tp,hstep,rg);
            sl::review_histogram(ts,hstep,rs);
            for(int b=0;b<128;b++){
                require(fg[b]==rg[b],"fused graded histogram diverged from review_histogram");
                require(fs[b]==rs[b],"fused source histogram diverged from review_histogram");
            }
        }
        // Quick Capture path: preview=nullptr, sourcePreview=nullptr, histogram=nullptr
        // produces byte-identical UYVY output with zero preview sampling cost.
        std::vector<uint8_t> qcSrc(size_t(hh)*hstride,0);
        for(int y=0;y<hh;y++)for(int x=0;x<hw*2;x++)qcSrc[size_t(y)*hstride+x]=uint8_t((x*17+y*31)&255);
        std::vector<uint8_t> qcNoPrev=qcSrc,qcWithPrev=qcSrc;
        std::vector<uint8_t> qcPrevRgba(size_t(hph)*hpw*4,0);
        sl::PreviewTarget qcTp{qcPrevRgba.data(),hpw,hph,size_t(hpw)*4};
        sl::YuvLutTable qcT1,qcT2;qcT1.init();qcT2.init();
        sl::UyvyProfile qcProf{};
        sl::apply_uyvy(dynLut,qcNoPrev.data(),hw,hh,hstride,4,true,&qcT1,nullptr,nullptr,nullptr,&qcProf,nullptr,nullptr);
        sl::apply_uyvy(dynLut,qcWithPrev.data(),hw,hh,hstride,4,true,&qcT2,&qcTp,nullptr,&hreg,nullptr,nullptr,nullptr);
        require(qcNoPrev==qcWithPrev,"null-preview lossless grading diverged from preview grading");
        require(qcProf.previewMaxMs==0.0&&qcProf.previewSumMs==0.0,"null-preview grading spent non-zero preview time");
        std::vector<uint8_t> qcFastNoPrev=qcSrc,qcFastWithPrev=qcSrc;
        sl::FastYuvTable qcFt1,qcFt2;qcFt1.init();qcFt2.init();
        sl::UyvyProfile qcFastProf{};
        sl::apply_uyvy(dynLut,qcFastNoPrev.data(),hw,hh,hstride,4,true,nullptr,nullptr,nullptr,nullptr,&qcFastProf,&qcFt1,nullptr);
        sl::apply_uyvy(dynLut,qcFastWithPrev.data(),hw,hh,hstride,4,true,nullptr,&qcTp,nullptr,&hreg,nullptr,&qcFt2,nullptr);
        require(qcFastNoPrev==qcFastWithPrev,"null-preview fast grading diverged from preview grading");
        require(qcFastProf.previewMaxMs==0.0&&qcFastProf.previewSumMs==0.0,"null-preview fast grading spent non-zero preview time");
    }
    bool rejected=false;try{sl::apply_uyvy(identity,gray.data(),511,1,1024,4);}catch(const std::exception&){rejected=true;}require(rejected,"odd UYVY width accepted");
    puts("PASS neutral ramp, fast_delta128x128x64 zero-drift neutral gray, dynamic 32-row scheduling, VFP copy bounds, fastRow & cachedRow 2-pair unroll, extremes and invalid geometry");return 0;
}catch(const std::exception& e){fprintf(stderr,"FAIL: %s\n",e.what());return 1;}}
